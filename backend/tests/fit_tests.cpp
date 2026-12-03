// Frame-fitting tests: hand-calculated golden values, a physical simulation, refusals and uncertainty behaviour.
#include <cstdio>
#include <iostream>
#include <random>

#include "../src/fit.hpp"

using namespace kp;
using namespace kp::fit;
static int* F; static int* C;
#define CHECK(c) do { (*C)++; if (!(c)) { (*F)++; std::fprintf(stderr, "FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { (*C)++; auto _a = (a); auto _b = (b); if (!(_a == _b)) { (*F)++; std::cerr << "FAIL " << __FILE__ << ":" << __LINE__ << "  " << #a << " == " << #b << "  (" << _a << " vs " << _b << ")\n"; } } while (0)
#define CHECK_NEAR(a, b, tol) do { (*C)++; double _a = (a), _b = (b); if (!(std::fabs(_a - _b) <= (tol))) { (*F)++; std::cerr << "FAIL " << __FILE__ << ":" << __LINE__ << "  " << #a << " ~ " << #b << "  (" << _a << " vs " << _b << ")\n"; } } while (0)

static Cam cam1500() { Cam c; c.fx = 1500; c.fy = 1500; c.cx = 960; c.cy = 540; c.focal_source = "intrinsics"; c.intrinsics_trusted = true; c.w = 1920; c.h = 1080; return c; }

struct Face { double A = 52, DBL = 18, B = 40, far = 62, d = 350, v = 13, R = 13.5, noise = 0, roll = 0, level = 0, ypupil = 0; uint64_t seed = 1; };
// Glasses plane at distance d, pupil plane d + v behind it, eyes converged on the camera at the origin. Pins are the projected points.
static Shot simulate(const Face& f, const Calib* cal_override = nullptr) {
  std::mt19937_64 g(f.seed); std::normal_distribution<double> N(0, 1);
  Shot s; s.cam = cam1500(); s.d_mm = f.d; s.level_deg = f.level; s.frame_roll_deg = f.roll; s.width_px = 4000; s.sharp = 0.95; s.light = 0.9;
  auto proj = [&](double x, double y, double z) { return P2{960 + 1500 * x / z + f.noise * N(g), 540 + 1500 * y / z + f.noise * N(g)}; };
  double zl = f.d, zp = f.d + f.v;
  double rc_z = zp + f.R;
  auto pupil = [&](double sx) { double rx = sx * f.far / 2; double n = std::hypot(rx, rc_z); double dx = -rx / n, dz = -rc_z / n; return std::array<double, 2>{rx + f.R * dx, rc_z + f.R * dz}; };
  auto pr = pupil(-1), pl = pupil(+1);
  double half = f.DBL / 2;
  Pins& p = s.pins;
  p.pupR = proj(pr[0], f.ypupil, pr[1]); p.pupL = proj(pl[0], f.ypupil, pl[1]);
  p.lensR_out = proj(-(half + f.A), -f.B / 2, zl); p.lensR_in = proj(-half, -f.B / 2, zl); p.lensR_top = proj(-(half + f.A / 2), -f.B / 2, zl); p.lensR_bot = proj(-(half + f.A / 2), f.B / 2, zl);
  p.lensL_in = proj(half, -f.B / 2, zl); p.lensL_out = proj(half + f.A, -f.B / 2, zl); p.lensL_top = proj(half + f.A / 2, -f.B / 2, zl); p.lensL_bot = proj(half + f.A / 2, f.B / 2, zl);
  // the pins for the horizontal edges sit on the lens mid-line
  p.lensR_out.y = p.lensR_in.y = p.lensL_in.y = p.lensL_out.y = proj(0, 0, zl).y;
  p.bridge = proj(0, 0, zl);
  s.cal.source = "temple-code"; s.cal.real_mm = f.A; s.cal.a = p.lensR_out; s.cal.b = p.lensR_in;
  if (cal_override) s.cal = *cal_override;
  return s;
}

void fit_tests(int& fails, int& checks) {
  F = &fails; C = &checks;
  Cfg cfg = Cfg::defaults();
  // ---- temple code parser ----
  { auto a = parse_temple_code("54-18-140"); CHECK(a.ok && a.a == 54 && a.dbl == 18 && a.temple == 140);
    for (const char* s : {"54□18-140", "54 18 140", "54/18/140", "5418140", "54-18 145", " 54 - 18 - 140 "}) { auto c = parse_temple_code(s); CHECK(c.ok && c.a == 54 && c.dbl == 18); }
    auto b = parse_temple_code("52-17"); CHECK(b.ok && b.temple == 0 && b.a == 52 && b.dbl == 17);
    for (const char* s : {"", "54", "abc", "99-18-140", "54-50-140", "54-18-200", "30-18-140", "54-18-140-1"}) CHECK(!parse_temple_code(s).ok); }
  // ---- plane correction and decentration, ED, MBS by hand ----
  CHECK_NEAR(plane_scale(0.2, 350, 13), 0.2 * 363.0 / 350.0, 1e-12);
  CHECK_NEAR(decentration(52, 18, 31), 4.0, 1e-12); CHECK_NEAR(decentration(52, 18, 36), -1.0, 1e-12);
  CHECK_NEAR(mbs(75, 4, 2), 85.0, 1e-12); CHECK_NEAR(mbs(75, -1, 2), 79.0, 1e-12);
  CHECK_NEAR(ed_of({0, 0}, {{3, 4}, {-6, 8}, {1, 1}}, 2.0), 2 * 10 * 2.0, 1e-12);                  // farthest point (-6,8) is 10 px away
  // ---- hand-calculated exam in pixels: lens 52 x 40 mm at 0.2 mm/px, bridge 18 mm ----
  { Shot s; s.cam = cam1500(); s.d_mm = 350; s.width_px = 4000; s.sharp = 1; s.light = 1; s.level_deg = 0;
    Pins& p = s.pins;
    p.lensR_out = {300, 500}; p.lensR_in = {560, 500}; p.lensR_top = {430, 400}; p.lensR_bot = {430, 600};
    p.lensL_in = {650, 500}; p.lensL_out = {910, 500}; p.lensL_top = {780, 400}; p.lensL_bot = {780, 600}; p.bridge = {605, 500};
    p.pupR = {460, 500}; p.pupL = {750, 500};
    s.cal.source = "temple-code"; s.cal.real_mm = 52; s.cal.a = p.lensR_out; s.cal.b = p.lensR_in;
    One o = measure_one(cfg, s);
    CHECK(o.ok); CHECK_NEAR(o.scale_lens, 0.2, 1e-12); CHECK_NEAR(o.scale_pupil, 0.2 * 363 / 350, 1e-12);
    CHECK_NEAR(o.A.v, 52.0, 1e-9); CHECK_NEAR(o.DBL.v, 18.0, 1e-9); CHECK_NEAR(o.B.v, 40.0, 1e-9);
    double sp = 0.2 * 363 / 350;
    double ratio = o.pd.v / o.pdphoto.v;
    CHECK_NEAR(o.pdphoto.v, 290 * sp, 1e-9); CHECK_NEAR(o.pdR.v, 145 * sp * ratio, 1e-9); CHECK_NEAR(o.pdL.v, 145 * sp * ratio, 1e-9);     // monocular from the bridge centre at x = 605, same convergence model as the binocular value
    CHECK_NEAR(o.pdR.v + o.pdL.v, o.pd.v, 1e-9);
    CHECK_NEAR(o.decR.v, 35.0 - o.pdR.v, 1e-9);
    double edpx = std::hypot(460 - 300, 500 - 400) , ed = 2 * edpx * 0.2;
    CHECK_NEAR(o.EDR.v, std::max(ed, 2 * std::hypot(460 - 300, 500 - 600) * 0.2), 1e-9);
    CHECK_NEAR(o.MBSR.v, o.EDR.v + 2 * std::fabs(o.decR.v) + 2.0, 1e-9);
    CHECK_NEAR(o.hR.v, 100 * sp, 1e-9);                                                                                  // pupil to bottom of lens: 600 - 500 px
    CHECK(o.pd.v > o.pdphoto.v); CHECK(o.conv > 1.5 && o.conv < 3.5); CHECK(o.nearpd.v < o.pd.v); CHECK(o.nearpd.v > o.pdphoto.v - 0.5); }
  // ---- physical simulation: recovered within a small error ----
  { Face f; Shot s = simulate(f); FitResult r = measure(cfg, {s, s, s}, "photo-frame", true);
    CHECK(r.ok); CHECK_NEAR(r.pd.v, 62.0, 0.5); CHECK_NEAR(r.A.v, 52.0, 0.15); CHECK_NEAR(r.DBL.v, 18.0, 0.15); CHECK_NEAR(r.B.v, 40.0, 0.2); CHECK_NEAR(r.pdR.v + r.pdL.v, 62.0, 0.8);
    CHECK_NEAR(r.pdR.v, r.pdL.v, 0.2); CHECK(r.pd.u > 0.5 && r.pd.u < 4.0); CHECK(r.quality > 0.7); CHECK_EQ(r.text, std::string("Recorded")); CHECK(!r.single);
    CHECK(r.pd_photo.v < r.pd.v); CHECK(r.near_pd.v < r.pd.v); CHECK_EQ(r.cal_source, std::string("temple-code")); CHECK_NEAR(r.vertex, 13, 1e-12);
    // an uncorrected reading would be too small: show why the plane correction matters
    double uncorrected = r.pd_photo.v / ((350.0 + 13) / 350.0); CHECK(std::fabs(uncorrected - 59.6) > 1.0);
    std::printf("  fit simulation: PD %.2f (true 62), A %.2f, DBL %.2f, B %.2f, PD uncertainty %.2f mm, quality %.2f\n", r.pd.v, r.A.v, r.DBL.v, r.B.v, r.pd.u, r.quality); }
  // ---- sweeps with pin noise, distance, vertex ----
  { double worst = 0, sum = 0; int n = 0, in = 0;
    for (double d : {300.0, 350.0, 400.0}) for (double far : {56.0, 62.0, 68.0}) for (double v : {11.0, 13.0, 15.0}) {
      Face f; f.d = d; f.far = far; f.v = v; f.noise = 0.6; f.seed = uint64_t(d + far * 3 + v * 7);
      std::vector<Shot> ss; for (int k = 0; k < 3; k++) { f.seed += 17; ss.push_back(simulate(f)); }
      FitResult r = measure(cfg, ss, "photo-frame", true); if (!r.ok) continue;
      double e = r.pd.v - far; worst = std::max(worst, std::fabs(e)); sum += std::fabs(e); n++; if (std::fabs(e) <= r.pd.u) in++;
    }
    std::printf("  fit sweep: %d exams, mean |error| %.2f mm, worst %.2f mm, stated uncertainty contains the truth in %.0f%%\n", n, sum / std::max(1, n), worst, 100.0 * in / std::max(1, n));
    CHECK(n >= 20); CHECK(worst < 1.6); CHECK(double(in) / n >= 0.95); }
  // ---- refusals ----
  auto refused = [&](Shot s, const char* code) { FitResult r = measure(cfg, {s}, "photo-frame", true); CHECK(!r.ok); CHECK_EQ(r.code, std::string(code)); CHECK(!r.text.empty()); CHECK(r.pd.v == 0); };
  { Face f; Shot s = simulate(f); std::swap(s.pins.pupR, s.pins.pupL); refused(s, "sides_mirrored"); }
  { Face f; Shot s = simulate(f); s.mirrored_confirmed = false; refused(s, "sides_mirrored"); }
  { Face f; Shot s = simulate(f); s.level_deg = 4; FitResult r = measure(cfg, {s}, "photo-frame", true); CHECK(!r.ok); CHECK_EQ(r.code, std::string("pose")); CHECK_EQ(r.tip, std::string("Tilted 4 degrees. Retake level.")); CHECK_EQ(r.text, std::string("Retake the photo, keep the phone level and the face straight.")); }
  { Face f; f.roll = 5; refused(simulate(f), "pose"); }
  { Face f; f.d = 350; Shot s = simulate(f); s.cal.real_mm = 70; refused(s, "implausible"); }
  { Face f; Shot s = simulate(f); s.cal.b = s.cal.a; refused(s, "no_scale"); }
  { Face f; Shot s = simulate(f); s.pins.pupR.x = s.pins.lensR_out.x - 30; refused(s, "pupil_outside"); }
  { Face f; f.d = 1500; Shot s = simulate(f); refused(s, "lens_small"); }
  // ---- multi-shot agreement, single photo, widening ----
  { Face f; Shot a = simulate(f), b = simulate(f), c = simulate(f); Face g = f; g.far = 63.2; Shot far = simulate(g);
    FitResult r = measure(cfg, {a, b, far}, "photo-frame", true); CHECK(!r.ok); CHECK_EQ(r.code, std::string("vary")); CHECK_EQ(r.text, std::string("Results vary. Retake."));
    FitResult one = measure(cfg, {a}, "photo-frame", true), three = measure(cfg, {a, b, c}, "photo-frame", true); CHECK(one.ok && three.ok); CHECK(one.single); CHECK(std::find(one.flags.begin(), one.flags.end(), "single_photo") != one.flags.end()); CHECK(one.pd.u > three.pd.u);
    Shot u = a; u.intrinsics_known = false; FitResult ru = measure(cfg, {u, b, c}, "photo-frame", true); CHECK(ru.ok); CHECK(ru.pd.u > three.pd.u); CHECK(std::find(ru.flags.begin(), ru.flags.end(), "intrinsics_unknown") != ru.flags.end());
    FitResult ro = measure(cfg, {a, b, c}, "photo-frame", false); CHECK(ro.ok); CHECK(ro.pd.u > three.pd.u); CHECK(std::find(ro.flags.begin(), ro.flags.end(), "daily_check_overdue") != ro.flags.end());
    Shot imp = a; imp.imported = true; CHECK(std::find(measure(cfg, {imp}, "photo-frame", true).flags.begin(), measure(cfg, {imp}, "photo-frame", true).flags.end(), "imported_photo") != measure(cfg, {imp}, "photo-frame", true).flags.end()); }
  // ---- scale conflict: temple code against a card in the lens plane ----
  { Face f; Shot s = simulate(f); s.cal.has_card = true; s.cal.card_px = 85.6 / (0.2 * 1.06);      // the card says the scale is 6% different
    FitResult r = measure(cfg, {s}, "photo-frame", true); Shot ok = simulate(f); ok.cal.has_card = true; ok.cal.card_px = 85.6 / ((52.0 / dist(ok.pins.lensR_out, ok.pins.lensR_in)));
    FitResult good = measure(cfg, {ok}, "photo-frame", true);
    CHECK(r.ok); CHECK(r.scale_conflict); CHECK(std::find(r.flags.begin(), r.flags.end(), "scale_conflict") != r.flags.end()); CHECK(good.ok && !good.scale_conflict); CHECK(r.pd.u > good.pd.u); CHECK(r.quality < good.quality); }
  // ---- unknown distance uses the configured default and widens ----
  { Face f; Shot s = simulate(f); Shot unk = s; unk.d_mm = 0; FitResult a = measure(cfg, {s}, "photo-frame", true), b = measure(cfg, {unk}, "photo-frame", true); CHECK(a.ok && b.ok); CHECK(b.pd.u >= a.pd.u); CHECK_NEAR(b.d_used, cfg.get("fit.default_d"), 1e-9); }
  // ---- lens thickness estimate (placeholder constants) ----
  { Thick m = thickness(-4.0, 60, 1.5, 1.5, 1.5); CHECK_NEAR(m.edge, 1.5 + 4.0 * 900 / (2000.0 * 0.5), 1e-9); CHECK_NEAR(m.centre, 1.5, 1e-12);
    Thick p = thickness(+3.0, 60, 1.67, 1.5, 1.5); CHECK_NEAR(p.edge, 1.5, 1e-12); CHECK(p.centre > p.edge);
    Thick hi = thickness(-4.0, 60, 1.74, 1.5, 1.5); CHECK(hi.edge < m.edge); }
  CHECK_EQ(refusal("sides_mirrored"), std::string("Right and left look swapped. Confirm which side is the patient's right."));
}
