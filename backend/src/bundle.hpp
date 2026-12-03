// Governance core (master prompt 2.1, 2.3, 2.10): signed clinic config bundles, per-tool kill switch, hash-chained change log,
// language-pack gating and the wording lint. Pure and deterministic. Honest limit: the app trusts the public key it contains;
// whoever builds or modifies the app controls that key. This stops casual or accidental edits, it is not a device-security claim.
#pragma once
#include <algorithm>
#include <map>
#include <set>
#include <string>
#include <vector>

#include "crypto.hpp"
#include "ecdsa.hpp"
#include "health.hpp"
#include "json.hpp"

namespace kp::gov {

// ---------------- hash-chained change log ----------------
struct LogEntry { int64_t seq = 0; std::string item, oldv, newv, st_old, st_new, proposed_by, approved_by, date, reason, study_id; int64_t config_version = 0; std::string prev, hash; };

inline std::string entry_hash(const LogEntry& e) {
  const char S = '\x1f';
  std::string m = e.prev + S + std::to_string(e.seq) + S + e.item + S + e.oldv + S + e.newv + S + e.st_old + S + e.st_new + S + e.proposed_by + S + e.approved_by + S + e.date + S + e.reason + S + e.study_id + S + std::to_string(e.config_version);
  auto h = sha256(m);
  return hex(h.data(), 32);
}
inline LogEntry entry_from(const Json& j) {
  LogEntry e;
  e.seq = j.integer("seq"); e.item = j.str("item"); e.oldv = j.str("old"); e.newv = j.str("new"); e.st_old = j.str("status_old"); e.st_new = j.str("status_new");
  e.proposed_by = j.str("proposed_by"); e.approved_by = j.str("approved_by"); e.date = j.str("date"); e.reason = j.str("reason"); e.study_id = j.str("study_id");
  e.config_version = j.integer("config_version"); e.prev = j.str("prev"); e.hash = j.str("hash");
  return e;
}
struct ChainResult { bool ok = true; int bad_index = -1; std::string head, why; };
// Detects any edit, deletion or reorder: every entry must hash correctly, link to the previous hash and carry the next sequence number.
inline ChainResult verify_chain(const std::vector<LogEntry>& log) {
  ChainResult r;
  std::string prev(64, '0');
  int64_t seq = 1;
  for (size_t i = 0; i < log.size(); i++) {
    const LogEntry& e = log[i];
    if (e.prev != prev) { r.ok = false; r.bad_index = int(i); r.why = "broken link"; return r; }
    if (e.seq != seq) { r.ok = false; r.bad_index = int(i); r.why = "sequence gap or reorder"; return r; }
    if (entry_hash(e) != e.hash) { r.ok = false; r.bad_index = int(i); r.why = "entry edited"; return r; }
    prev = e.hash; seq++;
  }
  r.head = prev;
  return r;
}
inline std::vector<LogEntry> log_from_json(const Json& arr) { std::vector<LogEntry> v; for (auto& j : arr.arr()) v.push_back(entry_from(j)); return v; }

// ---------------- disclaimers, wording lint, language packs ----------------
inline std::string sha_hex(const std::string& s) { auto h = sha256(s); return hex(h.data(), 32); }

// A disclaimer whose current text has no approval entry in the change log fails the build.
inline std::vector<std::string> unapproved_disclaimers(const std::map<std::string, std::string>& texts_by_id, const std::vector<LogEntry>& log) {
  std::vector<std::string> bad;
  for (auto& kv : texts_by_id) {
    bool ok = false;
    for (auto& e : log) if (e.item == "disclaimer." + kv.first && e.newv == sha_hex(kv.second) && !e.approved_by.empty()) ok = true;
    if (!ok) bad.push_back(kv.first);
  }
  return bad;
}

inline std::string lower(std::string s) { for (auto& c : s) c = char(std::tolower((unsigned char)c)); return s; }
// Returns every banned phrase found (case-insensitive). The word "validated" is a banned CLAIM; it is allowed only when directly negated
// ("not validated", "not clinically validated", "never validated"), because the About screen must say the app is not clinically validated.
inline bool negated_before(const std::string& t, size_t pos) {
  static const char* ok[] = {"not ", "not clinically ", "never ", "not yet ", "not been "};
  for (auto* n : ok) { std::string p(n); if (pos >= p.size() && t.compare(pos - p.size(), p.size(), p) == 0) return true; }
  return false;
}
inline std::vector<std::string> banned_hits(const std::string& text, const std::vector<std::string>& banned) {
  std::vector<std::string> hits;
  std::string t = lower(text);
  for (auto& b : banned) {
    std::string p = lower(b);
    if (p.empty()) continue;
    size_t pos = 0;
    while ((pos = t.find(p, pos)) != std::string::npos) {
      if (p == "validated" && negated_before(t, pos)) { pos += p.size(); continue; }
      hits.push_back(b); break;
    }
  }
  size_t pos = t.find("high chance of getting pregnant");   // allowed only when the same sentence says it is an estimate
  if (pos != std::string::npos) {
    size_t s0 = t.rfind('.', pos), e0 = t.find('.', pos);
    std::string sentence = t.substr(s0 == std::string::npos ? 0 : s0, (e0 == std::string::npos ? t.size() : e0) - (s0 == std::string::npos ? 0 : s0));
    if (sentence.find("estimate") == std::string::npos) hits.push_back("unqualified high chance of getting pregnant");
  }
  return hits;
}
inline const std::vector<std::string>& default_banned() {
  static const std::vector<std::string> b = {"safe days", "unsafe days", "low chance", "guaranteed", "you can't get pregnant", "you cannot get pregnant", "you are pregnant", "validated", "clinically proven", "certified", "clinical grade", "medical grade", "accurate to"};
  return b;
}
inline const std::vector<std::string>& required_strings() {
  static const std::vector<std::string> r = {"disclaimer_pd", "disclaimer_fit", "disclaimer_cycle", "danger_msg", "emergency_text", "accuracy_guide"};
  return r;
}
struct LangPack { std::string code, name, dir = "ltr", review_status, reviewer, date; std::map<std::string, std::string> strings; };
// A pack is selectable only when every required string is present AND the pack is marked reviewed. An unreviewed pack shows a banner instead.
inline bool pack_complete(const LangPack& p) { for (auto& k : required_strings()) { auto it = p.strings.find(k); if (it == p.strings.end() || it->second.empty()) return false; } return true; }
inline bool pack_selectable(const LangPack& p) { return pack_complete(p) && p.review_status == "reviewed" && !p.reviewer.empty(); }
inline bool pack_shows_review_banner(const LangPack& p) { return p.review_status != "reviewed"; }

// ---------------- signed bundle ----------------
struct ToolFlag { bool enabled = true; std::string msg_en, msg_sw, min_app, reason; };
// These can NEVER be disabled by any bundle, signed or not.
inline const std::set<std::string>& never_disabled() { static const std::set<std::string> s = {"emergency", "danger_signs", "disclaimers", "about", "support", "backup", "delete_data", "medicine_reminders", "danger_reminders"}; return s; }
inline const std::vector<std::string>& switchable() { static const std::vector<std::string> s = {"pd", "fit", "cycle", "preg", "study", "raw_trace", "qr_verify"}; return s; }

struct DiffRow { std::string key, old_v, new_v, old_status, new_status; };
struct Applied {
  bool accepted = false, signature_ok = false, expired = false, downgrade = false, log_ok = true;
  std::string reason, notice, issuer;
  int64_t version = 0;
  std::vector<std::string> approvers, ignored_fitted;
  health::Cfg cfg;
  std::map<std::string, ToolFlag> tools;
  std::vector<DiffRow> diff;
  std::string new_key_hex;
  std::string key_used_hex;
};
struct AuditRow { int64_t day; std::string role, action, old_v, new_v; };

inline std::string item_repr(const health::Item& i) { return i.is_text ? i.text : [&] { char b[64]; std::snprintf(b, sizeof b, "%.10g", i.value); return std::string(b); }(); }

class ConfigManager {
 public:
  explicit ConfigManager(std::string embedded_pub_hex) : key_hex_(std::move(embedded_pub_hex)) { cfg_ = health::Cfg::defaults(); for (auto& t : switchable()) tools_[t] = ToolFlag(); }

  const health::Cfg& cfg() const { return cfg_; }
  int64_t version() const { return version_; }
  bool signed_now() const { return signed_; }
  bool unsigned_banner() const { return !signed_; }
  std::string trusted_key() const { return key_hex_; }
  const std::vector<AuditRow>& audit() const { return audit_; }
  size_t history_size() const { return hist_.size(); }
  bool tool_enabled(const std::string& id, const std::string& app_version = "99.0.0") const {
    if (never_disabled().count(id)) return true;
    auto it = tools_.find(id);
    if (it == tools_.end()) return true;
    if (!it->second.enabled) return false;
    return !it->second.min_app.empty() ? version_ge(app_version, it->second.min_app) : true;
  }
  std::string tool_message(const std::string& id, const std::string& lang) const {
    auto it = tools_.find(id);
    std::string base = "Temporarily unavailable. Please update the app or try again later.";
    if (it == tools_.end()) return base;
    const std::string& m = lang == "sw" ? it->second.msg_sw : it->second.msg_en;
    return m.empty() ? base : base + " " + m;
  }
  const std::map<std::string, ToolFlag>& tools() const { return tools_; }

  static bool version_ge(const std::string& a, const std::string& b) {
    auto parse = [](const std::string& s) { std::vector<int> v; size_t p = 0; while (p <= s.size()) { size_t q = s.find('.', p); v.push_back(std::atoi(s.substr(p, q == std::string::npos ? std::string::npos : q - p).c_str())); if (q == std::string::npos) break; p = q + 1; } while (v.size() < 3) v.push_back(0); return v; };
    return parse(a) >= parse(b);
  }

  // Builds a preview without applying anything. `today` is an epoch day.
  Applied preview(const std::string& bundle_text, int64_t today) const {
    Applied a;
    a.cfg = health::Cfg::defaults();
    for (auto& t : switchable()) a.tools[t] = ToolFlag();
    try {
      Json b = Json::parse(bundle_text);
      std::string payload = b.str("payload");
      if (b.str("format") != "kipimo-config-bundle-1" || payload.empty()) { a.reason = "not a Kipimo bundle"; return a; }
      Json p = Json::parse(payload);
      a.version = p.integer("config_version"); a.issuer = p.str("issuer");
      for (auto& x : p.find("approvers") ? p.find("approvers")->arr() : Json::Array{}) a.approvers.push_back(x.as_str());
      Bytes pub, sig;
      a.key_used_hex = key_hex_;
      a.signature_ok = unhex(key_hex_, pub) && unhex(b.str("sig"), sig) &&
                       ec::verify(pub.data(), pub.size(), reinterpret_cast<const uint8_t*>(payload.data()), payload.size(), sig.data(), sig.size());
      if (p.find("expires_at") && p.find("expires_at")->is_num() && today > p.integer("expires_at")) { a.expired = true; }
      bool trusted = a.signature_ok && !a.expired;
      if (a.version <= version_ && version_ > 0) { a.downgrade = true; a.reason = "older or same version"; return a; }
      if (a.version < 1) { a.reason = "bad config_version"; return a; }
      // change log: chain must verify and its head must be the one named in the signed payload
      if (auto* lg = p.find("changelog")) {
        auto entries = log_from_json(*lg);
        auto cr = verify_chain(entries);
        if (!cr.ok || (!p.str("changelog_head").empty() && cr.head != p.str("changelog_head"))) { a.log_ok = false; if (trusted) { a.reason = "change log does not verify"; return a; } }
      }
      auto* items = p.find("items");
      if (!items || !items->is_obj()) { a.reason = "no items"; return a; }
      for (auto& kv : items->obj()) {
        health::Item* tgt = nullptr;
        for (auto& i : a.cfg.items) if (i.key == kv.first) tgt = &i;
        if (!tgt) { a.reason = "unknown key " + kv.first; return a; }
        const Json& e = kv.second;
        std::string st = e.str("status");
        if (!health::Cfg::valid_status(st)) { a.reason = "bad status for " + kv.first; return a; }
        bool privileged = (st == "clinic-approved" || st == "fitted-by-study");
        if (privileged && !trusted) {          // unsigned, tampered or expired: never accepted, the item stays at its built-in value
          a.ignored_fitted.push_back(kv.first);
          continue;
        }
        tgt->status = st; tgt->source = e.str("source", tgt->source);
        if (tgt->is_text) { if (e.str("text").empty()) { a.reason = "empty list " + kv.first; return a; } tgt->text = e.str("text"); }
        else {
          if (!e.find("value") || !e.find("value")->is_num()) { a.reason = "bad value for " + kv.first; return a; }
          tgt->value = e.num("value");
          if (tgt->value < tgt->lo || tgt->value > tgt->hi) { a.reason = kv.first + " out of range"; return a; }
        }
      }
      a.cfg.version = std::to_string(a.version);
      if (auto* tl = p.find("tools")) {
        for (auto& kv : tl->obj()) {
          if (std::find(switchable().begin(), switchable().end(), kv.first) == switchable().end()) continue;   // unknown or protected ids are ignored
          ToolFlag f; f.enabled = kv.second.boolean("enabled", true); f.msg_en = kv.second.str("message_en"); f.msg_sw = kv.second.str("message_sw"); f.min_app = kv.second.str("min_app_version"); f.reason = kv.second.str("reason_code");
          if (trusted) a.tools[kv.first] = f;       // unsigned bundles cannot disable or re-enable anything beyond the built-in defaults
        }
      }
      if (trusted) a.new_key_hex = p.str("new_public_key");
      // diff against what is applied now
      for (auto& n : a.cfg.items) {
        const health::Item* o = cfg_.find(n.key);
        if (!o) continue;
        std::string ov = item_repr(*o), nv = item_repr(n);
        if (ov != nv || o->status != n.status) a.diff.push_back({n.key, ov, nv, o->status, n.status});
      }
      for (auto& kv : a.tools) { auto it = tools_.find(kv.first); bool oe = it == tools_.end() ? true : it->second.enabled; if (oe != kv.second.enabled) a.diff.push_back({"tool." + kv.first, oe ? "enabled" : "disabled", kv.second.enabled ? "enabled" : "disabled", "", ""}); }
      a.accepted = true;
      a.notice = trusted ? "" : (a.expired ? "Unsigned config: this bundle has expired. Corrections are ignored." : "Unsigned config. Corrections from study fits are ignored.");
      return a;
    } catch (const std::exception& e) { a.reason = std::string("invalid bundle: ") + e.what(); return a; }
  }

  // The user pressed Apply. Never silent. Recorded in the audit trail.
  bool apply(const std::string& bundle_text, int64_t today, const std::string& role, std::string& why) {
    Applied a = preview(bundle_text, today);
    if (!a.accepted) { why = a.reason; return false; }
    bool trusted = a.signature_ok && !a.expired;
    if (trusted) { hist_.push_back({bundle_text, key_hex_}); if (hist_.size() > 3) hist_.erase(hist_.begin()); }
    audit_.push_back({today, role, "apply_config", std::to_string(version_), std::to_string(a.version) + (trusted ? " signed" : " unsigned")});
    cfg_ = a.cfg; tools_ = a.tools; version_ = a.version; signed_ = trusted;
    if (trusted && !a.new_key_hex.empty()) key_hex_ = a.new_key_hex;       // rotation: signed with the previous key, trusted from now on
    return true;
  }

  // One confirmed action: re-verify the previous verified bundle and return to it.
  bool rollback(int64_t today, const std::string& role, std::string& why) {
    if (hist_.size() < 2) { why = "no earlier verified bundle"; return false; }
    hist_.pop_back();
    Hist prev = hist_.back();
    ConfigManager tmp(prev.key_hex);
    Applied a = tmp.preview(prev.text, today);
    if (!a.accepted || !a.signature_ok) { why = "the earlier bundle no longer verifies"; return false; }
    audit_.push_back({today, role, "rollback_config", std::to_string(version_), std::to_string(a.version)});
    cfg_ = a.cfg; tools_ = a.tools; version_ = a.version; signed_ = true; key_hex_ = prev.key_hex;
    if (!a.new_key_hex.empty()) key_hex_ = a.new_key_hex;
    return true;
  }

 private:
  struct Hist { std::string text, key_hex; };
  std::string key_hex_;
  health::Cfg cfg_;
  std::map<std::string, ToolFlag> tools_;
  int64_t version_ = 0;
  bool signed_ = false;
  std::vector<Hist> hist_;
  std::vector<AuditRow> audit_;
};

}  // namespace kp::gov
