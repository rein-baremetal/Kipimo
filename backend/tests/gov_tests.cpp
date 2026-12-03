// Governance tests: signed bundles, kill switch, change-log chain, disclaimers, wording lint, language packs (master prompt 2.1, 2.3, 2.10, section 9).
#include <fstream>
#include <iostream>

#include "../src/bundle.hpp"

using namespace kp;
using namespace kp::gov;
static int* F; static int* C;
#define CHECK(c) do { (*C)++; if (!(c)) { (*F)++; std::fprintf(stderr, "FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { (*C)++; auto _a = (a); auto _b = (b); if (!(_a == _b)) { (*F)++; std::cerr << "FAIL " << __FILE__ << ":" << __LINE__ << "  " << #a << " == " << #b << "  (" << _a << " vs " << _b << ")\n"; } } while (0)

static std::string slurp(const std::string& p) { std::ifstream f(p, std::ios::binary); return std::string((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>()); }
static Json load(const std::string& p) { return Json::parse(slurp(p), 64); }

void gov_tests(int& fails, int& checks) {
  F = &fails; C = &checks;
  Json man = load("tests/bundles/manifest.json");
  std::string k1 = man.str("k1"), k2 = man.str("k2");
  auto B = [&](const char* name) { return slurp(std::string("tests/bundles/") + name + ".json"); };
  const int64_t today = 20000;

  { // valid bundle applies, privileged items accepted, diff is real
    ConfigManager m(k1);
    Applied a = m.preview(B("v1_valid"), today);
    CHECK(a.accepted && a.signature_ok && !a.expired); CHECK(a.ignored_fitted.empty());
    CHECK_EQ(a.cfg.get("pd.plane_offset"), 9.0); CHECK_EQ(a.cfg.status("pd.plane_offset"), std::string("clinic-approved")); CHECK_EQ(a.cfg.get("pd.fit_a"), 1.012);
    bool has_plane = false, has_lut = false;
    for (auto& d : a.diff) { if (d.key == "pd.plane_offset") { has_plane = d.old_v == "10" && d.new_v == "9" && d.old_status == "placeholder" && d.new_status == "clinic-approved"; } if (d.key == "cycle.luteal") has_lut = d.old_v == "14" && d.new_v == "13"; }
    CHECK(has_plane && has_lut);
    CHECK_EQ(m.version(), 0);                      // preview changes nothing
    std::string why; CHECK(m.apply(B("v1_valid"), today, "admin", why));
    CHECK_EQ(m.version(), 1); CHECK(m.signed_now()); CHECK_EQ(m.cfg().get("pd.plane_offset"), 9.0); CHECK_EQ(m.audit().size(), size_t(1)); CHECK_EQ(m.audit()[0].action, std::string("apply_config"));
  }
  { // tampered byte, wrong key, expired, unsigned: privileged items are ignored and never applied
    for (const char* n : {"v1_tampered", "v3_wrong_key", "v4_expired", "v1_unsigned_privileged"}) {
      ConfigManager m(k1);
      Applied a = m.preview(B(n), today);
      CHECK(a.accepted); CHECK(!(a.signature_ok && !a.expired)); CHECK(!a.notice.empty());
      CHECK_EQ(a.cfg.get("pd.fit_a"), 1.0); CHECK_EQ(a.cfg.status("pd.fit_a"), std::string("placeholder"));
      CHECK_EQ(a.cfg.get("pd.plane_offset"), 10.0); CHECK_EQ(a.cfg.status("pd.plane_offset"), std::string("placeholder"));
      std::string why; CHECK(m.apply(B(n), today, "admin", why)); CHECK(!m.signed_now()); CHECK(m.unsigned_banner()); CHECK_EQ(m.cfg().status("pd.fit_a"), std::string("placeholder"));
    }
    ConfigManager m(k1); Applied a = m.preview(B("v1_unsigned_privileged"), today);
    CHECK_EQ(a.ignored_fitted.size(), size_t(2)); CHECK_EQ(a.cfg.get("cycle.luteal"), 13.0);   // a placeholder or published change is allowed
    CHECK(a.tools["pd"].enabled);                                                              // unsigned bundles cannot disable a tool
    std::string why; m.apply(B("v1_unsigned_privileged"), today, "admin", why); CHECK(m.tool_enabled("pd"));
  }
  { // no downgrade; same version rejected; wrong order
    ConfigManager m(k1); std::string why;
    CHECK(m.apply(B("v2_valid_log"), today, "admin", why));
    Applied a = m.preview(B("v1_valid"), today); CHECK(!a.accepted && a.downgrade);
    CHECK(!m.apply(B("v2_valid_log"), today, "admin", why)); CHECK_EQ(m.version(), 2);
  }
  { // key rotation: signed by the old key, trusted from then on; the old key stops working
    ConfigManager m(k1); std::string why;
    CHECK(m.apply(B("v5_rotate"), today, "admin", why)); CHECK_EQ(m.trusted_key(), k2);
    Applied a = m.preview(B("v6_signed_by_new_key"), today); CHECK(a.accepted && a.signature_ok); CHECK_EQ(a.cfg.get("cycle.luteal"), 15.0);
    Applied old = m.preview(B("v7_signed_by_old_key_after_rotation"), today); CHECK(old.accepted && !old.signature_ok);
  }
  { // rollback re-verifies the earlier bundle and is logged
    ConfigManager m(k1); std::string why;
    CHECK(m.apply(B("v1_valid"), today, "admin", why)); CHECK(m.apply(B("v2_valid_log"), today, "admin", why));
    CHECK_EQ(m.version(), 2); CHECK_EQ(m.history_size(), size_t(2));
    CHECK(m.rollback(today, "admin", why)); CHECK_EQ(m.version(), 1); CHECK_EQ(m.cfg().get("pd.plane_offset"), 9.0); CHECK_EQ(m.audit().back().action, std::string("rollback_config"));
    CHECK(!m.rollback(today, "admin", why));                       // nothing earlier
    ConfigManager one(k1); CHECK(!one.rollback(today, "admin", why));
    // history keeps at most the last 3 verified bundles
    ConfigManager h(k1); h.apply(B("v1_valid"), today, "a", why); h.apply(B("v2_valid_log"), today, "a", why); h.apply(B("v5_rotate"), today, "a", why);
    h.apply(B("v6_signed_by_new_key"), today, "a", why); CHECK(h.history_size() <= 3);
  }
  { // kill switch: switchable tools, protected exceptions, messages by language, min app version
    ConfigManager m(k1); std::string why;
    CHECK(m.apply(B("v8_killswitch"), today, "admin", why));
    CHECK(!m.tool_enabled("pd")); CHECK(m.tool_enabled("cycle")); CHECK(m.tool_enabled("fit"));
    CHECK(m.tool_enabled("emergency")); CHECK(m.tool_enabled("danger_signs")); CHECK(m.tool_enabled("disclaimers")); CHECK(m.tool_enabled("about")); CHECK(m.tool_enabled("backup")); CHECK(m.tool_enabled("delete_data")); CHECK(m.tool_enabled("support"));
    CHECK(m.tool_message("pd", "en").find("Temporarily unavailable. Please update the app or try again later.") == 0); CHECK(m.tool_message("pd", "en").find("Update pending.") != std::string::npos); CHECK(m.tool_message("pd", "sw").find("Sasisho linakuja.") != std::string::npos);
    ConfigManager g(k1); g.apply(B("v9_minapp"), today, "admin", why);
    CHECK(!g.tool_enabled("fit", "1.0.0")); CHECK(g.tool_enabled("fit", "2.0.0")); CHECK(g.tool_enabled("fit", "2.1.3"));
    ConfigManager defaults(k1); for (auto& t : switchable()) CHECK(defaults.tool_enabled(t));
  }
  { // invalid input never crashes and never applies
    ConfigManager m(k1);
    for (const char* n : {"bad_range", "bad_status", "v2_forged_log"}) { Applied a = m.preview(B(n), today); CHECK(!a.accepted); CHECK(!a.reason.empty()); }
    for (const char* s : {"", "{", "[]", "{\"format\":\"x\"}", "{\"format\":\"kipimo-config-bundle-1\",\"payload\":\"{\"}", "{\"format\":\"kipimo-config-bundle-1\",\"payload\":\"{}\",\"sig\":\"zz\"}"}) { Applied a = m.preview(s, today); CHECK(!a.accepted); }
    std::string t = B("v1_valid"); t[t.size() / 2] ^= 0x01; Applied a = m.preview(t, today); CHECK(!(a.accepted && a.signature_ok));
    CHECK_EQ(m.version(), 0); CHECK_EQ(m.cfg().get("cycle.luteal"), 14.0);
  }
  { // hash chain: valid logs verify; any edit, deletion or reorder fails; the head matches the signed bundle
    auto log = log_from_json(man.find("log") ? *man.find("log") : Json::array());
    ChainResult r = verify_chain(log); CHECK(r.ok); CHECK_EQ(r.head.size(), size_t(64));
    auto edit = log; edit[0].newv = "12"; CHECK(!verify_chain(edit).ok);
    auto cfgfile = log_from_json(load("../config/changelog.json"));
    CHECK(cfgfile.size() >= 6); CHECK(verify_chain(cfgfile).ok);
    std::string head0 = verify_chain(cfgfile).head;
    for (size_t i = 0; i < cfgfile.size(); i++) { auto del = cfgfile; del.erase(del.begin() + long(i)); auto dr = verify_chain(del); if (i + 1 < cfgfile.size()) CHECK(!dr.ok); else { CHECK(dr.ok); CHECK(dr.head != head0); }   /* a truncated tail is caught by the head hash that the signed bundle carries */ auto ed = cfgfile; ed[i].reason += "x"; auto cr = verify_chain(ed); CHECK(!cr.ok && cr.bad_index == int(i)); }
    auto re = cfgfile; std::swap(re[1], re[2]); CHECK(!verify_chain(re).ok);
    auto bad_prev = cfgfile; bad_prev[2].prev = std::string(64, 'a'); CHECK(!verify_chain(bad_prev).ok);
    Json p = Json::parse(Json::parse(B("v2_valid_log")).str("payload")); CHECK_EQ(p.str("changelog_head"), verify_chain(log_from_json(*p.find("changelog"))).head);
  }
  { // disclaimers: exact lines, every one approved in the change log, a wording change without approval fails
    Json S = load("../shared/clinical_strings.json");
    std::map<std::string, std::string> t;
    for (auto& kv : S.find("disclaimers")->obj()) { t[kv.first] = kv.second.str("en"); for (const char* L : {"sw", "fr", "pt", "hi"}) { CHECK(!kv.second.str(L).empty()); t[kv.first + "_" + L] = kv.second.str(L); } }
    CHECK_EQ(t["pd"], std::string("Not proven yet. Please consult your nearest medical facility."));
    CHECK_EQ(t["fit"], std::string("Not proven yet. A qualified optician must confirm these measurements before lenses are made."));
    CHECK_EQ(t["cycle"], std::string("Estimate only. Not a contraceptive and not a diagnosis. Please consult your nearest medical facility."));
    CHECK_EQ(t["pd_sw"], std::string("Haijathibitishwa bado. Tafadhali wasiliana na kituo cha afya kilicho karibu nawe."));
    CHECK_EQ(t["cycle_sw"], std::string("Makadirio tu. Si njia ya kuzuia mimba wala utambuzi. Tafadhali wasiliana na kituo cha afya kilicho karibu nawe."));
    CHECK_EQ(t["fit_sw"], std::string("Haijathibitishwa bado. Mtaalamu wa miwani aliyehitimu athibitishe vipimo hivi kabla ya lenzi kutengenezwa."));
    auto log = log_from_json(load("../config/changelog.json"));
    CHECK(unapproved_disclaimers(t, log).empty());
    auto t2 = t; t2["pd"] += " Really."; auto bad = unapproved_disclaimers(t2, log); CHECK_EQ(bad.size(), size_t(1)); CHECK_EQ(bad[0], std::string("pd"));
    for (auto& kv : t) CHECK_EQ(kv.second.find('\n'), std::string::npos);        // one line
  }
  { // wording lint over every shipped string, English and Swahili; every English key has a Swahili entry
    Json S = load("../shared/clinical_strings.json");
    std::vector<std::string> banned; for (auto& b : S.find("banned")->arr()) banned.push_back(b.as_str());
    CHECK(banned.size() >= 13);
    auto scan = [&](const std::string& s) { return banned_hits(s, banned); };
    int checked = 0;
    for (auto& kv : S.find("strings")->obj()) { CHECK(scan(kv.first).empty()); CHECK(scan(kv.second.as_str()).empty()); CHECK(!kv.second.as_str().empty()); checked++; }
    for (auto& kv : S.find("disclaimers")->obj()) { CHECK(scan(kv.second.str("en")).empty()); for (const char* L : {"sw", "fr", "pt", "hi"}) CHECK(scan(kv.second.str(L)).empty()); }
    for (auto& kv : S.find("required")->obj()) { CHECK(scan(kv.second.str("en")).empty()); for (const char* L : {"sw", "fr", "pt", "hi"}) CHECK(!kv.second.str(L).empty()); }
    CHECK(checked > 60);
    CHECK_EQ(S.find("meta")->str("sw_review"), std::string("needs native-speaker and clinician review"));
    // the lint really fires
    for (const char* bad : {"These are SAFE DAYS", "Low chance today", "Guaranteed result", "You can't get pregnant now", "You are pregnant", "Clinically proven", "Certified", "Clinical grade", "Medical grade", "accurate to 0.1 mm", "This PD is validated", "Unsafe days ahead"}) CHECK(!scan(bad).empty());
    CHECK(!scan("A high chance of getting pregnant").empty()); CHECK(scan("Fertile window (estimate). A high chance of getting pregnant is possible, this is an estimate").empty());
    CHECK(scan("Prototype. Not clinically validated.").empty()); CHECK(scan("It has not been validated.").empty()); CHECK(!scan("Validated for clinics").empty());
    CHECK(scan("Fertile window (estimate)").empty());
  }
  { // language packs: required strings and a named reviewer are both needed before a pack can be chosen
    Json S = load("../shared/clinical_strings.json");
    LangPack sw; sw.code = "sw"; sw.name = "Kiswahili"; sw.review_status = "needs review";
    for (auto& kv : S.find("required")->obj()) sw.strings[kv.first] = kv.second.str("sw");
    sw.strings["disclaimer_pd"] = S.find("disclaimers")->find("pd")->str("sw"); sw.strings["disclaimer_fit"] = S.find("disclaimers")->find("fit")->str("sw"); sw.strings["disclaimer_cycle"] = S.find("disclaimers")->find("cycle")->str("sw");
    CHECK(pack_complete(sw)); CHECK(!pack_selectable(sw)); CHECK(pack_shows_review_banner(sw));       // complete but unreviewed: shows the review banner, stays hidden from the selector
    sw.review_status = "reviewed"; CHECK(!pack_selectable(sw)); sw.reviewer = "Named reviewer"; CHECK(pack_selectable(sw)); CHECK(!pack_shows_review_banner(sw));
    LangPack x = sw; x.strings.erase("danger_msg"); CHECK(!pack_complete(x)); CHECK(!pack_selectable(x));
    LangPack e; e.code = "xx"; e.review_status = "reviewed"; e.reviewer = "R"; CHECK(!pack_selectable(e));                       // the empty template cannot be selected
  }
}
