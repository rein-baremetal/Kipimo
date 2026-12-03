// Tests for the health core (dates, config, cycle, pregnancy, PD). `health_tests --emit tests/health_golden.json` writes the fixtures the Kotlin port is checked against.
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <random>

#include "../src/health.hpp"
#include "../src/pd.hpp"

using namespace kp;
using namespace kp::health;
static int g_fail = 0, g_checks = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_fail++; std::fprintf(stderr, "FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { g_checks++; auto _a = (a); auto _b = (b); if (!(_a == _b)) { g_fail++; std::cerr << "FAIL " << __FILE__ << ":" << __LINE__ << "  " << #a << " == " << #b << "  (" << _a << " vs " << _b << ")\n"; } } while (0)

static Json golden = Json::array();
static int64_t D(int y, int m, int d) { return civil_to_days(y, m, d); }
static Json jvec(const std::vector<int64_t>& v) { Json a = Json::array(); for (auto x : v) a.push(int64_t(x)); return a; }

static CycleIn regular(int64_t first, int len, int n, int64_t today_off = 3) {
  CycleIn in;
  for (int i = 0; i < n; i++) in.starts.push_back(first + int64_t(i) * len);
  in.today = in.starts.back() + today_off;
  return in;
}
static Json cycle_json(const CycleIn& in, const CycleOut& o) {
  Json j = Json::object(), i = Json::object(), r = Json::object();
  i.set("starts", jvec(in.starts)); i.set("today", in.today); i.set("lh", jvec(in.lh_pos)); i.set("egg", jvec(in.eggwhite)); i.set("ctx", int64_t(in.ctx));
  i.set("max_bleed", in.max_bleed_days); i.set("heavy", in.heavy_flow); i.set("pain", in.severe_pain);
  Json b = Json::array(); for (auto& t : in.bbt) { Json p = Json::array(); p.push(int64_t(t.day)); p.push(t.c); b.push(p); } i.set("bbt", b);
  r.set("status", o.status); r.set("reason", o.reason); r.set("confidence", o.confidence); r.set("n_cycles", o.n_cycles); r.set("median", o.median); r.set("sd", o.sd);
  r.set("has_next", o.has_next); r.set("next_lo", o.next_lo); r.set("next_hi", o.next_hi); r.set("next_c", o.next_c);
  r.set("has_ov", o.has_ov); r.set("ov_lo", o.ov_lo); r.set("ov_hi", o.ov_hi); r.set("has_fw", o.has_fw); r.set("fw_lo", o.fw_lo); r.set("fw_hi", o.fw_hi);
  r.set("late", o.late); r.set("ov_confirmed", o.ov_confirmed); r.set("ov_day", o.ov_day); r.set("luteal", o.luteal_used); r.set("luteal_source", o.luteal_source);
  r.set("lh_sign", o.lh_sign); r.set("mucus", o.mucus_sign); Json f = Json::array(); for (auto& s : o.flags) f.push(s); r.set("flags", f); r.set("completeness", o.completeness);
  j.set("kind", "cycle"); j.set("in", i); j.set("out", r);
  return j;
}
static CycleOut run(const char* name, CycleIn in, const Cfg& c) { CycleOut o = cycle_predict(in, c); Json j = cycle_json(in, o); j.set("name", name); golden.push(j); return o; }

static void test_dates() {
  CHECK_EQ(civil_to_days(1970, 1, 1), 0); CHECK_EQ(civil_to_days(2000, 3, 1), 11017); CHECK_EQ(civil_to_days(2024, 2, 29), 19782);
  CHECK_EQ(civil_to_days(2024, 3, 1) - civil_to_days(2024, 2, 28), 2);   // leap year
  CHECK_EQ(civil_to_days(2023, 3, 1) - civil_to_days(2023, 2, 28), 1);
  CHECK_EQ(civil_to_days(2100, 3, 1) - civil_to_days(2100, 2, 28), 1);   // 2100 is not a leap year
  CHECK_EQ(civil_to_days(2000, 3, 1) - civil_to_days(2000, 2, 28), 2);   // 2000 is
  CHECK_EQ(civil_to_days(2027, 1, 1) - civil_to_days(2026, 12, 31), 1);  // year end
  CHECK_EQ(weekday(0), 4); CHECK_EQ(weekday(civil_to_days(2026, 11, 21)), 6);   // Thursday 1970-01-01, Saturday 2026-11-21
  for (int64_t d = -800000; d < 800000; d += 997) { int y, m, dd; days_to_civil(d, y, m, dd); CHECK_EQ(civil_to_days(y, m, dd), d); if (d > 0 && d < 40000) { CHECK(m >= 1 && m <= 12 && dd >= 1 && dd <= 31); } }
  int y, m, d; days_to_civil(civil_to_days(2024, 12, 31) + 1, y, m, d); CHECK(y == 2025 && m == 1 && d == 1);
  CHECK(leap(2024) && !leap(2100) && leap(2000));
}

static void test_config() {
  Cfg c = Cfg::defaults();
  CHECK(c.notice.empty());
  for (auto& i : c.items) { CHECK(Cfg::valid_status(i.status)); CHECK(!i.source.empty()); if (!i.is_text) CHECK(i.value >= i.lo && i.value <= i.hi); }
  std::string text = c.to_json().dump();
  Cfg r = Cfg::load(text);
  CHECK(r.notice.empty()); CHECK_EQ(r.get("cycle.luteal"), 14.0);
  // invalid files fall back to defaults with a visible notice
  const char* bad[] = {"", "{", "[]", "{\"config_version\":\"1\"}", "{\"config_version\":\"1\",\"items\":{\"nope\":{\"value\":1,\"status\":\"placeholder\"}}}",
                       "{\"config_version\":\"1\",\"items\":{\"cycle.luteal\":{\"value\":99,\"status\":\"placeholder\"}}}",
                       "{\"config_version\":\"1\",\"items\":{\"cycle.luteal\":{\"value\":14,\"status\":\"validated\"}}}"};
  for (auto* b : bad) { Cfg x = Cfg::load(b); CHECK(!x.notice.empty()); CHECK_EQ(x.get("cycle.luteal"), 14.0); }
  Cfg ok = Cfg::load("{\"config_version\":\"2.1\",\"items\":{\"cycle.luteal\":{\"value\":13,\"status\":\"clinic-approved\",\"source\":\"clinic\"}}}");
  CHECK(ok.notice.empty()); CHECK_EQ(ok.get("cycle.luteal"), 13.0); CHECK_EQ(ok.version, std::string("2.1")); CHECK_EQ(ok.status("cycle.luteal"), std::string("clinic-approved"));
}

static void test_cycle() {
  Cfg c = Cfg::defaults();
  int64_t t0 = D(2026, 1, 1);
  auto a = run("regular28", regular(t0, 28, 7), c);
  CHECK_EQ(a.status, std::string("ok")); CHECK_EQ(a.median, 28.0); CHECK(a.has_next && a.has_fw && a.has_ov); CHECK_EQ(a.confidence, std::string("Good"));
  int64_t last = t0 + 6 * 28;
  CHECK_EQ(a.next_c, last + 28); CHECK_EQ(a.next_hi - a.next_lo, 2);               // minimum one day each side
  CHECK_EQ(a.ov_lo, last + 28 - 14 - 2); CHECK_EQ(a.fw_lo, a.ov_lo - 5); CHECK_EQ(a.fw_hi, a.ov_hi + 1);
  auto b = run("regular32", regular(t0, 32, 5), c);
  CHECK_EQ(b.median, 32.0); CHECK_EQ(b.confidence, std::string("Fair")); CHECK_EQ(b.status, std::string("ok"));
  CycleIn v; int64_t d = t0; int L[] = {26, 30, 27, 31, 28, 29}; v.starts.push_back(d); for (int x : L) { d += x; v.starts.push_back(d); } v.today = d + 2;
  auto vv = run("variable", v, c);
  CHECK(vv.sd > 1.5 && vv.sd < 3); CHECK(vv.has_fw); CHECK(vv.next_hi - vv.next_lo >= 5);
  CycleIn o = regular(t0, 28, 7); o.starts[4] += 40; for (size_t i = 5; i < o.starts.size(); i++) o.starts[i] += 40; o.today = o.starts.back() + 3; // one 68-day gap and one 28 after it
  auto out = run("one_outlier", o, c);
  CHECK(out.sd < 2.0);                                                              // the outlier does not inflate the spread
  CycleIn miss = regular(t0, 28, 6); miss.starts.erase(miss.starts.begin() + 3);   // a month with no logged period
  auto ms = run("missing_month", miss, c);
  CHECK(std::find(ms.flags.begin(), ms.flags.end(), "missed_or_split_cycles") != ms.flags.end()); CHECK(ms.completeness < 0.9); CHECK_EQ(ms.median, 28.0); CHECK(ms.sd < 0.5);
  auto few = run("one_cycle", regular(t0, 28, 2), c);
  CHECK_EQ(few.status, std::string("not_enough_data")); CHECK(!few.has_next && !few.has_fw);
  auto two = run("two_cycles", regular(t0, 28, 3), c);
  CHECK(two.has_next); CHECK(!two.has_fw); CHECK_EQ(two.status, std::string("not_enough_regular_data"));   // 2 cycles: a next-period range yes, a fertile window no
  CycleIn irr; d = t0; int IL[] = {21, 40, 25, 45, 23, 38}; irr.starts.push_back(d); for (int x : IL) { d += x; irr.starts.push_back(d); } irr.today = d + 2;
  auto ir = run("irregular", irr, c);
  CHECK_EQ(ir.status, std::string("not_enough_regular_data")); CHECK_EQ(ir.reason, std::string("irregular_sd")); CHECK(!ir.has_fw && !ir.has_ov);
  auto longc = run("long_cycles", regular(t0, 40, 6), c);
  CHECK_EQ(longc.reason, std::string("atypical_length")); CHECK(!longc.has_fw);
  const uint32_t ctxs[] = {HORMONAL, POSTPARTUM, BREASTFEEDING, STOPPED_HORMONAL, PERIMENOPAUSE, EARLY_YEARS};
  for (uint32_t cx : ctxs) { CycleIn s = regular(t0, 28, 7); s.ctx = cx; auto so = cycle_predict(s, c); CHECK_EQ(so.status, std::string("suppressed")); CHECK(!so.has_fw && !so.has_ov); CHECK(so.has_next); }
  { CycleIn s = regular(t0, 28, 7); s.ctx = HORMONAL; run("suppressed_hormonal", s, c); }
  { CycleIn s = regular(t0, 28, 7); s.ctx = PREGNANT; auto po = cycle_predict(s, c); CHECK(!po.has_next && !po.has_fw); }    // pregnancy pauses predictions
  // late period, future-dated entries, flags
  CycleIn late = regular(t0, 28, 6, 28 + 4 + 8); auto lo = run("late", late, c); CHECK(lo.late);
  CycleIn ontime = regular(t0, 28, 6, 30); CHECK(!cycle_predict(ontime, c).late);
  CycleIn fut = regular(t0, 28, 6); fut.starts.push_back(fut.today + 20); auto fo = cycle_predict(fut, c); CHECK_EQ(fo.ignored_future, 1); CHECK_EQ(fo.n_cycles, 5);
  CycleIn fl = regular(t0, 28, 6); fl.max_bleed_days = 9; fl.heavy_flow = true; fl.severe_pain = true;
  auto fo2 = run("flags", fl, c); CHECK(std::find(fo2.flags.begin(), fo2.flags.end(), "long_bleeding") != fo2.flags.end() && std::find(fo2.flags.begin(), fo2.flags.end(), "very_heavy_flow") != fo2.flags.end());
  CycleIn am = regular(t0, 28, 6, 100); CHECK(std::find(cycle_predict(am, c).flags.begin(), cycle_predict(am, c).flags.end(), "no_period_90_days") != cycle_predict(am, c).flags.end());
  CycleIn amb = am; amb.ctx = BREASTFEEDING; { auto r = cycle_predict(amb, c); CHECK(std::find(r.flags.begin(), r.flags.end(), "no_period_90_days") == r.flags.end()); }
}

static void test_signs() {
  Cfg c = Cfg::defaults();
  int64_t t0 = D(2026, 1, 1);
  CycleIn in = regular(t0, 28, 7, 20);
  int64_t last = in.starts.back();
  // baseline 36.3, rise to 36.6 from day last+13 for 3 days: ovulation (confirmed in hindsight) is the day before the rise
  for (int k = 0; k <= 19; k++) in.bbt.push_back({last + k, k >= 13 && k <= 15 ? 36.6 : 36.3});
  auto o = run("bbt_confirmed", in, c);
  CHECK(o.ov_confirmed); CHECK_EQ(o.ov_day, last + 12);
  CycleIn flat = in; for (auto& t : flat.bbt) t.c = 36.3; CHECK(!cycle_predict(flat, c).ov_confirmed);
  CycleIn two = in; for (auto& t : two.bbt) if (t.day == last + 15) t.c = 36.3; CHECK(!cycle_predict(two, c).ov_confirmed);       // only 2 days high
  CycleIn small = in; for (auto& t : small.bbt) if (t.c > 36.5) t.c = 36.45; CHECK(!cycle_predict(small, c).ov_confirmed);        // rise of 0.15 is below 0.2
  CycleIn gap = in; gap.bbt.erase(gap.bbt.begin() + 9); CHECK(!cycle_predict(gap, c).ov_confirmed);                               // a missing baseline day
  CycleIn imp = in; for (auto& t : imp.bbt) if (t.day == last + 14) t.c = 42.0; CHECK(!cycle_predict(imp, c).ov_confirmed);       // implausible reading is ignored
  CycleIn lh = regular(t0, 28, 7, 15); lh.lh_pos.push_back(lh.starts.back() + 12); lh.eggwhite.push_back(lh.starts.back() + 11);
  auto lo = run("lh_mucus", lh, c);
  CHECK(lo.lh_sign && lo.lh_lo == lh.starts.back() + 13 && lo.lh_hi == lh.starts.back() + 14); CHECK(lo.mucus_sign); CHECK(!lo.ov_confirmed);   // predicted, not confirmed
  // the person's own luteal phase is learned from confirmed ovulations
  CycleIn own = regular(t0, 28, 6, 3);
  for (size_t i = 0; i + 1 < own.starts.size(); i++) for (int k = 0; k < 28; k++) own.bbt.push_back({own.starts[i] + k, k >= 15 && k <= 17 ? 36.7 : 36.3});   // ovulation day = start+14, next start at +28: luteal 14
  auto ow = cycle_predict(own, c); CHECK_EQ(ow.luteal_source, std::string("own")); CHECK_EQ(ow.luteal_used, 13.0 + 1.0);
  CycleIn own2 = own; for (auto& t : own2.bbt) { int64_t k = (t.day - own2.starts[0]) % 28; t.c = (k >= 17 && k <= 19) ? 36.7 : 36.3; }
  auto ow2 = run("own_luteal", own2, c); CHECK_EQ(ow2.luteal_source, std::string("own")); CHECK_EQ(ow2.luteal_used, 12.0);
}

static void test_antimisuse() {
  Cfg c = Cfg::defaults();
  int64_t today = D(2026, 11, 21);
  CHECK_EQ(check_entry(today + 1, today, today, {}, c), std::string("future_ignored"));
  CHECK_EQ(check_entry(today - 70, today, today, {}, c), std::string("backdated_flag"));
  CHECK_EQ(check_entry(today - 5, today - 3, today, {}, c), std::string("clock_backwards"));
  CHECK_EQ(check_entry(today - 5, today, today, {today - 5}, c), std::string("duplicate"));
  CHECK_EQ(check_entry(today - 5, today, today - 1, {}, c), std::string("ok"));
  CHECK(temp_plausible(36.5, c)); CHECK(!temp_plausible(42.0, c)); CHECK(!temp_plausible(30.0, c));
}

static void test_preg() {
  Cfg c = Cfg::defaults();
  int64_t lmp = D(2026, 1, 5);
  PregIn in; in.has_lmp = true; in.lmp = lmp; in.today = lmp + 15 * 7;
  auto o = preg_calc(in, c);
  CHECK(o.valid); CHECK_EQ(o.due, lmp + 280); CHECK_EQ(o.weeks, 15); CHECK_EQ(o.days, 0); CHECK_EQ(o.month, 4); CHECK_EQ(o.trimester, 2); CHECK_EQ(o.days_to_due, 280 - 105);
  { Json j = Json::object(), i = Json::object(), r = Json::object(); i.set("today", in.today); i.set("lmp", lmp); j.set("kind", "preg"); j.set("name", "lmp15w"); r.set("due", o.due); r.set("weeks", o.weeks); r.set("days", o.days); r.set("month", o.month); r.set("tri", o.trimester); r.set("anc", o.next_anc_week); r.set("method", o.method); j.set("in", i); j.set("out", r); golden.push(j); }
  struct { int ga; int tri; int mo; } edges[] = {{97, 1, 4}, {98, 2, 4}, {195, 2, 7}, {196, 3, 7}, {0, 1, 1}, {30, 1, 1}, {31, 1, 2}, {279, 3, 10}};
  for (auto& e : edges) { PregIn p; p.has_lmp = true; p.lmp = lmp; p.today = lmp + e.ga; auto r = preg_calc(p, c); CHECK_EQ(r.trimester, e.tri); CHECK_EQ(r.month, e.mo); }
  { PregIn p = in; p.today = lmp + 13 * 7 + 6; auto r = preg_calc(p, c); CHECK_EQ(r.weeks, 13); CHECK_EQ(r.days, 6); CHECK_EQ(r.trimester, 1); }
  { PregIn p = in; p.today = lmp + 14 * 7; CHECK_EQ(preg_calc(p, c).trimester, 2); }
  { PregIn p = in; p.today = lmp + 27 * 7 + 6; CHECK_EQ(preg_calc(p, c).trimester, 2); }
  { PregIn p = in; p.today = lmp + 28 * 7; CHECK_EQ(preg_calc(p, c).trimester, 3); }
  // antenatal contacts
  { PregIn p = in; p.today = lmp + 10 * 7; auto r = preg_calc(p, c); CHECK_EQ(r.next_anc_week, 12); CHECK_EQ(r.next_anc_day, lmp + 84); CHECK_EQ(int(r.anc_weeks.size()), 8); }
  { PregIn p = in; p.today = lmp + 12 * 7 + 1; CHECK_EQ(preg_calc(p, c).next_anc_week, 20); }
  { PregIn p = in; p.today = lmp + 41 * 7; CHECK_EQ(preg_calc(p, c).next_anc_week, 0); }
  // re-dating: a 10-week scan that differs from LMP by 4 days keeps LMP, by 8 days uses the scan
  { PregIn p; p.has_lmp = true; p.lmp = lmp; p.has_scan = true; p.scan_day = lmp + 70; p.scan_ga_days = 70 + 4; p.today = lmp + 80; auto r = preg_calc(p, c); CHECK_EQ(r.method, std::string("lmp")); CHECK(!r.redated); CHECK_EQ(r.due, lmp + 280); }
  { PregIn p; p.has_lmp = true; p.lmp = lmp; p.has_scan = true; p.scan_day = lmp + 70; p.scan_ga_days = 70 + 8; p.today = lmp + 80; auto r = preg_calc(p, c); CHECK_EQ(r.method, std::string("scan")); CHECK(r.redated); CHECK_EQ(r.due, lmp + 70 - 78 + 280); CHECK_EQ(r.diff_days, 8); }
  { PregIn p; p.has_lmp = true; p.lmp = lmp; p.has_scan = true; p.scan_day = lmp + 40; p.scan_ga_days = 40 + 6; p.today = lmp + 50; CHECK(preg_calc(p, c).redated); }      // under 9 weeks the threshold is 5 days
  { PregIn p; p.has_scan = true; p.scan_day = lmp + 60; p.scan_ga_days = 60; p.today = lmp + 70; auto r = preg_calc(p, c); CHECK_EQ(r.method, std::string("scan")); CHECK_EQ(r.due, lmp + 280); }
  // refusals
  { PregIn p; CHECK(!preg_calc(p, c).valid); }
  { PregIn p = in; p.today = lmp - 1; CHECK_EQ(preg_calc(p, c).why, std::string("future_lmp")); }
  { PregIn p = in; p.today = lmp + 400; CHECK_EQ(preg_calc(p, c).why, std::string("implausible_ga")); }
  // danger signs
  std::string list = c.find("preg.danger_signs")->text;
  CHECK(danger_any({"bleeding"}, list)); CHECK(danger_any({"fever", "x"}, list)); CHECK(danger_any({"baby_moving_less"}, list)); CHECK(!danger_any({}, list)); CHECK(!danger_any({"tired"}, list));
  CHECK(danger_any({"foul_discharge"}, c.find("post.danger_signs")->text)); CHECK(!danger_any({"foul_discharge"}, list));
}

// A population of synthetic people with known cycle and luteal variability. The stated ranges must contain the truth often enough.
static void test_simulation() {
  Cfg c = Cfg::defaults();
  std::mt19937_64 g(2026);
  std::normal_distribution<double> N(0, 1);
  int people = 4000, in_next = 0, in_ov = 0, in_fw = 0, shown_fw = 0;
  for (int p = 0; p < people; p++) {
    double mu = 26 + double(g() % 9), sdc = 1.0 + double(g() % 20) / 10.0;     // mean 26 to 34 days, SD 1 to 3
    double lut = 12.5 + double(g() % 30) / 10.0, sdl = 1.0;
    CycleIn in; int64_t d = 20000;
    in.starts.push_back(d);
    for (int i = 0; i < 6; i++) { d += int64_t(std::lround(mu + sdc * N(g))); in.starts.push_back(d); }
    in.today = d + 2;
    int64_t next_len = int64_t(std::lround(mu + sdc * N(g)));
    int64_t true_next = d + next_len;
    int64_t true_ov = true_next - int64_t(std::lround(lut + sdl * N(g)));
    auto o = cycle_predict(in, c);
    if (!o.has_next) continue;
    if (true_next >= o.next_lo && true_next <= o.next_hi) in_next++;
    if (o.has_ov) { shown_fw++; if (true_ov >= o.ov_lo && true_ov <= o.ov_hi) in_ov++; if (true_ov >= o.fw_lo && true_ov <= o.fw_hi) in_fw++; }
  }
  double cn = double(in_next) / people, co = shown_fw ? double(in_ov) / shown_fw : 0;
  std::printf("  simulation: next-period range contains the truth %.1f%% of %d people; ovulation range %.1f%% of %d with a window shown\n", cn * 100, people, co * 100, shown_fw);
  CHECK(cn >= c.get("cycle.coverage_floor")); CHECK(co >= c.get("cycle.coverage_floor") - 0.05); CHECK(shown_fw > people / 2);
}

int main(int argc, char** argv) {
  if (argc > 2 && std::string(argv[1]) == "--emit-cfg") { std::ofstream f(argv[2]); f << Cfg::defaults().to_json().dump(); std::printf("wrote %s\n", argv[2]); return 0; }
  struct T { const char* n; void (*f)(); } tests[] = {{"dates", test_dates}, {"config", test_config}, {"cycle", test_cycle}, {"signs", test_signs}, {"antimisuse", test_antimisuse}, {"preg", test_preg}, {"simulation", test_simulation}};
  for (auto& t : tests) { int b = g_fail; t.f(); std::printf("%-12s %s\n", t.n, g_fail == b ? "ok" : "FAILED"); }
  extern void pd_tests(Json& golden, int& fails, int& checks);
  pd_tests(golden, g_fail, g_checks);
  extern void fit_tests(int& fails, int& checks);
  { int b = g_fail; fit_tests(g_fail, g_checks); std::printf("%-12s %s\n", "fit", g_fail == b ? "ok" : "FAILED"); }
  extern void gov_tests(int& fails, int& checks);
  { int b = g_fail; gov_tests(g_fail, g_checks); std::printf("%-12s %s\n", "governance", g_fail == b ? "ok" : "FAILED"); }
  std::printf("%d checks, %d failed\n", g_checks, g_fail);
  if (argc > 2 && std::string(argv[1]) == "--emit") { std::ofstream f(argv[2]); f << golden.dump(); std::printf("wrote %s (%zu cases)\n", argv[2], golden.arr().size()); }
  return g_fail;
}
