// PD engine tests on ray-traced synthetic scenes: pinhole camera, radial distortion, a card in a different depth plane,
// exact eye-rotation convergence geometry, natural micro-motion. The forward model is independent of the engine's formulas.
#include <cstdio>
#include <iostream>
#include <random>

#include "../src/pd.hpp"

using namespace kp;
using namespace kp::pd;
static int* F; static int* C;
#define CHECK(c) do { (*C)++; if (!(c)) { (*F)++; std::fprintf(stderr, "FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { (*C)++; auto _a = (a); auto _b = (b); if (!(_a == _b)) { (*F)++; std::cerr << "FAIL " << __FILE__ << ":" << __LINE__ << "  " << #a << " == " << #b << "  (" << _a << " vs " << _b << ")\n"; } } while (0)

struct Scene {
  double far = 62, De = 360, offset = 10, yaw = 0, pitch = 0, roll = 0, iris_mm = 11.7, fx = 1500, k1 = 0, noise = 0.3, card_noise = 0.5, light = 0.9, sharp = 0.9, motion = 0.5, screen = 0.1;
  double card_y = -62, Rrot = 13.5, jitter = 0.15, nose_shift_mm = 0, fps = 30;
  bool card = true, mirrored = false, eyes_ok = true, stat = false, swap = false;
  int frames = 75, trials = 3; uint32_t gates = 0; uint64_t seed = 1;
  double trial_shift = 0;   // adds this many mm to the true PD of the last trial
};
struct V3 { double x, y, z; };
static V3 rot(V3 v, double yaw, double pitch, double roll) {
  double cy = std::cos(rad(yaw)), sy = std::sin(rad(yaw)), cp = std::cos(rad(pitch)), sp = std::sin(rad(pitch)), cr = std::cos(rad(roll)), sr = std::sin(rad(roll));
  V3 a = {v.x, v.y * cp - v.z * sp, v.y * sp + v.z * cp};                   // pitch about x
  V3 b = {a.x * cy + a.z * sy, a.y, -a.x * sy + a.z * cy};                  // yaw about y
  return {b.x * cr - b.y * sr, b.x * sr + b.y * cr, b.z};                   // roll about z
}
static Cam make_cam(const Scene& s, bool trusted = true) {
  Cam c; c.fx = s.fx; c.fy = s.fx; c.cx = 960; c.cy = 540; c.k1 = s.k1; c.focal_source = "intrinsics"; c.intrinsics_trusted = trusted; c.calib_resid_frac = 0.003; c.w = 1920; c.h = 1080; c.mirrored = s.mirrored;
  c.mode_sig = "front|1920x1080|1.0|0"; c.calib_mode_sig = c.mode_sig;
  return c;
}
static std::vector<Frame> render(const Scene& s, Cam* cam_out = nullptr) {
  std::mt19937_64 g(s.seed); std::normal_distribution<double> N(0, 1);
  Cam cam = make_cam(s); if (cam_out) *cam_out = cam;
  std::vector<Frame> out; V3 drift = {0, 0, 0}; double t = 0;
  for (int tr = 0; tr < s.trials; tr++) {
    double far = s.far + (tr == s.trials - 1 ? s.trial_shift : 0);
    for (int i = 0; i < s.frames; i++) {
      if (!s.stat) { drift.x += s.jitter * N(g); drift.y += s.jitter * N(g); drift.z += 2 * s.jitter * N(g); drift.x *= 0.98; drift.y *= 0.98; drift.z *= 0.98; }
      V3 C0 = {drift.x, drift.y, s.De + drift.z};
      auto world = [&](V3 local) { V3 r = rot(local, s.yaw, s.pitch, s.roll); return V3{C0.x + r.x, C0.y + r.y, C0.z + r.z}; };
      auto proj = [&](V3 p, double sig) { double xn = p.x / p.z, yn = p.y / p.z, r2 = xn * xn + yn * yn, f = 1 + s.k1 * r2; double u = 960 + s.fx * xn * f + sig * N(g), v = 540 + s.fx * yn * f + sig * N(g); if (s.mirrored) u = 1920 - u; return P2{u, v}; };
      V3 rcR = world({-far / 2, 0, s.Rrot}), rcL = world({far / 2, 0, s.Rrot});
      auto pupil = [&](V3 rc) { double n = std::sqrt(rc.x * rc.x + rc.y * rc.y + rc.z * rc.z); V3 d = {-rc.x / n, -rc.y / n, -rc.z / n}; return V3{rc.x + s.Rrot * d.x, rc.y + s.Rrot * d.y, rc.z + s.Rrot * d.z}; };   // converged on the lens at the origin
      V3 pR = pupil(rcR), pL = pupil(rcL);
      Frame f; f.t = t; t += 1000.0 / s.fps; f.trial = tr;
      f.eyeR = proj(pR, s.noise); f.eyeL = proj(pL, s.noise);
      if (s.swap) std::swap(f.eyeR, f.eyeL);
      f.irisR_px = s.fx * s.iris_mm / pR.z + 0.3 * N(g); f.irisL_px = s.fx * s.iris_mm / pL.z + 0.3 * N(g);
      f.eyes_ok = s.eyes_ok; f.arc_visible = 0.9; f.light = s.light; f.sharp = s.sharp; f.motion = s.motion; f.screen = s.screen; f.gates = s.gates;
      f.glintR = {0.3 * N(g), 0.3 * N(g)}; f.glintL = {0.3 * N(g), 0.3 * N(g)};
      if (s.nose_shift_mm != 0) { V3 nz = world({s.nose_shift_mm, 0, -5}); P2 np = proj(nz, 0.2); f.nose_x = np.x; f.nose_y = np.y; }
      if (s.card) {
        V3 c4[4] = {{-CARD_W / 2, s.card_y - CARD_H / 2, -s.offset}, {CARD_W / 2, s.card_y - CARD_H / 2, -s.offset}, {CARD_W / 2, s.card_y + CARD_H / 2, -s.offset}, {-CARD_W / 2, s.card_y + CARD_H / 2, -s.offset}};
        P2 pts[4]; for (int k = 0; k < 4; k++) pts[k] = proj(world(c4[k]), s.card_noise);
        std::sort(pts, pts + 4, [](P2 a, P2 b) { return a.y < b.y; });
        P2 top[2] = {pts[0], pts[1]}, bot[2] = {pts[2], pts[3]};
        if (top[0].x > top[1].x) std::swap(top[0], top[1]);
        if (bot[0].x > bot[1].x) std::swap(bot[0], bot[1]);
        f.card[0] = top[0]; f.card[1] = top[1]; f.card[2] = bot[1]; f.card[3] = bot[0]; f.card_ok = true; f.card_conf = 0.9;
      }
      out.push_back(f);
    }
  }
  return out;
}
static Result run(const Scene& s, const Cfg& cfg, const Opts& o = Opts(), bool trusted = true) { Cam c = make_cam(s, trusted); return measure(cfg, c, render(s), o); }

static Json frame_json(const Frame& f) {
  Json a = Json::array();
  for (double v : {f.t, f.eyeR.x, f.eyeR.y, f.eyeL.x, f.eyeL.y, f.irisR_px, f.irisL_px, f.arc_visible, f.card[0].x, f.card[0].y, f.card[1].x, f.card[1].y, f.card[2].x, f.card[2].y, f.card[3].x, f.card[3].y, f.card_conf, f.light, f.sharp, f.motion, f.screen, double(f.trial), f.card_ok ? 1.0 : 0.0, f.glintR.x, f.glintR.y}) a.push(v);
  return a;
}

void pd_tests(Json& golden, int& fails, int& checks) {
  F = &fails; C = &checks;
  Cfg cfg = Cfg::defaults();
  // ---- base case and the sweep: error against distance, yaw, PD, noise, resolution (focal length) ----
  Scene base;
  Result r = run(base, cfg);
  CHECK(r.ok); CHECK(std::fabs(r.far_pd - 62) < 0.8); CHECK(r.unc > 0.5 && r.unc < 3.2); CHECK_EQ(r.text, std::string("Recorded")); CHECK(!r.estimate); CHECK_EQ(r.distance_kind, std::string("Measured"));
  CHECK(r.conv_corr > 1.8 && r.conv_corr < 3.2);                         // convergence is 2 to 3 mm and is reported separately
  CHECK(r.near_pd < r.far_uncorrected);                                  // the measured value at the lens is smaller than the far PD
  CHECK(r.t.total > 0 && std::fabs(r.t.total - r.unc) < 1e-9);
  std::printf("  sweep (error in mm, true far PD minus engine value; '-' means refused):\n");
  double worst = 0, sum = 0; int n = 0, nref = 0;
  for (double De : {320.0, 360.0, 400.0}) for (double yaw : {0.0, 1.5, 2.5}) for (double far : {54.0, 62.0, 70.0}) for (double fx : {1200.0, 1500.0, 1800.0}) {
    Scene s; s.De = De; s.yaw = yaw; s.far = far; s.fx = fx; s.seed = uint64_t(De * 7 + yaw * 13 + far * 3 + fx);
    Result q = run(s, cfg);
    if (!q.ok) { nref++; continue; }
    double e = q.far_pd - far; worst = std::max(worst, std::fabs(e)); sum += std::fabs(e); n++;
    CHECK(std::fabs(e) <= q.unc + 0.4);                                  // the stated uncertainty covers the error (with the model-noise margin)
  }
  std::printf("    %d runs, %d refused, mean |error| %.2f mm, worst %.2f mm\n", n, nref, sum / std::max(1, n), worst);
  CHECK(n >= 60); CHECK(worst < 1.3); CHECK(sum / n < 0.6);
  // pose and focal sweeps printed for the record
  for (double yaw : {0.0, 1.0, 2.0, 2.9}) { Scene s; s.yaw = yaw; Result q = run(s, cfg); std::printf("    yaw %.1f deg: %s error %.2f unc %.2f\n", yaw, q.ok ? "ok" : q.code.c_str(), q.ok ? q.far_pd - 62 : 0.0, q.unc); }
  for (double ps : {0.0, 0.3, 0.6, 1.0}) { Scene s; s.noise = ps; s.card_noise = ps + 0.2; Result q = run(s, cfg); std::printf("    noise %.1f px: %s error %.2f unc %.2f\n", ps, q.ok ? "ok" : q.code.c_str(), q.ok ? q.far_pd - 62 : 0.0, q.unc); }
  // ---- coverage of the stated uncertainty over random people, phones, distances and card positions ----
  { std::mt19937_64 g(2027); std::normal_distribution<double> N(0, 1); std::uniform_real_distribution<double> U(0, 1);
    int ok_n = 0, in = 0, total = 400;
    for (int i = 0; i < total; i++) {
      Scene s; s.far = 54 + 18 * U(g); s.De = 310 + 90 * U(g); s.offset = 10 + 3 * N(g); s.yaw = 2.5 * (2 * U(g) - 1); s.pitch = 2.5 * (2 * U(g) - 1); s.roll = 4 * (2 * U(g) - 1);
      s.iris_mm = 11.7 + 0.5 * N(g); s.Rrot = 13.5 + 1.2 * N(g); s.noise = 0.25 + 0.3 * U(g); s.card_noise = 0.4 + 0.4 * U(g); s.fx = 1300 + 500 * U(g);  s.seed = uint64_t(i + 100);
      s.light = 0.65 + 0.3 * U(g);
      Result q = run(s, cfg);
      if (!q.ok) continue;
      ok_n++; if (std::fabs(q.far_pd - s.far) <= q.unc) in++;
    }
    double cov = double(in) / std::max(1, ok_n);
    std::printf("  coverage: %d of %d scenes measured, stated uncertainty contains the truth in %.1f%%\n", ok_n, total, cov * 100);
    CHECK(ok_n > total * 0.85); CHECK(cov >= 0.95);
  }
  // ---- distortion and untrusted calibration ----
  { Scene s; s.k1 = 0.06; Cam c = make_cam(s); auto fr = render(s); Result known = measure(cfg, c, fr, Opts());
    Cam c0 = c; c0.k1 = 0; c0.intrinsics_trusted = false; Result unknown = measure(cfg, c0, fr, Opts());
    CHECK(known.ok); CHECK(std::fabs(known.far_pd - 62) < 0.9);
    CHECK(unknown.ok || unknown.code == "unc_too_large"); if (unknown.ok) { CHECK(unknown.unc > known.unc); CHECK(std::fabs(unknown.far_pd - 62) <= unknown.unc + 0.3); }
    std::printf("  distortion k1=0.06: modelled error %.2f mm; ignored and untrusted error %.2f mm (unc %.2f)\n", known.far_pd - 62, unknown.ok ? unknown.far_pd - 62 : 0.0, unknown.unc); }
  // ---- a card that is not where it should be: never a confident wrong value ----
  { Scene s; s.card_y = 75; s.offset = 60; Result q = run(s, cfg); CHECK(!q.ok); CHECK(q.code == "distance_unreliable" || q.code == "card_position" || q.code == "too_few_frames"); CHECK(q.far_pd == 0); }
  { Scene s; s.card_y = 75; s.offset = 60; Cam c = make_cam(s); auto fr = render(s); Opts o; Result q = measure(cfg, c, fr, o); CHECK(!q.ok); CHECK(q.text.size() > 0); }
  for (double off : {25.0, 40.0, 60.0}) {     // card well in front of the forehead plane while the engine assumes 10 mm
    Scene s; s.offset = off; Result q = run(s, cfg);
    if (q.ok) { CHECK(q.unc >= 1.5); CHECK(off <= 30); }   /* 15 mm off the assumed plane is a known limit: the iris cross-check cannot see a 4% error, so only the wide interval protects. 40 mm and more is refused. */
    std::printf("  card %.0f mm in front of the eye plane (engine assumes 10): %s", off, q.ok ? "measured" : "refused"); if (q.ok) std::printf(" error %.2f unc %.2f flags=%zu", q.far_pd - 62, q.unc, q.flags.size()); else std::printf(" (%s)", q.code.c_str()); std::printf("\n");
  }
  // ---- estimate mode ----
  { Scene s; Opts o; o.mode = "estimate"; s.card = false; Cam c = make_cam(s); auto fr = render(s); Result e = measure(cfg, c, fr, o); Result cardr = run(base, cfg);
    CHECK(e.ok); CHECK(e.estimate); CHECK_EQ(e.text, std::string("Estimate")); CHECK_EQ(e.scale_source, std::string("iris estimate")); CHECK_EQ(e.distance_kind, std::string("Distance estimate")); CHECK(e.unc > 2.0 * cardr.unc); CHECK(e.sqi <= 0.7);
    CHECK(std::fabs(e.far_pd - 62) <= e.unc);
    Scene big = s; big.iris_mm = 12.4; Cam c2 = make_cam(big); Result e2 = measure(cfg, c2, render(big), o); CHECK(!e2.ok || std::fabs(e2.far_pd - 62) <= e2.unc);   // a 6% larger iris moves the estimate but the interval says so
    std::printf("  estimate mode: unc %.2f mm against %.2f mm with a card\n", e.unc, cardr.unc); }
  // ---- refusals: each one gives no number and a specific fix ----
  auto refused = [&](Scene s, const char* code, Opts o = Opts()) { Result q = run(s, cfg, o); CHECK(!q.ok); CHECK_EQ(q.code, std::string(code)); CHECK(!q.text.empty()); CHECK(q.far_pd == 0); };
  { Scene s; s.card = false; refused(s, "card_missing"); }
  { Scene s; s.eyes_ok = false; refused(s, "too_few_frames"); }
  { Scene s; s.De = 700; refused(s, "distance_out_of_window"); }
  { Scene s; s.De = 250; refused(s, "distance_out_of_window"); }
  { Scene s; s.yaw = 7; refused(s, "pose_too_large"); }
  { Scene s; s.pitch = 6; refused(s, "pose_too_large"); }
  { Scene s; s.motion = 6; refused(s, "spread_too_large"); }
  { Scene s; s.sharp = 0.2; refused(s, "spread_too_large"); }
  { Scene s; s.frames = 12; refused(s, "too_few_frames"); }
  { Scene s; s.fps = 60; s.frames = 60; refused(s, "too_short"); }
  { Scene s; s.far = 85; refused(s, "far_out_of_range"); }
  { Scene s; s.far = 35; refused(s, "far_out_of_range"); }
  { Scene s; s.trial_shift = 1.6; refused(s, "trials_disagree"); }
  { Scene s; s.nose_shift_mm = 5; refused(s, "asymmetry"); }
  { Scene s; s.swap = true; refused(s, "sides_mismatch"); }
  { Scene s; Opts o; o.glasses = true; refused(s, "glasses", o); }
  { Scene s; Opts o; o.age_years = 6; refused(s, "age_gate", o); CHECK_EQ(refusal_text("age_gate"), std::string("PD changes as children grow. Ask an optician.")); }
  { Scene s; s.light = 0.3; s.gates = G_DARK; refused(s, "lighting"); }
  { Cam c = make_cam(base); c.focal_source = "none"; Result q = measure(cfg, c, render(base), Opts()); CHECK(!q.ok); CHECK_EQ(q.code, std::string("no_focal")); }
  { Cam c = make_cam(base); c.mode_sig = "front|1280x720|1.0|0"; Result q = measure(cfg, c, render(base), Opts()); CHECK(!q.ok); CHECK_EQ(q.code, std::string("camera_mode_changed")); }
  { Scene s; s.mirrored = true; Cam c = make_cam(s); Result q = measure(cfg, c, render(s), Opts()); CHECK(q.ok); CHECK(std::fabs(q.far_pd - 62) < 0.9);      // a mirrored image declared as mirrored still measures
    Cam wrong = c; wrong.mirrored = false; Result w = measure(cfg, wrong, render(s), Opts()); CHECK(!w.ok); CHECK_EQ(w.code, std::string("sides_mismatch")); }   // and is refused when the declaration is wrong, never silently swapped
  // ---- lighting gates: each fires, and no number is produced while one is active ----
  for (uint32_t gbit : {uint32_t(G_DARK), uint32_t(G_BRIGHT), uint32_t(G_BACKLIT), uint32_t(G_UNEVEN), uint32_t(G_GLARE), uint32_t(G_TINT)}) {
    Scene s; s.gates = gbit; Result q = run(s, cfg); CHECK(!q.ok); CHECK_EQ(q.code, std::string("lighting")); CHECK(std::string(gate_text(gbit)).size() > 20);
  }
  CHECK_EQ(std::string(gate_text(G_DARK)), std::string("Too dark. Move to a window or turn on a light in front of you."));
  CHECK_EQ(std::string(gate_text(G_GLARE)), std::string("Glare on the eye. Take off glasses or tilt the phone slightly."));
  // ---- spoof checks: refused and never a reading ----
  { Scene s; s.stat = true; s.noise = 0; s.card_noise = 0; refused(s, "spoof_static"); }
  { Scene s; s.screen = 0.9; refused(s, "spoof_screen"); }
  { Scene s; Cam c = make_cam(s); auto fr = render(s); size_t k = 30; for (size_t i = k; i < fr.size(); i++) { Frame keep = fr[i]; fr[i] = fr[i % k]; fr[i].t = keep.t; fr[i].trial = keep.trial; }   // a looped recording
    Result q = measure(cfg, c, fr, Opts()); CHECK(!q.ok); CHECK(q.code == "spoof_loop" || q.code == "trials_disagree" || q.code == "spoof_static"); }
  // ---- repeat consistency ----
  CHECK(repeat_ok(62.0, 63.9, cfg)); CHECK(!repeat_ok(62.0, 64.3, cfg));
  // ---- uncertainty grows with tilt, poor light and a wrong plane offset ----
  { Scene a; Scene b = a; b.yaw = 2.6; b.pitch = 2.6; Result ra = run(a, cfg), rb = run(b, cfg); CHECK(ra.ok && rb.ok); CHECK(rb.unc > ra.unc);
    Scene l = a; l.light = 0.6; Result rl = run(l, cfg); CHECK(rl.ok); CHECK(rl.unc > ra.unc); CHECK(rl.sqi < ra.sqi);
    Cfg wide = cfg; for (auto& i : wide.items) if (i.key == "pd.plane_unc") i.value = 8; Result rw = run(a, wide); CHECK(rw.unc > ra.unc);
    Cfg infl = cfg; for (auto& i : infl.items) { if (i.key == "pd.coverage_inflation") i.value = 3.0; if (i.key == "pd.unc_max") i.value = 10; } Result ri = run(a, infl); CHECK(ri.ok); CHECK(std::fabs(ri.unc - 1.5 * ra.unc) < 1e-6);
    Result ru = run(a, cfg, Opts(), false); CHECK(ru.ok); CHECK(ru.unc > ra.unc); CHECK(std::find(ru.flags.begin(), ru.flags.end(), "low_accuracy_camera") != ru.flags.end()); }
  // ---- determinism ----
  { Result a = run(base, cfg), b = run(base, cfg); CHECK_EQ(result_json(a).dump(), result_json(b).dump()); CHECK_EQ(a.trace_digest, b.trace_digest); CHECK(a.trace_digest.size() == 64);
    Scene o = base; o.seed = 99; CHECK(run(o, cfg).trace_digest != a.trace_digest); }
  // ---- fitted correction: applied only when clinic-approved ----
  { Cfg c1 = cfg; for (auto& i : c1.items) { if (i.key == "pd.fit_a") { i.value = 1.02; i.status = "fitted-by-study"; } if (i.key == "pd.fit_b") { i.value = -0.5; i.status = "fitted-by-study"; } }
    Result a = run(base, c1); CHECK(a.ok); CHECK(!a.fit_applied); CHECK(std::fabs(a.far_pd - a.far_uncorrected) < 1e-9);
    for (auto& i : c1.items) if (i.key == "pd.fit_a" || i.key == "pd.fit_b") i.status = "clinic-approved";
    Result b = run(base, c1); CHECK(b.fit_applied); CHECK(std::fabs(b.far_pd - (1.02 * b.far_uncorrected - 0.5)) < 1e-9); }
  // ---- sealed records ----
  { Cam c = make_cam(base); Result q = run(base, cfg); Bytes key = random_bytes(32), other = random_bytes(32);
    Record rec = build_record(q, c, cfg, "Pixel-test", 1700000000000LL, "high"); std::string sl = seal(rec, key);
    CHECK(seal_ok(rec, sl, key)); CHECK(!seal_ok(rec, sl, other)); CHECK(rec.f.count("source") && rec.f["source"] == "live"); CHECK(rec.f.count("config_version") && rec.f.count("engine") && rec.f.count("trace_digest") && rec.f.count("term_plane") && rec.f.count("fit_status"));
    for (auto& kv : rec.f) { Record t = rec; t.f[kv.first] += "x"; CHECK(!seal_ok(t, sl, key)); }          // editing any single field breaks the seal
    Record demo = rec; demo.f["source"] = "demo"; CHECK(!seal_ok(demo, sl, key));
    Record live = build_record(q, c, cfg, "Pixel-test", 1700000000000LL, "high"); live.f["source"] = "live"; CHECK(seal_ok(live, sl, key));
    Record del = rec; del.f.erase("unc"); CHECK(!seal_ok(del, sl, key));
    Record add = rec; add.f["extra"] = "1"; CHECK(!seal_ok(add, sl, key)); CHECK_EQ(sl.size(), size_t(64)); CHECK_EQ(seal(rec, key), sl); }
  // ---- distance guidance: four states, hysteresis, lock ----
  { Guide g(300, 450); g.update(0, false, 0); CHECK_EQ(std::string(g.text()), std::string("Distance not reliable. Show the card clearly."));
    g.update(100, true, 280); CHECK_EQ(std::string(g.text()), std::string("Too close. Move back about 5 cm.")); g.update(200, true, 480); CHECK_EQ(std::string(g.text()), std::string("Too far. Move closer about 5 cm."));
    g.update(300, true, 445); CHECK(g.state == Guide::Good); CHECK(!g.locked); g.update(1000, true, 446); CHECK(!g.locked); g.update(1900, true, 447); CHECK(g.locked);
    g.update(2000, true, 455); CHECK(g.state == Guide::Good); CHECK(g.locked);                 // 5 mm past the edge: hysteresis keeps Good
    g.update(2100, true, 462); CHECK(g.state == Guide::TooFar); CHECK(!g.locked);              // 12 mm past: leaves, lock lost
    g.update(2200, true, 440); CHECK(g.state == Guide::Good); CHECK(!g.locked);                // back in, needs a new lock
    g.update(3800, true, 441); CHECK(g.locked);
    g.update(3900, true, 380); CHECK(!g.locked);                                               // a 60 mm jump restarts the steady timer
    g.update(4000, false, 380); CHECK(g.state == Guide::NotReliable); CHECK(!g.locked); }
  // ---- calibration: known focal length and radial term recovered, residual honest ----
  { double f = 1500, k1 = 0.05; std::vector<CalSample> s; std::mt19937_64 g(3); std::normal_distribution<double> N(0, 1);
    for (double d : {300.0, 350.0, 400.0, 450.0}) for (double rn : {0.0, 0.15, 0.3}) { double size = f * CARD_W / d * (1 + k1 * rn * rn) * (1 + 0.001 * N(g)); s.push_back({d, size, CARD_W, rn}); }
    CalProfile p = calibrate("Pixel-test", "front|1920x1080|1.0|0", s, 0.02, 20000, 90);
    CHECK(std::fabs(p.f_px - f) / f < 0.01); CHECK(std::fabs(p.k1 - k1) < 0.03); CHECK(p.resid < 0.01); CHECK(!p.low_accuracy);
    CHECK(profile_valid(p, "front|1920x1080|1.0|0", 20050)); CHECK(!profile_valid(p, "front|1920x1080|1.0|0", 20100)); CHECK(!profile_valid(p, "front|1280x720|1.0|0", 20010));
    std::vector<CalSample> noisy; for (double d : {300.0, 350.0, 400.0}) noisy.push_back({d, f * CARD_W / d * (1 + 0.05 * N(g)), CARD_W, 0}); CalProfile pn = calibrate("x", "m", noisy, 0.02, 1, 90); CHECK(pn.low_accuracy);
    CHECK(calibrate("x", "m", {}, 0.02, 1, 90).low_accuracy); }
  // ---- distance sources: card and iris cross-check ----
  { Cam c = make_cam(base); Cfg cf = cfg; double fz = c.fx; std::vector<P2> card = {{500, 300}, {500 + 85.6 * fz / 330, 300}, {500 + 85.6 * fz / 330, 300 + 53.98 * fz / 330}, {500, 300 + 53.98 * fz / 330}};
    Dist d = fuse_distance(cf, c, &card, fz * 11.7 / 340, 190, 0); CHECK(d.ok); CHECK(std::fabs(d.mm - 330) < 2); CHECK(!d.conflict); CHECK(d.measured); CHECK(d.sources.size() == 3);
    Dist d2 = fuse_distance(cf, c, &card, fz * 11.7 / 250, 190, 0); CHECK(d2.conflict); CHECK(d2.sigma > 50);                         // sources disagree: widen, never silently pick
    Dist d3 = fuse_distance(cf, c, nullptr, fz * 11.7 / 340, 190, 0); CHECK(d3.ok); CHECK(!d3.measured); CHECK(d3.sigma > d.sigma);   // iris only is an estimate
    Dist d4 = fuse_distance(cf, c, nullptr, 0, 190, 0); CHECK(!d4.ok); CHECK_EQ(d4.why, std::string("no_distance"));
    Dist d5 = fuse_distance(cf, c, &card, fz * 11.7 / 340, 190, 600); CHECK(d5.conflict);                                            // a focus hint far off is flagged as a cross-check failure
    Cam nf = c; nf.focal_source = "none"; CHECK_EQ(fuse_distance(cf, nf, &card, 30, 190, 0).why, std::string("no_focal")); }
  // ---- fixtures for the Kotlin port ----
  for (auto& sc : std::vector<std::pair<const char*, Scene>>{{"pd_base", base}, {"pd_yaw2_far70", [] { Scene s; s.yaw = 2; s.far = 70; s.De = 330; s.seed = 11; return s; }()}, {"pd_k1_fx1800", [] { Scene s; s.k1 = 0.04; s.fx = 1800; s.De = 400; s.seed = 12; return s; }()}}) {
    Cam c = make_cam(sc.second); auto fr = render(sc.second); Result q = measure(cfg, c, fr, Opts());
    Json j = Json::object(), in = Json::object(); Json frames = Json::array(); for (auto& f : fr) frames.push(frame_json(f));
    in.set("frames", frames); in.set("fx", c.fx); in.set("k1", c.k1); in.set("mode", "card");
    j.set("kind", "pd"); j.set("name", sc.first); j.set("in", in); j.set("out", result_json(q)); golden.push(j);
  }
  { Scene s; s.card = false; Opts o; o.mode = "estimate"; Cam c = make_cam(s); auto fr = render(s); Result q = measure(cfg, c, fr, o);
    Json j = Json::object(), in = Json::object(); Json frames = Json::array(); for (auto& f : fr) frames.push(frame_json(f));
    in.set("frames", frames); in.set("fx", c.fx); in.set("k1", c.k1); in.set("mode", "estimate"); j.set("kind", "pd"); j.set("name", "pd_estimate"); j.set("in", in); j.set("out", result_json(q)); golden.push(j); }
  { Scene s; s.light = 0.3; s.gates = G_BACKLIT; Cam c = make_cam(s); Result q = measure(cfg, c, render(s), Opts()); Json j = Json::object(), in = Json::object(); Json frames = Json::array(); for (auto& f : render(s)) frames.push(frame_json(f));
    in.set("frames", frames); in.set("fx", c.fx); in.set("k1", c.k1); in.set("mode", "card"); in.set("gates", int64_t(G_BACKLIT)); j.set("kind", "pd"); j.set("name", "pd_refused_backlit"); j.set("in", in); j.set("out", result_json(q)); golden.push(j); }
}
