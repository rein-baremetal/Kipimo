// Kipimo backend: REST API. Auth (PBKDF2 + signed tokens), end-to-end-encrypted record sync, de-identified study stats.
//
// Privacy model (matches the app's promise that nothing leaves the phone unless the person turns it on):
//  * Sync is opt-in. The app encrypts every record on the device (AES-GCM, key from a passphrase the server never sees).
//    The server stores opaque strings plus a revision number. It cannot read names, readings or medicines.
//  * Study upload is a separate opt-in, carries no names, no account id and no timestamps finer than a day.
#pragma once
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdlib>
#include <mutex>
#include <unordered_map>

#include <fstream>

#include "bundle.hpp"
#include "crypto.hpp"
#include "dsp.hpp"
#include "fit.hpp"
#include "http.hpp"
#include "pd.hpp"
#include "json.hpp"
#include "store.hpp"

namespace kp {

struct ApiConfig {
  uint32_t pbkdf2_iters = 600000;       // OWASP 2023 minimum for PBKDF2-HMAC-SHA256
  int64_t access_ttl_s = 15 * 60;
  int64_t refresh_ttl_s = 30 * 24 * 3600;
  size_t max_record_bytes = 256 * 1024;
  size_t max_user_bytes = 128u << 20;
  size_t max_user_records = 200000;
  size_t max_push_batch = 200;
  size_t max_pull_batch = 500;
  size_t max_users = 1000000;
  size_t study_cap = 5000000;
  bool open_registration = true;
  std::string admin_token;              // enables /v1/study/export.csv and PUT /v1/admin/config when non-empty
  std::string config_pubkey_hex;        // uncompressed P-256 public key (130 hex chars). Without it every bundle is treated as unsigned.
  std::string data_dir;                 // where the verified bundle is kept (config.bundle.json)
  std::string version = "1.0.0";
};

// Token bucket per key, in memory.
class RateLimiter {
 public:
  bool allow(const std::string& key, double per_sec, double burst) {
    std::lock_guard<std::mutex> l(mu_);
    int64_t now = now_ms();
    auto& b = map_[key];
    if (b.t == 0) { b.tokens = burst; b.t = now; }
    b.tokens = std::min(burst, b.tokens + double(now - b.t) / 1000.0 * per_sec);
    b.t = now;
    if (map_.size() > 200000) prune(now);
    if (b.tokens < 1) return false;
    b.tokens -= 1;
    return true;
  }

 private:
  struct B { double tokens = 0; int64_t t = 0; };
  std::mutex mu_;
  std::unordered_map<std::string, B> map_;
  void prune(int64_t now) {
    for (auto it = map_.begin(); it != map_.end();) it = (now - it->second.t > 600000) ? map_.erase(it) : std::next(it);
  }
};

class Api {
 public:
  Api(Store& s, ApiConfig c, Bytes secret) : st_(s), cfg_(std::move(c)), secret_(std::move(secret)), cm_(cfg_.config_pubkey_hex) { load_bundle(); }

  void handle(const Request& rq, Response& rs) {
    requests_++;
    const std::string& p = rq.path;
    const std::string& m = rq.method;
    if (p == "/healthz") { return ok(rs, obj("status", "ok")); }
    if (p == "/readyz") { return ok(rs, obj("status", "ready", "users", int64_t(st_.user_count()))); }
    if (p == "/metrics") return metrics(rs);

    if (!limiter_.allow("ip:" + rq.ip, 30, 120)) return fail(rs, 429, "slow down");

    if (p == "/v1/auth/register") return m == "POST" ? reg(rq, rs) : bad_method(rs);
    if (p == "/v1/auth/login") return m == "POST" ? login(rq, rs) : bad_method(rs);
    if (p == "/v1/auth/refresh") return m == "POST" ? refresh(rq, rs) : bad_method(rs);
    if (p == "/v1/auth/logout") return m == "POST" ? logout(rq, rs) : bad_method(rs);
    if (p == "/v1/account") return m == "DELETE" ? erase(rq, rs) : bad_method(rs);
    if (p == "/v1/sync/push") return m == "POST" ? push(rq, rs) : bad_method(rs);
    if (p == "/v1/sync/pull") return m == "GET" ? pull(rq, rs) : bad_method(rs);
    if (p.rfind("/v1/analyse/", 0) == 0) return m == "POST" ? analyse(rq, rs, p.substr(12)) : bad_method(rs);
    if (p == "/v1/config") return m == "GET" ? config_get(rs) : bad_method(rs);
    if (p == "/v1/admin/config") return m == "PUT" ? config_put(rq, rs) : bad_method(rs);
    if (p == "/v1/study/pairs") return m == "POST" ? study_post(rq, rs) : bad_method(rs);
    if (p == "/v1/study/summary") return m == "GET" ? study_summary(rq, rs) : bad_method(rs);
    if (p == "/v1/study/export.csv") return m == "GET" ? study_csv(rq, rs) : bad_method(rs);
    fail(rs, 404, "not found");
  }

  // ---- exposed for tests ----
  std::string make_access(const std::string& uid, int64_t now_s) const {
    Json pl = Json::object();
    pl.set("sub", uid); pl.set("exp", now_s + cfg_.access_ttl_s); pl.set("typ", "acc");
    std::string body = b64url(pl.dump());
    auto sig = hmac_sha256(secret_, "v1." + body);
    return "v1." + body + "." + b64url(sig.data(), sig.size());
  }
  bool verify_access(const std::string& tok, std::string& uid, int64_t now_s) const {
    if (tok.size() > 1024 || tok.compare(0, 3, "v1.") != 0) return false;
    size_t d = tok.rfind('.');
    if (d == std::string::npos || d <= 3) return false;
    std::string body = tok.substr(3, d - 3), sig = tok.substr(d + 1);
    auto want = hmac_sha256(secret_, "v1." + body);
    if (!ct_equal(b64url(want.data(), want.size()), sig)) return false;
    Bytes raw;
    if (!unb64url(body, raw)) return false;
    try {
      Json j = Json::parse(std::string(raw.begin(), raw.end()));
      if (j.str("typ") != "acc" || j.integer("exp") < now_s) return false;
      uid = j.str("sub");
      return !uid.empty();
    } catch (const std::exception&) { return false; }
  }

 private:
  Store& st_;
  ApiConfig cfg_;
  Bytes secret_;
  RateLimiter limiter_;
  gov::ConfigManager cm_;
  mutable std::mutex cm_mu_;
  std::atomic<uint64_t> requests_{0}, logins_failed_{0};

  // ---------- helpers ----------
  template <typename... A> static Json obj(A... a) { Json o = Json::object(); fill(o, a...); return o; }
  static void fill(Json&) {}
  template <typename V, typename... R> static void fill(Json& o, const char* k, V v, R... r) { o.set(k, Json(v)); fill(o, r...); }

  static void ok(Response& rs, const Json& j, int code = 200) { rs.status = code; rs.content_type = "application/json"; rs.body = j.dump(); }
  static void fail(Response& rs, int code, const std::string& msg) { rs.status = code; rs.content_type = "application/json"; Json o = Json::object(); o.set("error", msg); rs.body = o.dump(); }
  static void bad_method(Response& rs) { fail(rs, 405, "method not allowed"); }

  static bool body_json(const Request& rq, Response& rs, Json& out) {
    std::string ct = rq.header("content-type");
    if (ct.find("application/json") == std::string::npos) { fail(rs, 415, "content-type must be application/json"); return false; }
    try { out = Json::parse(rq.body); } catch (const std::exception& e) { fail(rs, 400, std::string("bad json: ") + e.what()); return false; }
    if (!out.is_obj()) { fail(rs, 400, "body must be an object"); return false; }
    return true;
  }

  bool auth(const Request& rq, Response& rs, std::string& uid) {
    std::string h = rq.header("authorization");
    if (h.compare(0, 7, "Bearer ") != 0 || !verify_access(h.substr(7), uid, now_ms() / 1000) || !st_.user_by_id(uid)) {
      fail(rs, 401, "invalid or expired token");
      return false;
    }
    return true;
  }

  static std::string norm_handle(std::string h) {
    size_t a = h.find_first_not_of(" \t"), b = h.find_last_not_of(" \t");
    if (a == std::string::npos) return "";
    h = h.substr(a, b - a + 1);
    for (auto& c : h) c = char(std::tolower((unsigned char)c));
    return h;
  }
  static bool valid_handle(const std::string& h) {
    if (h.size() < 3 || h.size() > 120) return false;
    for (unsigned char c : h) if (c < 0x21 || c == 0x7f) return false;
    return true;
  }
  static bool valid_key(const std::string& s, size_t max) {
    if (s.empty() || s.size() > max) return false;
    for (unsigned char c : s) if (!(std::isalnum(c) || c == '_' || c == '-' || c == '.' || c == ':')) return false;
    return true;
  }

  Json issue(const User& u, const std::string& device) {
    int64_t now_s = now_ms() / 1000;
    Bytes rt = random_bytes(32);
    std::string tok = b64url(rt.data(), rt.size());
    auto h = sha256(tok);
    Refresh r; r.uid = u.id; r.device = device; r.exp = now_s + cfg_.refresh_ttl_s;
    st_.put_refresh(hex(h.data(), 32), r);
    Json o = Json::object();
    o.set("access_token", make_access(u.id, now_s));
    o.set("expires_in", cfg_.access_ttl_s);
    o.set("refresh_token", tok);
    o.set("user_id", u.id);
    return o;
  }

  // ---------- auth ----------
  void reg(const Request& rq, Response& rs) {
    if (!cfg_.open_registration) return fail(rs, 403, "registration closed");
    if (!limiter_.allow("reg:" + rq.ip, 0.02, 5)) return fail(rs, 429, "too many sign-ups from this address");
    Json b;
    if (!body_json(rq, rs, b)) return;
    std::string handle = norm_handle(b.str("handle")), pw = b.str("password");
    if (!valid_handle(handle)) return fail(rs, 422, "handle must be 3 to 120 visible characters");
    if (pw.size() < 8 || pw.size() > 256) return fail(rs, 422, "password must be 8 to 256 characters");
    if (st_.user_count() >= cfg_.max_users) return fail(rs, 503, "server is full");
    User u;
    u.id = hex(random_bytes(16).data(), 16);
    Bytes salt = random_bytes(16);
    u.salt_hex = hex(salt.data(), salt.size());
    u.iters = cfg_.pbkdf2_iters;
    auto h = pbkdf2_sha256(pw, salt, u.iters);
    u.hash_hex = hex(h.data(), 32);
    u.handle = handle;
    u.created = now_ms();
    if (!st_.create_user(u)) return fail(rs, 409, "handle already registered");
    ok(rs, issue(u, b.str("device", "app").substr(0, 64)), 201);
  }

  void login(const Request& rq, Response& rs) {
    Json b;
    if (!body_json(rq, rs, b)) return;
    std::string handle = norm_handle(b.str("handle")), pw = b.str("password");
    if (!limiter_.allow("login:" + rq.ip, 0.2, 10) || !limiter_.allow("loginh:" + handle, 0.1, 6)) return fail(rs, 429, "too many attempts, wait a minute");
    auto u = st_.user_by_handle(handle);
    // Always do the PBKDF2 work so timing does not reveal whether the handle exists.
    Bytes salt, want;
    uint32_t iters = cfg_.pbkdf2_iters;
    if (u) { unhex(u->salt_hex, salt); unhex(u->hash_hex, want); iters = u->iters; }
    else { salt.assign(16, 0x5a); want.assign(32, 0); }
    auto got = pbkdf2_sha256(pw, salt, iters);
    bool good = u && want.size() == 32 && ct_equal(got.data(), want.data(), 32);
    if (!good) { logins_failed_++; return fail(rs, 401, "wrong handle or password"); }
    ok(rs, issue(*u, b.str("device", "app").substr(0, 64)));
  }

  void refresh(const Request& rq, Response& rs) {
    Json b;
    if (!body_json(rq, rs, b)) return;
    std::string tok = b.str("refresh_token");
    if (tok.empty() || tok.size() > 128) return fail(rs, 401, "invalid refresh token");
    auto h = sha256(tok);
    auto r = st_.take_refresh(hex(h.data(), 32), now_ms() / 1000);
    if (!r) return fail(rs, 401, "invalid refresh token");
    auto u = st_.user_by_id(r->uid);
    if (!u) return fail(rs, 401, "invalid refresh token");
    ok(rs, issue(*u, r->device));
  }

  void logout(const Request& rq, Response& rs) {
    std::string uid;
    if (!auth(rq, rs, uid)) return;
    st_.revoke_all(uid);
    ok(rs, obj("ok", true));
  }

  void erase(const Request& rq, Response& rs) {
    std::string uid;
    if (!auth(rq, rs, uid)) return;
    Json b;
    if (!body_json(rq, rs, b)) return;
    auto u = st_.user_by_id(uid);
    Bytes salt, want;
    unhex(u->salt_hex, salt); unhex(u->hash_hex, want);
    auto got = pbkdf2_sha256(b.str("password"), salt, u->iters);
    if (want.size() != 32 || !ct_equal(got.data(), want.data(), 32)) return fail(rs, 403, "password required to delete the account");
    st_.delete_user(uid);
    ok(rs, obj("deleted", true));
  }

  // ---------- sync ----------
  void push(const Request& rq, Response& rs) {
    std::string uid;
    if (!auth(rq, rs, uid)) return;
    Json b;
    if (!body_json(rq, rs, b)) return;
    auto* recs = b.find("records");
    if (!recs || !recs->is_arr()) return fail(rs, 422, "records must be an array");
    if (recs->arr().size() > cfg_.max_push_batch) return fail(rs, 413, "too many records in one push");
    Json results = Json::array();
    for (const Json& r : recs->arr()) {
      std::string coll = r.str("coll"), id = r.str("id");
      Json res = Json::object();
      res.set("coll", coll); res.set("id", id);
      bool del = r.boolean("deleted"), has_data = r.find("data") && r.find("data")->is_str();
      const std::string& data = r.find("data") && r.find("data")->is_str() ? r.find("data")->as_str() : std::string();
      if (!valid_key(coll, 32) || !valid_key(id, 64) || (!del && !has_data)) { res.set("status", "invalid"); results.push(res); continue; }
      if (data.size() > cfg_.max_record_bytes) { res.set("status", "too_large"); results.push(res); continue; }
      auto u = st_.user_by_id(uid);
      if (!u) return fail(rs, 401, "account gone");
      if (!del && (u->bytes + data.size() > cfg_.max_user_bytes || u->count >= cfg_.max_user_records)) { res.set("status", "quota"); results.push(res); continue; }
      int64_t base = r.find("base") && r.find("base")->is_num() ? r.integer("base") : -1;
      auto pr = st_.put_record(uid, coll, id, data, del, base);
      if (pr.conflict) {
        res.set("status", "conflict");
        res.set("server_rev", int64_t(pr.rec.rev));
        if (pr.rec.rev) { res.set("server_deleted", pr.rec.deleted); res.set("server_data", pr.rec.data); }
      } else {
        res.set("status", "ok");
        res.set("rev", int64_t(pr.rec.rev));
      }
      results.push(res);
    }
    st_.maybe_compact();
    Json o = Json::object();
    o.set("results", results);
    auto u = st_.user_by_id(uid);
    o.set("head", int64_t(u ? u->rev : 0));
    ok(rs, o);
  }

  void pull(const Request& rq, Response& rs) {
    std::string uid;
    if (!auth(rq, rs, uid)) return;
    uint64_t since = 0;
    size_t limit = cfg_.max_pull_batch;
    auto it = rq.query.find("since");
    if (it != rq.query.end()) {
      if (it->second.empty() || it->second.size() > 18 || it->second.find_first_not_of("0123456789") != std::string::npos) return fail(rs, 422, "bad since");
      since = std::stoull(it->second);
    }
    it = rq.query.find("limit");
    if (it != rq.query.end() && !it->second.empty() && it->second.size() < 6 && it->second.find_first_not_of("0123456789") == std::string::npos)
      limit = std::min<size_t>(limit, std::max<size_t>(1, std::stoul(it->second)));
    bool more = false;
    auto recs = st_.pull(uid, since, limit, more);
    Json arr = Json::array();
    uint64_t next = since;
    for (auto& r : recs) {
      Json o = Json::object();
      o.set("coll", r.coll); o.set("id", r.id); o.set("rev", int64_t(r.rev)); o.set("deleted", r.deleted);
      if (!r.deleted) o.set("data", r.data);
      arr.push(o);
      next = std::max(next, r.rev);
    }
    auto u = st_.user_by_id(uid);
    Json o = Json::object();
    o.set("records", arr); o.set("next", int64_t(next)); o.set("more", more); o.set("head", int64_t(u ? u->rev : 0));
    ok(rs, o);
  }


  // ---------- analysis engine ----------
  struct TierCfg { double acc, unc; };
  static bool tier_cfg(const std::string& t, TierCfg& c) {
    if (t == "entry" || t.empty()) { c = {50, 1.6}; return true; }
    if (t == "mid") { c = {100, 1.0}; return true; }
    if (t == "high") { c = {200, 0.7}; return true; }
    return false;
  }
  static bool read_vec(const Json& o, const char* k, dsp::Vec& out, size_t max, bool required) {
    auto* v = o.find(k);
    if (!v) return !required;
    if (!v->is_arr() || v->arr().size() > max) return false;
    out.clear();
    out.reserve(v->arr().size());
    for (const Json& x : v->arr()) {
      if (!x.is_num() || !std::isfinite(x.as_num()) || std::fabs(x.as_num()) > 1e12) return false;
      out.push_back(x.as_num());
    }
    return true;
  }
  static bool read_rows(const Json& o, const char* k, size_t cols, size_t max, std::vector<dsp::Vec>& rows) {
    auto* v = o.find(k);
    if (!v || !v->is_arr() || v->arr().size() > max || v->arr().size() < 2) return false;
    rows.clear();
    for (const Json& r : v->arr()) {
      if (!r.is_arr() || r.arr().size() < cols) return false;
      dsp::Vec row;
      for (size_t i = 0; i < cols; i++) {
        const Json& x = r.arr()[i];
        if (!x.is_num() || !std::isfinite(x.as_num()) || std::fabs(x.as_num()) > 1e12) return false;
        row.push_back(x.as_num());
      }
      rows.push_back(row);
    }
    return true;
  }
  static Json verdict(const std::string& lvl, const std::string& label) { Json o = Json::object(); o.set("level", lvl); o.set("label", label); return o; }
  static double round_to(double v, int d) { double k = std::pow(10.0, d); return std::round(v * k) / k; }

  void analyse(const Request& rq, Response& rs, const std::string& kind) {
    std::string uid;
    if (!auth(rq, rs, uid)) return;
    if (!limiter_.allow("an:" + uid, 2, 10)) return fail(rs, 429, "analysis rate limit, try again in a few seconds");
    Json b;
    if (!body_json(rq, rs, b)) return;
    TierCfg tc;
    if (!tier_cfg(b.str("tier"), tc)) return fail(rs, 422, "tier must be entry, mid or high");
    const size_t MAXN = 60000;
    Json o = Json::object();
    o.set("engine", "kipimo-dsp-1");
    o.set("tool", kind);
    constexpr double MIN_SQI = 0.6;

    if (kind == "rr" || kind == "tremor" || kind == "gait") {
      dsp::Vec ts, ax, ay, az, gx, gy, gz;
      if (!read_vec(b, "ts", ts, MAXN, true) || !read_vec(b, "ax", ax, MAXN, true) || !read_vec(b, "ay", ay, MAXN, true) || !read_vec(b, "az", az, MAXN, true) ||
          !read_vec(b, "gx", gx, MAXN, false) || !read_vec(b, "gy", gy, MAXN, false) || !read_vec(b, "gz", gz, MAXN, false))
        return fail(rs, 422, "ts, ax, ay, az must be arrays of finite numbers (gx, gy, gz optional)");
      if (ax.size() != ts.size() || ay.size() != ts.size() || az.size() != ts.size()) return fail(rs, 422, "arrays must have equal length");
      for (size_t i = 1; i < ts.size(); i++) if (ts[i] < ts[i - 1]) return fail(rs, 422, "ts must be non-decreasing");
      double hz = b.num("hz_target", tc.acc);
      if (!(hz > 0 && hz < 2000)) return fail(rs, 422, "hz_target out of range");
      if (kind == "rr") {
        bool g = !gx.empty() && gx.size() == ts.size() && gy.size() == ts.size() && gz.size() == ts.size();
        auto r = dsp::analyse_rr(ts, ax, ay, az, g ? &gx : nullptr, g ? &gy : nullptr, g ? &gz : nullptr, hz, tc.unc);
        bool valid = r.why.empty() && r.sqi >= MIN_SQI && r.rate >= 8 && r.rate <= 100;
        o.set("valid", valid); o.set("sqi", round_to(r.sqi, 3)); o.set("window_s", round_to(r.W, 2));
        if (!r.why.empty()) o.set("why", r.why);
        if (valid) {
          int age_cut = int(b.integer("cutoff", 50));
          bool u5 = b.boolean("under5", true), fast = b.boolean("fast", false);
          int rate = int(std::lround(r.rate));
          o.set("value", rate); o.set("unit", "/min"); o.set("uncertainty", round_to(r.unc, 2));
          o.set("verdict", (fast || !u5) ? verdict("info", "Recorded") : rate >= age_cut ? verdict("bad", "Fast breathing") : verdict("ok", "Not fast"));
          Json d = Json::object();
          d.set("spectrum", round_to(r.rate, 2)); d.set("autocorrelation", round_to(r.ac, 2)); d.set("peaks", round_to(r.peaks, 2)); d.set("from", r.from); d.set("sensor_hz", round_to(r.hz, 1));
          o.set("detail", d);
        }
      } else if (kind == "tremor") {
        auto r = dsp::analyse_tremor(ts, ax, ay, az, hz, tc.unc);
        bool valid = r.why.empty() && r.sqi >= MIN_SQI;
        o.set("valid", valid); o.set("sqi", round_to(r.sqi, 3)); o.set("window_s", round_to(r.W, 2));
        if (!r.why.empty()) o.set("why", r.why);
        if (valid) {
          o.set("present", r.present); o.set("value", r.present ? round_to(r.f, 2) : 0.0); o.set("unit", "Hz");
          o.set("size_g", round_to(r.rms_g, 5)); o.set("peak_share", round_to(r.share, 3)); o.set("uncertainty", round_to(r.unc, 3)); o.set("sensor_hz", round_to(r.hz, 1));
          o.set("verdict", verdict("info", r.present ? "Recorded" : "No tremor seen"));
        }
      } else {
        auto r = dsp::analyse_sway(ts, ax, ay, az, hz);
        bool valid = r.why.empty() && r.sqi >= MIN_SQI;
        o.set("valid", valid); o.set("sqi", round_to(r.sqi, 3)); o.set("window_s", round_to(r.W, 2));
        if (!r.why.empty()) o.set("why", r.why);
        if (valid) {
          o.set("value", r.score); o.set("unit", "/100"); o.set("sway_rms", round_to(r.rms, 4)); o.set("sway_hz", round_to(r.f, 3)); o.set("sensor_hz", round_to(r.hz, 1));
          o.set("verdict", r.score < 45 ? verdict("ok", "Steady") : r.score < 60 ? verdict("warn", "Some sway") : verdict("bad", "Raised sway"));
        }
      }
    } else if (kind == "cough" || kind == "blow") {
      std::vector<dsp::Vec> rows;
      if (!read_rows(b, "env", 2, 400000, rows)) return fail(rs, 422, "env must be an array of [t_ms, level] pairs");
      std::vector<dsp::Env> env;
      dsp::Vec lv;
      for (auto& r : rows) { if (r[1] < 0) return fail(rs, 422, "levels must be non-negative"); env.push_back({r[0], r[1]}); lv.push_back(r[1]); }
      for (size_t i = 1; i < env.size(); i++) if (env[i].t < env[i - 1].t) return fail(rs, 422, "env times must be non-decreasing");
      double floor_lin = b.find("floor") && b.find("floor")->is_num() ? b.num("floor") : std::max(0.0008, dsp::median(lv));
      double floor_db = 20 * std::log10(std::max(floor_lin, 1e-5));
      double fq = dsp::floor_quality(floor_db);
      o.set("room_floor_db", round_to(floor_db, 1)); o.set("room_quality", round_to(fq, 3));
      bool room_ok = fq >= MIN_SQI;
      if (kind == "cough") {
        auto c = dsp::detect_coughs(env, floor_lin);
        Json arr = Json::array();
        double sum = 0;
        for (auto& x : c) { Json e = Json::object(); e.set("t_ms", round_to(x.t, 1)); e.set("length_ms", round_to(x.len, 1)); e.set("peak", round_to(x.p, 4)); arr.push(e); sum += x.len; }
        o.set("valid", room_ok); o.set("value", int64_t(c.size())); o.set("unit", c.size() == 1 ? "cough" : "coughs"); o.set("coughs", arr);
        o.set("mean_length_s", c.empty() ? 0.0 : round_to(sum / double(c.size()) / 1000, 3));
        o.set("verdict", verdict("info", c.empty() ? "None heard" : "Recorded"));
      } else {
        auto bl = dsp::blow_index(env, floor_lin);
        bool heard = bl.pk >= std::max(0.03, floor_lin * 5);
        o.set("valid", room_ok && heard);
        if (!heard) o.set("why", "no blow heard");
        if (room_ok && heard) {
          double best = b.num("best", 0), idx = bl.area;
          int pct = best > 0 ? int(std::lround(idx / best * 100)) : 100;
          if (pct > 100) pct = 100;
          o.set("effort_index", round_to(idx, 4)); o.set("blow_length_s", round_to(bl.dur, 3)); o.set("value", pct); o.set("unit", "% of best"); o.set("new_best", best <= 0 || idx > best);
          o.set("verdict", pct >= 80 ? verdict("ok", best > 0 ? "Near your best" : "Saved as your best") : pct >= 70 ? verdict("warn", "Below your best") : verdict("bad", "Well below your best"));
        }
      }
    } else if (kind == "pupil") {
      std::vector<dsp::Vec> rows;
      if (!read_rows(b, "frames", 4, 40000, rows)) return fail(rs, 422, "frames must be an array of [t_ms, diameter_px, mean_luma, ok(0 or 1)]");
      std::vector<dsp::PFrame> fr;
      for (auto& r : rows) {
        if (r[1] < 0 || r[2] < 0 || r[2] > 255) return fail(rs, 422, "diameter must be non-negative and luma between 0 and 255");
        fr.push_back({r[0], r[1], r[2], r[3] != 0});
      }
      for (size_t i = 1; i < fr.size(); i++) if (fr[i].t < fr[i - 1].t) return fail(rs, 422, "frame times must be non-decreasing");
      double t_cmd = b.num("t_cmd", NAN), fps_target = b.num("fps_target", 30);
      if (!std::isfinite(t_cmd)) return fail(rs, 422, "t_cmd (when the flash was switched on, in the same clock as the frames) is required");
      if (!(fps_target > 0 && fps_target < 500)) return fail(rs, 422, "fps_target out of range");
      auto r = dsp::analyse_pupil(fr, t_cmd, fps_target);
      o.set("valid", r.valid);
      if (!r.valid) o.set("why", r.why);
      else {
        o.set("value", int(std::lround(r.latency))); o.set("unit", "ms"); o.set("uncertainty", round_to(r.unc, 1));
        o.set("constriction_pct", round_to(r.constr * 100, 1)); o.set("baseline_px", round_to(r.base, 1)); o.set("fps", round_to(r.fps, 1));
        o.set("definition", "time from flash onset to a sustained 4% drop in pupil diameter");
        o.set("verdict", r.latency > 300 ? verdict("warn", "Slow response") : verdict("info", "Response seen"));
      }
    } else if (kind == "pd") {
      return analyse_pd(b, rs, o);
    } else if (kind == "fit") {
      return analyse_fit(b, rs, o);
    } else if (kind == "crt") {
      std::vector<dsp::Vec> rows;
      if (!read_rows(b, "frames", 5, 40000, rows)) return fail(rs, 422, "frames must be an array of [t_ms, r, g, b, clip_share]");
      std::vector<dsp::Frame> fr;
      for (auto& r : rows) { if (r[4] < 0 || r[4] > 1) return fail(rs, 422, "clip_share must be between 0 and 1"); fr.push_back({r[0], r[1], r[2], r[3], r[4]}); }
      for (size_t i = 1; i < fr.size(); i++) if (fr[i].t < fr[i - 1].t) return fail(rs, 422, "frame times must be non-decreasing");
      double fps = b.num("fps_target", tc.acc >= 200 ? 60 : tc.acc >= 100 ? 30 : 15);
      if (!(fps > 0 && fps < 500)) return fail(rs, 422, "fps_target out of range");
      auto r = dsp::analyse_crt(fr, fps, tc.unc);
      o.set("valid", r.ok);
      if (!r.ok) o.set("why", r.why);
      else {
        o.set("value", round_to(r.seconds, 1)); o.set("unit", "s"); o.set("uncertainty", round_to(r.unc, 2)); o.set("press_depth_pct", round_to(r.press_depth, 1)); o.set("fps", round_to(r.fps, 1));
        o.set("verdict", r.seconds <= 2 ? verdict("ok", "Normal") : r.seconds <= 3 ? verdict("warn", "Borderline") : verdict("bad", "Prolonged"));
      }
    } else return fail(rs, 404, "unknown analysis kind");
    ok(rs, o);
  }


  // ---------- clinic config bundle ----------
  std::string bundle_path() const { return cfg_.data_dir.empty() ? std::string() : cfg_.data_dir + "/config.bundle.json"; }
  void load_bundle() {
    std::string p = bundle_path();
    if (p.empty()) return;
    std::ifstream f(p, std::ios::binary);
    if (!f) return;
    std::string text((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>()), why;
    cm_.apply(text, now_ms() / 86400000, "server-start", why);   // verified again at every start: the file is not trusted
  }
  void config_get(Response& rs) {
    std::lock_guard<std::mutex> l(cm_mu_);
    Json o = Json::object();
    o.set("config_version", cm_.version()); o.set("signature_ok", cm_.signed_now()); o.set("unsigned_banner", cm_.unsigned_banner());
    Json t = Json::object();
    for (auto& kv : cm_.tools()) { Json x = Json::object(); x.set("enabled", cm_.tool_enabled(kv.first)); x.set("message_en", cm_.tool_message(kv.first, "en")); t.set(kv.first, x); }
    o.set("tools", t); o.set("config", cm_.cfg().to_json());
    ok(rs, o);
  }
  void config_put(const Request& rq, Response& rs) {
    std::string h = rq.header("authorization");
    if (cfg_.admin_token.empty() || h.compare(0, 7, "Bearer ") != 0 || !ct_equal(h.substr(7), cfg_.admin_token)) return fail(rs, 403, "admin token required");
    if (cfg_.config_pubkey_hex.empty()) return fail(rs, 409, "no config public key is set on this server");
    std::lock_guard<std::mutex> l(cm_mu_);
    int64_t today = now_ms() / 86400000;
    gov::Applied pv = cm_.preview(rq.body, today);
    if (!pv.accepted) return fail(rs, 422, pv.reason);
    if (!(pv.signature_ok && !pv.expired)) return fail(rs, 422, "the signature does not verify, the bundle was not installed");   // the server only ever serves verified bundles
    std::string why;
    if (!cm_.apply(rq.body, today, "admin", why)) return fail(rs, 422, why);
    std::string p = bundle_path();
    if (!p.empty()) { std::string tmp = p + ".tmp"; { std::ofstream f(tmp, std::ios::binary | std::ios::trunc); f << rq.body; f.flush(); } std::rename(tmp.c_str(), p.c_str()); }
    Json o = Json::object(); o.set("installed_version", pv.version);
    Json d = Json::array(); for (auto& x : pv.diff) { Json r = Json::object(); r.set("key", x.key); r.set("old", x.old_v); r.set("new", x.new_v); r.set("old_status", x.old_status); r.set("new_status", x.new_status); d.push(r); }
    o.set("diff", d);
    ok(rs, o);
  }

  // ---------- pupillary distance and frame fitting (the same engines the phone runs) ----------
  static pd::Cam cam_from(const Json& b) {
    pd::Cam c; c.fx = b.num("fx"); c.fy = b.num("fy", c.fx); c.cx = b.num("cx"); c.cy = b.num("cy"); c.k1 = b.num("k1"); c.k2 = b.num("k2");
    c.focal_source = b.str("focal_source", "intrinsics"); c.intrinsics_trusted = b.boolean("intrinsics_trusted", true); c.calib_resid_frac = b.num("calib_resid", 0.003);
    c.calib_expired = b.boolean("calib_expired"); c.mirrored = b.boolean("mirrored"); c.mode_sig = b.str("mode_sig"); c.calib_mode_sig = b.str("calib_mode_sig", c.mode_sig);
    return c;
  }
  bool tool_gate(const char* id, Response& rs) {
    std::lock_guard<std::mutex> l(cm_mu_);
    if (cm_.tool_enabled(id)) return true;
    fail(rs, 503, cm_.tool_message(id, "en"));
    return false;
  }
  void analyse_pd(const Json& b, Response& rs, Json& o) {
    if (!tool_gate("pd", rs)) return;
    auto* fr = b.find("frames");
    if (!fr || !fr->is_arr() || fr->arr().size() < 2 || fr->arr().size() > 20000) return fail(rs, 422, "frames must be an array of 25-number rows");
    std::vector<pd::Frame> frames;
    for (const Json& row : fr->arr()) {
      if (!row.is_arr() || row.arr().size() < 25) return fail(rs, 422, "each frame needs 25 numbers");
      double v[25];
      for (size_t i = 0; i < 25; i++) { if (!row.arr()[i].is_num() || !std::isfinite(row.arr()[i].as_num())) return fail(rs, 422, "frame values must be finite numbers"); v[i] = row.arr()[i].as_num(); }
      pd::Frame f; f.t = v[0]; f.eyeR = {v[1], v[2]}; f.eyeL = {v[3], v[4]}; f.irisR_px = v[5]; f.irisL_px = v[6]; f.arc_visible = v[7];
      for (int k = 0; k < 4; k++) f.card[k] = {v[8 + 2 * k], v[9 + 2 * k]};
      f.card_conf = v[16]; f.light = v[17]; f.sharp = v[18]; f.motion = v[19]; f.screen = v[20]; f.trial = int(v[21]); f.card_ok = v[22] != 0; f.glintR = {v[23], v[24]};
      f.gates = uint32_t(b.integer("gates", 0));
      frames.push_back(f);
    }
    pd::Cam cam = cam_from(b);
    if (!(cam.fx > 0)) return fail(rs, 422, "fx is required");
    pd::Opts op; op.mode = b.str("mode", "card"); if (op.mode != "card" && op.mode != "estimate") return fail(rs, 422, "mode must be card or estimate");
    op.age_years = b.num("age_years", 30); op.glasses = b.boolean("glasses"); op.source = "live";
    health::Cfg cfg; { std::lock_guard<std::mutex> l(cm_mu_); cfg = cm_.cfg(); }
    pd::Result r = pd::measure(cfg, cam, frames, op);
    o = pd::result_json(r);
    o.set("engine", r.engine); o.set("config_version", cfg.version); o.set("tool", "pd");
    ok(rs, o);
  }
  static bool read_p2(const Json& j, const char* k, pd::P2& p) { auto* v = j.find(k); if (!v || !v->is_arr() || v->arr().size() != 2 || !v->arr()[0].is_num() || !v->arr()[1].is_num()) return false; p = {v->arr()[0].as_num(), v->arr()[1].as_num()}; return true; }
  void analyse_fit(const Json& b, Response& rs, Json& o) {
    if (!tool_gate("fit", rs)) return;
    auto* sh = b.find("shots");
    if (!sh || !sh->is_arr() || sh->arr().empty() || sh->arr().size() > 3) return fail(rs, 422, "shots must hold 1 to 3 photos");
    std::vector<fit::Shot> shots;
    for (const Json& j : sh->arr()) {
      fit::Shot s; s.cam = cam_from(j.find("cam") ? *j.find("cam") : Json::object());
      if (!(s.cam.fx > 0)) return fail(rs, 422, "cam.fx is required");
      auto* pins = j.find("pins");
      if (!pins) return fail(rs, 422, "pins are required");
      fit::Pins& p = s.pins;
      if (!read_p2(*pins, "pupR", p.pupR) || !read_p2(*pins, "pupL", p.pupL) || !read_p2(*pins, "lensR_out", p.lensR_out) || !read_p2(*pins, "lensR_in", p.lensR_in) || !read_p2(*pins, "lensR_top", p.lensR_top) || !read_p2(*pins, "lensR_bot", p.lensR_bot) ||
          !read_p2(*pins, "lensL_in", p.lensL_in) || !read_p2(*pins, "lensL_out", p.lensL_out) || !read_p2(*pins, "lensL_top", p.lensL_top) || !read_p2(*pins, "lensL_bot", p.lensL_bot) || !read_p2(*pins, "bridge", p.bridge)) return fail(rs, 422, "a pin is missing or malformed");
      auto* cal = j.find("calibration");
      if (!cal) return fail(rs, 422, "calibration is required");
      s.cal.source = cal->str("source", "temple-code"); s.cal.real_mm = cal->num("real_mm"); s.cal.profile_scale = cal->num("profile_scale"); s.cal.has_card = cal->boolean("has_card"); s.cal.card_px = cal->num("card_px");
      if (!read_p2(*cal, "a", s.cal.a) || !read_p2(*cal, "b", s.cal.b)) return fail(rs, 422, "calibration pins a and b are required");
      s.d_mm = j.num("d_mm"); s.level_deg = j.find("level_deg") && j.find("level_deg")->is_num() ? j.num("level_deg") : NAN; s.sharp = j.num("sharp", 1); s.light = j.num("light", 1); s.width_px = j.num("width_px");
      s.mirrored_confirmed = j.boolean("mirrored_confirmed", true); s.imported = j.boolean("imported"); s.intrinsics_known = j.boolean("intrinsics_known", true); s.frame_roll_deg = j.num("frame_roll_deg");
      shots.push_back(s);
    }
    health::Cfg cfg; { std::lock_guard<std::mutex> l(cm_mu_); cfg = cm_.cfg(); }
    fit::FitResult r = fit::measure(cfg, shots, b.str("method", "photo-frame"), b.boolean("daily_check_ok", true));
    o.set("ok", r.ok); o.set("code", r.code); o.set("text", r.text); o.set("tip", r.tip); o.set("config_version", cfg.version); o.set("tool", "fit");
    if (r.ok) {
      auto m = [](const fit::Meas& x) { Json j = Json::object(); j.set("value", health::round_to(x.v, 100.0)); j.set("uncertainty", health::round_to(x.u, 100.0)); return j; };
      Json v = Json::object();
      v.set("pd", m(r.pd)); v.set("pd_at_photo_distance", m(r.pd_photo)); v.set("near_pd", m(r.near_pd)); v.set("pd_right", m(r.pdR)); v.set("pd_left", m(r.pdL)); v.set("A", m(r.A)); v.set("DBL", m(r.DBL)); v.set("B", m(r.B));
      v.set("ED_right", m(r.ED_R)); v.set("ED_left", m(r.ED_L)); v.set("MBS_right", m(r.MBS_R)); v.set("MBS_left", m(r.MBS_L)); v.set("decentration_right", m(r.decR)); v.set("decentration_left", m(r.decL));
      v.set("pupil_to_bottom_right", m(r.hR)); v.set("pupil_to_bottom_left", m(r.hL));
      o.set("measurements", v); o.set("quality", health::round_to(r.quality, 1000.0)); o.set("method", r.method); o.set("calibration_source", r.cal_source); o.set("single_photo", r.single);
      o.set("scale_conflict", r.scale_conflict); o.set("vertex_mm", r.vertex); o.set("convergence_label", "model-derived");
    }
    Json f = Json::array(); for (auto& x : r.flags) f.push(x); o.set("flags", f);
    ok(rs, o);
  }

  // ---------- study ----------
  static bool known_tool(const std::string& t) {
    static const char* ok[] = {"crt", "rr", "pupil", "tremor", "gait", "cough", "spiro", "pd", "fit"};
    for (auto* k : ok) if (t == k) return true;
    return false;
  }
  static bool known_tier(const std::string& t) { return t == "entry" || t == "mid" || t == "high"; }

  void study_post(const Request& rq, Response& rs) {
    std::string uid;
    if (!auth(rq, rs, uid)) return;  // an account is required to stop drive-by spam, but pairs are stored without it
    Json b;
    if (!body_json(rq, rs, b)) return;
    auto* ps = b.find("pairs");
    if (!ps || !ps->is_arr() || ps->arr().size() > 500) return fail(rs, 422, "pairs must be an array of at most 500");
    std::vector<StudyPair> v;
    int64_t day = (now_ms() / 86400000);
    int rejected = 0;
    for (const Json& p : ps->arr()) {
      StudyPair s;
      s.tool = p.str("tool"); s.tier = p.str("tier");
      s.app = p.num("app", NAN); s.ref = p.num("ref", NAN); s.q = p.num("q", 0); s.skin = int(p.integer("skin"));
      s.site = p.str("site").substr(0, 32);
      if (!known_tool(s.tool) || !known_tier(s.tier) || !std::isfinite(s.app) || !std::isfinite(s.ref) ||
          std::fabs(s.app) > 1e6 || std::fabs(s.ref) > 1e6 || s.skin < 0 || s.skin > 6 || s.q < 0 || s.q > 100) { rejected++; continue; }
      s.day = day;
      v.push_back(s);
    }
    size_t n = st_.add_study(v, cfg_.study_cap);
    ok(rs, obj("accepted", int64_t(n), "rejected", int64_t(rejected)));
  }

  struct Agree { size_t n = 0; double bias = 0, sd = 0, mae = 0, lo = 0, hi = 0; };
  static Agree agreement(const std::vector<const StudyPair*>& v) {
    Agree a;
    a.n = v.size();
    if (!a.n) return a;
    double s = 0, ab = 0;
    for (auto* p : v) { s += p->app - p->ref; ab += std::fabs(p->app - p->ref); }
    a.bias = s / double(a.n);
    a.mae = ab / double(a.n);
    if (a.n > 1) {
      double q = 0;
      for (auto* p : v) { double d = (p->app - p->ref) - a.bias; q += d * d; }
      a.sd = std::sqrt(q / double(a.n - 1));
    }
    a.lo = a.bias - 1.96 * a.sd;
    a.hi = a.bias + 1.96 * a.sd;
    return a;
  }
  static Json agree_json(const Agree& a) {
    Json o = Json::object();
    o.set("n", int64_t(a.n)); o.set("bias", a.bias); o.set("sd", a.sd); o.set("mae", a.mae); o.set("loa_low", a.lo); o.set("loa_high", a.hi);
    return o;
  }

  void study_summary(const Request& rq, Response& rs) {
    std::string tool;
    auto it = rq.query.find("tool");
    if (it != rq.query.end()) tool = it->second;
    if (!known_tool(tool)) return fail(rs, 422, "tool must be one of crt, rr, pupil, tremor, gait, cough, spiro");
    auto all = st_.study_all();
    std::vector<const StudyPair*> sel;
    for (auto& p : all) if (p.tool == tool) sel.push_back(&p);
    Json o = Json::object();
    o.set("tool", tool);
    o.set("overall", agree_json(agreement(sel)));
    Json tiers = Json::object();
    for (const char* t : {"entry", "mid", "high"}) {
      std::vector<const StudyPair*> g;
      for (auto* p : sel) if (p->tier == t) g.push_back(p);
      if (!g.empty()) tiers.set(t, agree_json(agreement(g)));
    }
    o.set("by_tier", tiers);
    Json skin = Json::object();
    for (int k = 0; k <= 6; k++) {
      std::vector<const StudyPair*> g;
      for (auto* p : sel) if (p->skin == k) g.push_back(p);
      if (!g.empty()) skin.set(std::to_string(k), agree_json(agreement(g)));
    }
    o.set("by_skin_tone", skin);
    ok(rs, o);
  }

  void study_csv(const Request& rq, Response& rs) {
    std::string h = rq.header("authorization");
    if (cfg_.admin_token.empty() || h.compare(0, 7, "Bearer ") != 0 || !ct_equal(h.substr(7), cfg_.admin_token)) return fail(rs, 403, "admin token required");
    auto all = st_.study_all();
    std::string out = "day,tool,tier,skin_fitzpatrick,signal_quality_pct,app_value,reference_value,site\n";
    for (auto& p : all) {
      char b[256];
      std::snprintf(b, sizeof b, "%lld,%s,%s,%d,%.0f,%.6g,%.6g,", (long long)p.day, p.tool.c_str(), p.tier.c_str(), p.skin, p.q, p.app, p.ref);
      out += b;
      // CSV-safe site code (letters, digits, dash, underscore only)
      for (char c : p.site) if (std::isalnum((unsigned char)c) || c == '-' || c == '_') out.push_back(c);
      out.push_back('\n');
    }
    rs.status = 200;
    rs.content_type = "text/csv; charset=utf-8";
    rs.body = out;
  }

  void metrics(Response& rs) {
    char b[512];
    std::snprintf(b, sizeof b,
                  "kipimo_requests_total %llu\nkipimo_login_failures_total %llu\nkipimo_users %zu\nkipimo_journal_bytes %zu\n",
                  (unsigned long long)requests_.load(), (unsigned long long)logins_failed_.load(), st_.user_count(), st_.journal_bytes());
    rs.status = 200;
    rs.content_type = "text/plain; version=0.0.4";
    rs.body = b;
  }
};

}  // namespace kp
