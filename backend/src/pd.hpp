// Pupillary distance engine and the shared distance engine (master prompt 2.8, 2.12, section 4). Pure, deterministic, no I/O.
// Rule that runs through everything: when in doubt, return NO number and a reason. A refusal is a correct outcome.
#pragma once
#include <algorithm>
#include <cmath>
#include <map>
#include <string>
#include <vector>

#include "crypto.hpp"
#include "health.hpp"
#include "json.hpp"

namespace kp::pd {

using health::Cfg;
constexpr double PI = 3.14159265358979323846;
constexpr double CARD_W = 85.60, CARD_H = 53.98;   // ISO/IEC 7810 ID-1
inline double deg(double r) { return r * 180.0 / PI; }
inline double rad(double d) { return d * PI / 180.0; }
inline double clampd(double x, double a, double b) { return std::max(a, std::min(b, x)); }
inline double median_of(std::vector<double> v) { return health::med(std::move(v)); }
inline double mad_sd(const std::vector<double>& v) { if (v.size() < 2) return 0; double m = median_of(v); std::vector<double> d; for (double x : v) d.push_back(std::fabs(x - m)); return 1.4826 * median_of(d); }

struct P2 { double x = 0, y = 0; };

// ---------------- camera ----------------
struct Cam {
  double fx = 0, fy = 0, cx = 0, cy = 0, k1 = 0, k2 = 0;
  std::string focal_source = "none";    // intrinsics | exif | phone_calibration | none
  bool intrinsics_trusted = false;
  double calib_resid_frac = 0.0;        // residual of the phone distance calibration
  bool calib_expired = false;
  std::string camera_id = "front", mode_sig, calib_mode_sig;   // mode_sig: id|resolution|zoom|crop. A change after calibration invalidates distance.
  int w = 0, h = 0;
  bool mirrored = false;                // true when the image delivered to the core is mirrored (front-camera preview)
};

inline P2 undistort(const Cam& c, P2 p) {
  double xd = (p.x - c.cx) / c.fx, yd = (p.y - c.cy) / c.fy, x = xd, y = yd;
  for (int i = 0; i < 12; i++) { double r2 = x * x + y * y, f = 1 + c.k1 * r2 + c.k2 * r2 * r2; x = xd / f; y = yd / f; }
  return {x * c.fx + c.cx, y * c.fy + c.cy};
}
inline P2 distort(const Cam& c, P2 p) {
  double x = (p.x - c.cx) / c.fx, y = (p.y - c.cy) / c.fy, r2 = x * x + y * y, f = 1 + c.k1 * r2 + c.k2 * r2 * r2;
  return {x * f * c.fx + c.cx, y * f * c.fy + c.cy};
}
inline double dist2(P2 a, P2 b) { return std::hypot(a.x - b.x, a.y - b.y); }

// ---------------- distance engine ----------------
struct DistSource { std::string name; double mm = 0, sigma = 0; bool high_trust = false; };
struct Dist {
  bool ok = false; std::string why;
  double mm = 0, sigma = 0;
  bool measured = false;                // true only with a high-trust source under the sigma limit
  bool conflict = false;
  std::vector<DistSource> sources;
};

inline double cal_rel(const Cfg& cfg, const Cam& cam) {
  double base = std::max(cam.calib_resid_frac, cfg.get("pd.calib_resid_frac")) * (cam.intrinsics_trusted ? 1.0 : cfg.get("pd.calib_untrusted_mult"));
  return cam.calib_expired ? std::max(base, 0.02) : base;
}

inline Dist fuse_distance(const Cfg& cfg, const Cam& cam, const std::vector<P2>* card_undist, double iris_px_mean, double pd_px, double focus_hint_mm) {
  Dist d;
  double es = cfg.get("pd.edge_sigma_px");
  if (cam.focal_source == "none" || cam.fx <= 0) { d.why = "no_focal"; return d; }
  if (!cam.mode_sig.empty() && !cam.calib_mode_sig.empty() && cam.mode_sig != cam.calib_mode_sig) { d.why = "camera_mode_changed"; return d; }
  double cal = cal_rel(cfg, cam);
  if (card_undist && card_undist->size() == 4) {
    const auto& c = *card_undist;
    double L = 0.5 * (dist2(c[0], c[1]) + dist2(c[3], c[2]));
    if (L > 4) { double mm = cam.fx * CARD_W / L, rel = std::sqrt(2 * es * es / (L * L) + cal * cal); d.sources.push_back({"card", mm, mm * rel, true}); }
  }
  if (iris_px_mean > 4) {
    double mm = cam.fx * cfg.get("pd.iris_mm") / iris_px_mean;
    double rel = std::sqrt(std::pow(cfg.get("pd.iris_sd_frac"), 2) + std::pow(es / iris_px_mean, 2) + cal * cal);
    d.sources.push_back({"iris", mm, mm * rel, false});
  }
  if (pd_px > 4) { double mm = cam.fx * 62.0 / pd_px; d.sources.push_back({"face", mm, mm * 0.12, false}); }   // sanity check only, never fused
  const DistSource* card = nullptr; const DistSource* iris = nullptr;
  for (auto& s : d.sources) { if (s.name == "card") card = &s; if (s.name == "iris") iris = &s; }
  if (!card && !iris) { d.why = "no_distance"; return d; }
  double sw = 0, sx = 0;
  for (auto& s : d.sources) { if (s.name == "face") continue; double w = 1 / (s.sigma * s.sigma); sw += w; sx += w * s.mm; }
  d.mm = sx / sw; d.sigma = std::sqrt(1 / sw);
  if (card && iris) {
    double rel = std::fabs(card->mm - iris->mm) / card->mm;
    if (rel > std::max(cfg.get("pd.scale_conflict"), 2.0 * iris->sigma / iris->mm)) { d.conflict = true; d.sigma = std::max(d.sigma, std::fabs(card->mm - iris->mm)); }   // widen, never silently pick one
    d.mm = card->mm;                                   // the high-trust source decides the value
    d.sigma = std::max(d.sigma, card->sigma);
  }
  if (focus_hint_mm > 0 && std::fabs(focus_hint_mm - d.mm) / d.mm > 0.25) d.conflict = true;   // cross-check only
  d.measured = card != nullptr;
  if (d.sigma > (d.measured ? 15.0 : 20.0)) { d.why = "distance_unreliable"; return d; }
  d.ok = true;
  return d;
}

// Distance guidance: four states with hysteresis, and a lock that needs the distance inside the window and steady.
struct Guide {
  enum State { TooClose, Good, TooFar, NotReliable } state = NotReliable;
  bool locked = false;
  double lo = 300, hi = 450, hyst = 8, lock_ms = 1500, steady_mm = 10, ref = 0, since = -1;
  Guide() {}
  Guide(double lo_, double hi_) : lo(lo_), hi(hi_) {}
  const char* text() const {
    switch (state) { case TooClose: return "Too close. Move back about 5 cm."; case Good: return "Good distance. Hold still."; case TooFar: return "Too far. Move closer about 5 cm."; default: return "Distance not reliable. Show the card clearly."; }
  }
  void update(double t_ms, bool reliable, double mm) {
    if (!reliable) { state = NotReliable; since = -1; locked = false; return; }
    if (state == Good) { if (mm < lo - hyst) state = TooClose; else if (mm > hi + hyst) state = TooFar; }
    else { if (mm < lo) state = TooClose; else if (mm > hi) state = TooFar; else state = Good; }
    if (state == Good) {
      if (since < 0 || std::fabs(mm - ref) > steady_mm) { since = t_ms; ref = mm; locked = false; }
      if (t_ms - since >= lock_ms) locked = true;
    } else { since = -1; locked = false; }
  }
};

// Per-phone distance calibration: a card at several known tape distances.
struct CalSample { double true_mm, size_px, real_mm, r_norm = 0; };   // r_norm: image radius of the edge centre divided by f (0 on axis)
struct CalProfile { std::string phone, mode_sig; double f_px = 0, k1 = 0, resid = 0; bool low_accuracy = true; int64_t day = 0, expires_days = 90; };
inline CalProfile calibrate(const std::string& phone, const std::string& mode_sig, const std::vector<CalSample>& s, double resid_limit, int64_t day, int64_t expires) {
  CalProfile p; p.phone = phone; p.mode_sig = mode_sig; p.day = day; p.expires_days = expires;
  if (s.size() < 3) return p;
  std::vector<double> fs;
  for (auto& x : s) fs.push_back(x.size_px * x.true_mm / x.real_mm);
  p.f_px = median_of(fs);
  double num = 0, den = 0;
  for (auto& x : s) { double model = p.f_px * x.real_mm / x.true_mm; double rel = x.size_px / model - 1; double r2 = x.r_norm * x.r_norm; num += rel * r2; den += r2 * r2; }
  p.k1 = den > 1e-12 ? num / den : 0;
  double ss = 0;
  for (auto& x : s) { double g = 1 + p.k1 * x.r_norm * x.r_norm; double pred = p.f_px * x.real_mm / (x.size_px / g); double e = (pred - x.true_mm) / x.true_mm; ss += e * e; }
  p.resid = std::sqrt(ss / double(s.size()));
  p.low_accuracy = p.resid > resid_limit;
  return p;
}
inline bool profile_valid(const CalProfile& p, const std::string& mode_sig, int64_t today) { return p.f_px > 0 && p.mode_sig == mode_sig && today - p.day <= p.expires_days; }

// ---------------- frames and records ----------------
enum Gate : uint32_t { G_DARK = 1, G_BRIGHT = 2, G_BACKLIT = 4, G_UNEVEN = 8, G_GLARE = 16, G_TINT = 32 };
inline const char* gate_text(uint32_t g) {
  if (g & G_DARK) return "Too dark. Move to a window or turn on a light in front of you.";
  if (g & G_BRIGHT) return "Too bright. Move out of direct sun.";
  if (g & G_BACKLIT) return "The light is behind you. Turn around so it falls on your face.";
  if (g & G_UNEVEN) return "One side of your face is in shadow. Face the light.";
  if (g & G_GLARE) return "Glare on the eye. Take off glasses or tilt the phone slightly.";
  if (g & G_TINT) return "The light looks tinted or flickering. Use daylight or a steady white lamp.";
  return "";
}

struct Frame {
  double t = 0;
  P2 eyeR, eyeL;                  // patient's right and left eye (limbus centre, preferred)
  P2 pupR, pupL; bool has_pupil = false;
  double sigR = 0.3, sigL = 0.3, sigPup = 0.5;
  bool eyes_ok = true;
  double irisR_px = 0, irisL_px = 0;
  double arc_visible = 1.0;
  bool card_ok = false; P2 card[4]; double card_conf = 0;   // TL, TR, BR, BL
  double nose_x = NAN, nose_y = NAN;
  uint32_t gates = 0; double light = 1, sharp = 1, motion = 0, screen = 0;
  P2 glintR, glintL;
  int trial = 0;
  double focus_hint_mm = 0;
};

inline std::string refusal_text(const std::string& code) {
  static const std::map<std::string, std::string> m = {
      {"no_focal", "Calibrate your phone's distance."}, {"camera_mode_changed", "Camera mode changed. Hold still and try again."},
      {"no_distance", "The distance could not be measured. Show the card clearly."}, {"distance_unreliable", "Distance not reliable. Show the card clearly."},
      {"distance_out_of_window", "The distance left the allowed window. Move to the marked distance."}, {"card_missing", "The card was not recognised. Hold it flat against your forehead with the full long edge visible."},
      {"card_position", "The card must be held flat against the forehead, above the brows."}, {"sides_mismatch", "Left and right look swapped. Check the camera and try again."},
      {"too_few_frames", "Not enough clear frames. Hold still and face the light."}, {"too_short", "The run was too short. Hold still for the full time."}, {"spread_too_large", "The eyes moved too much. Hold still."},
      {"pose_too_large", "Keep the phone level and your face straight."}, {"trials_disagree", "Results vary. Measure again"}, {"far_out_of_range", "The value is outside the possible range. Measure again."},
      {"mono_out_of_range", "One eye reads outside the possible range. Measure again."}, {"asymmetry", "The two sides differ too much. Measure again."},
      {"too_few_pixels", "The face is too small in the picture. Move closer within the marked distance."}, {"quality_low", "Could not measure reliably"}, {"unc_too_large", "Could not measure reliably"},
      {"spoof_static", "This looks like a picture or a screen. Please measure a real face."}, {"spoof_screen", "This looks like a picture or a screen. Please measure a real face."}, {"spoof_loop", "This looks like a picture or a screen. Please measure a real face."},
      {"glasses", "Take off your glasses and try again."}, {"age_gate", "PD changes as children grow. Ask an optician."}, {"lighting", "The light is not good enough. Follow the message on screen."}, {"eye_centre_conflict", "The eyes could not be located reliably. Hold still."}};
  auto it = m.find(code);
  return it == m.end() ? "Could not measure reliably" : it->second;
}

struct Opts { std::string mode = "card"; std::string source = "live"; bool practice = false; double age_years = 30; bool glasses = false; };
struct Terms { double scale = 0, plane = 0, calib = 0, loc = 0, pose = 0, conv = 0, light = 0, trial = 0, conflict = 0, total = 0; };

struct Result {
  bool ok = false; std::string code, text;
  std::vector<std::string> flags;
  double far_pd = 0, far_uncorrected = 0, near_pd = 0, right = 0, left = 0, unc = 0, sqi = 0, light = 0;
  double conv_corr = 0, distance_mm = 0, distance_sigma = 0, plane_offset = 0, scale_corrected = 0, scale_uncorrected = 0;
  double yaw = 0, pitch = 0, roll = 0, card_conf = 0;
  bool estimate = false, distance_measured = false, fit_applied = false, scale_conflict = false;
  std::string scale_source, distance_kind, convergence_model = "rotation-centre-1", distance_sources, trace_digest, source = "live", engine = "kipimo-pd-1.0.0";
  std::vector<double> trial_values;
  Terms t;
  int good_frames = 0;
};

// Convergence model. The eye rotates about a centre R behind the pupil plane; fixating the lens at distance De pulls the pupils inward:
// measured = far - 2 R sin(atan((far/2)/(De + R))). Invert by fixed-point iteration.
inline double fixed_far(double measured, double De, double R) {
  double far = measured;
  for (int i = 0; i < 20; i++) far = measured + 2 * R * std::sin(std::atan((far / 2) / (De + R)));
  return far;
}

struct FrameCalc {
  bool ok = false; std::string why;
  double pd_mm = 0, scale = 0, dist = 0, dsig = 0, yaw = 0, pitch = 0, roll = 0, iris_mean = 0, scale_iris = 0;
  double R = 0, L = 0, card_cx = 0, card_cy = 0, eyeline_y = 0, conf = 0, ex = 0, ey = 0;
  bool conflict = false, measured = false;
  std::string dsrc;
};

inline FrameCalc calc_frame(const Cfg& cfg, const Cam& cam, const Frame& f, const Opts& o) {
  FrameCalc c;
  if (!f.eyes_ok || f.arc_visible < 0.5) { c.why = "too_few_frames"; return c; }
  if (f.gates) { c.why = "lighting"; return c; }
  double dx = f.eyeR.x - f.eyeL.x;                 // the patient's right eye sits on the image left unless the image is mirrored
  if (cam.mirrored ? dx < 0 : dx > 0) { c.why = "sides_mismatch"; return c; }
  P2 r = undistort(cam, f.eyeR), l = undistort(cam, f.eyeL);
  if (f.has_pupil) {                               // limbus preferred, pupil secondary, inverse-variance fusion, large disagreement rejects the frame
    P2 pr = undistort(cam, f.pupR), pl = undistort(cam, f.pupL);
    if (dist2(pr, r) > 2.5 * std::max(1.0, f.sigPup + f.sigR) || dist2(pl, l) > 2.5 * std::max(1.0, f.sigPup + f.sigL)) { c.why = "eye_centre_conflict"; return c; }
    double a = 1 / (f.sigR * f.sigR), b = 1 / (f.sigPup * f.sigPup);
    r = {(a * r.x + b * pr.x) / (a + b), (a * r.y + b * pr.y) / (a + b)};
    a = 1 / (f.sigL * f.sigL);
    l = {(a * l.x + b * pl.x) / (a + b), (a * l.y + b * pl.y) / (a + b)};
  }
  double iris = (f.irisR_px + f.irisL_px) / 2, pd_px_raw = dist2(r, l);
  std::vector<P2> card;
  bool use_card = o.mode == "card";
  if (use_card) { if (!f.card_ok) { c.why = "card_missing"; return c; } for (int i = 0; i < 4; i++) card.push_back(undistort(cam, f.card[i])); }
  Dist d = fuse_distance(cfg, cam, use_card ? &card : nullptr, iris, pd_px_raw, f.focus_hint_mm);
  if (!d.ok) { c.why = d.why; return c; }
  c.dist = d.mm; c.dsig = d.sigma; c.conflict = d.conflict; c.measured = d.measured;
  for (auto& s : d.sources) c.dsrc += s.name + ":" + std::to_string(int(std::lround(s.mm))) + " ";
  c.iris_mean = iris;
  c.scale_iris = iris > 4 ? cfg.get("pd.iris_mm") / iris : 0;
  double scale_eye;
  if (use_card) {
    double Lt = dist2(card[0], card[1]), Lb = dist2(card[3], card[2]), Ll = dist2(card[0], card[3]), Lr = dist2(card[1], card[2]);
    double Lm = 0.5 * (Lt + Lb), Sm = 0.5 * (Ll + Lr);
    if (std::fabs(Lm / Sm - CARD_W / CARD_H) / (CARD_W / CARD_H) > 0.12) { c.why = "card_missing"; return c; }   // not card-shaped: skewed or something else
    double Dc = cam.fx * CARD_W / Lm;
    scale_eye = (CARD_W / Lm) * (1 + cfg.get("pd.plane_offset") / Dc);      // the card is `plane_offset` mm closer to the camera than the eyes
    double rr = Lr / Ll, rb = Lb / Lt;
    c.yaw = deg(std::asin(clampd(Dc * (1 - rr) / ((CARD_W / 2) * (1 + rr)), -1, 1)));
    c.pitch = deg(std::asin(clampd(Dc * (1 - rb) / ((CARD_H / 2) * (1 + rb)), -1, 1)));
    c.roll = deg(std::atan2((card[1].y - card[0].y) + (card[2].y - card[3].y), (card[1].x - card[0].x) + (card[2].x - card[3].x)));
    c.card_cx = (card[0].x + card[1].x + card[2].x + card[3].x) / 4; c.card_cy = (card[0].y + card[1].y + card[2].y + card[3].y) / 4;
    c.conf = f.card_conf;
  } else {
    scale_eye = c.scale_iris;
    c.roll = deg(std::atan2(l.y - r.y, l.x - r.x)); c.conf = 0.5;
  }
  c.scale = scale_eye;
  c.eyeline_y = 0.5 * (r.y + l.y); c.ex = 0.5 * (r.x + l.x); c.ey = c.eyeline_y;
  double cy = std::max(std::cos(rad(c.yaw)), 0.5);
  c.pd_mm = pd_px_raw / cy * scale_eye;
  double ux = l.x - r.x, uy = l.y - r.y, un = std::hypot(ux, uy);
  if (un < 1e-9) { c.why = "too_few_frames"; return c; }
  ux /= un; uy /= un;
  P2 mid = {0.5 * (r.x + l.x), 0.5 * (r.y + l.y)};
  if (std::isfinite(f.nose_x)) mid = undistort(cam, {f.nose_x, std::isfinite(f.nose_y) ? f.nose_y : mid.y});
  c.R = ((mid.x - r.x) * ux + (mid.y - r.y) * uy) / cy * scale_eye;
  c.L = ((l.x - mid.x) * ux + (l.y - mid.y) * uy) / cy * scale_eye;
  c.ok = true;
  return c;
}

// Natural micro-motion, a repeating trace and a screen pattern are refused. Anti-misuse checks for a validation study, not security claims.
inline std::string liveness(const Cfg& cfg, const std::vector<const Frame*>& fr, const std::vector<FrameCalc>& cs) {
  if (fr.size() < 8) return "";
  std::vector<double> ex, ey, scr;
  for (size_t i = 0; i < fr.size(); i++) { ex.push_back(cs[i].ex); ey.push_back(cs[i].ey); scr.push_back(fr[i]->screen); }
  double mot = std::hypot(health::sd_of(ex), health::sd_of(ey));
  if (mot < cfg.get("pd.liveness_min_motion_px")) return "spoof_static";
  if (median_of(scr) > cfg.get("pd.screen_score_max")) return "spoof_screen";
  size_t n = ex.size();
  for (size_t lag = 4; lag + 8 <= n; lag++) {       // a looped recording repeats exactly
    bool same = true;
    for (size_t i = 0; i + lag < n && same; i++) if (std::fabs(ex[i] - ex[i + lag]) > 1e-6 || std::fabs(ey[i] - ey[i + lag]) > 1e-6) same = false;
    if (same) return "spoof_loop";
  }
  return "";
}

inline std::string trace_digest(const std::vector<const Frame*>& fr) {
  Sha256 h; char b[160];
  for (auto* f : fr) { int n = std::snprintf(b, sizeof b, "%.2f,%.2f,%.2f,%.2f,%.2f,%d;", f->t, f->eyeR.x, f->eyeR.y, f->eyeL.x, f->eyeL.y, f->trial); h.update(reinterpret_cast<const uint8_t*>(b), size_t(n)); }
  auto d = h.finish();
  return hex(d.data(), 32);
}

inline Result refuse(Result r, const std::string& code) { r.ok = false; r.code = code; r.text = refusal_text(code); return r; }

inline Result measure(const Cfg& cfg, const Cam& cam, const std::vector<Frame>& frames, const Opts& o) {
  Result R;
  R.source = o.source; R.estimate = o.mode != "card"; R.scale_source = R.estimate ? "iris estimate" : "card";
  R.plane_offset = cfg.get("pd.plane_offset");
  if (o.age_years < cfg.get("pd.min_age_years")) return refuse(R, "age_gate");
  if (o.glasses) return refuse(R, "glasses");
  if (cam.focal_source == "none" || cam.fx <= 0) return refuse(R, "no_focal");
  if (!cam.mode_sig.empty() && !cam.calib_mode_sig.empty() && cam.mode_sig != cam.calib_mode_sig) return refuse(R, "camera_mode_changed");
  if (cam.calib_expired) R.flags.push_back("calibration_expired");

  std::map<int, std::vector<size_t>> by_trial;
  std::vector<FrameCalc> calcs(frames.size());
  std::map<std::string, int> why_count;
  double dmin = cfg.get("pd.dist_min"), dmax = cfg.get("pd.dist_max"), tilt = cfg.get("pd.tilt_max");
  for (size_t i = 0; i < frames.size(); i++) {
    FrameCalc c = calc_frame(cfg, cam, frames[i], o);
    if (c.ok) {
      double De = c.dist + (o.mode == "card" ? cfg.get("pd.plane_offset") : 0);   // eye-plane distance
      if (De < dmin || De > dmax) { c.ok = false; c.why = "distance_out_of_window"; }
      else if (c.scale > cfg.get("pd.px_mm_max")) { c.ok = false; c.why = "too_few_pixels"; }
      else if (o.mode == "card" && (std::fabs(c.yaw) > tilt || std::fabs(c.pitch) > tilt || std::fabs(c.roll) > 3 * tilt)) { c.ok = false; c.why = "pose_too_large"; }
      else if (o.mode == "card" && c.card_cy > c.eyeline_y - 0.3 * (CARD_H / c.scale)) { c.ok = false; c.why = "card_position"; }   // above the brows, never under the chin
      else if (frames[i].sharp < 0.4 || frames[i].motion > 4.0) { c.ok = false; c.why = "spread_too_large"; }
    }
    calcs[i] = c;
    if (c.ok) by_trial[frames[i].trial].push_back(i); else why_count[c.why]++;
  }
  auto top_reason = [&]() { std::string best = "too_few_frames"; int bc = 0; for (auto& kv : why_count) if (kv.second > bc) { bc = kv.second; best = kv.first; } return best; };

  size_t need_frames = size_t(cfg.get("pd.min_frames")), need_trials = size_t(cfg.get("pd.trials"));
  std::vector<double> trial_vals, trial_dists, trial_R, trial_L;
  std::vector<const Frame*> good; std::vector<FrameCalc> good_calc;
  int conflicts = 0, short_trials = 0, wide_trials = 0;
  for (auto& kv : by_trial) {
    auto& idx = kv.second;
    if (idx.size() < need_frames) continue;
    double span = (frames[idx.back()].t - frames[idx.front()].t) / 1000.0;
    if (span < cfg.get("pd.min_trial_s")) { short_trials++; continue; }
    std::vector<double> v, dd, rr, ll;
    for (size_t i : idx) v.push_back(calcs[i].pd_mm);
    if (mad_sd(v) > cfg.get("pd.frame_spread_max")) { wide_trials++; continue; }
    for (size_t i : idx) { dd.push_back(calcs[i].dist); rr.push_back(calcs[i].R); ll.push_back(calcs[i].L); good.push_back(&frames[i]); good_calc.push_back(calcs[i]); if (calcs[i].conflict) conflicts++; }
    trial_vals.push_back(median_of(v)); trial_dists.push_back(median_of(dd)); trial_R.push_back(median_of(rr)); trial_L.push_back(median_of(ll));
  }
  R.good_frames = int(good.size());
  if (trial_vals.size() < need_trials) {
    if (wide_trials) return refuse(R, "spread_too_large");
    if (short_trials) return refuse(R, "too_short");
    return refuse(R, top_reason());
  }
  R.trial_values = trial_vals;
  double tmin = *std::min_element(trial_vals.begin(), trial_vals.end()), tmax = *std::max_element(trial_vals.begin(), trial_vals.end());
  if (tmax - tmin > cfg.get("pd.trial_agree")) return refuse(R, "trials_disagree");
  std::string live = liveness(cfg, good, good_calc);
  if (!live.empty()) return refuse(R, live);

  auto med_of = [&](double FrameCalc::*m) { std::vector<double> s; for (auto& c : good_calc) s.push_back(c.*m); return median_of(s); };
  double measured = median_of(trial_vals), Dc = median_of(trial_dists);
  double De = Dc + (o.mode == "card" ? cfg.get("pd.plane_offset") : 0);
  double far = fixed_far(measured, De, cfg.get("pd.eyeball_r")), corr = far - measured, ratio = far / measured;
  R.near_pd = measured; R.far_uncorrected = far; R.conv_corr = corr; R.distance_mm = De;
  R.distance_sigma = med_of(&FrameCalc::dsig);
  R.distance_measured = o.mode == "card"; R.distance_kind = R.distance_measured ? "Measured" : "Distance estimate";
  R.distance_sources = good_calc[good_calc.size() / 2].dsrc;
  R.right = median_of(trial_R) * ratio; R.left = median_of(trial_L) * ratio;
  R.yaw = med_of(&FrameCalc::yaw); R.pitch = med_of(&FrameCalc::pitch); R.roll = med_of(&FrameCalc::roll);
  R.scale_corrected = med_of(&FrameCalc::scale);
  R.scale_uncorrected = o.mode == "card" ? R.scale_corrected / (1 + cfg.get("pd.plane_offset") / Dc) : R.scale_corrected;
  R.card_conf = med_of(&FrameCalc::conf);
  { std::vector<double> s; for (auto* f : good) s.push_back(f->light); R.light = median_of(s); }
  R.trace_digest = trace_digest(good);

  // plausibility: refuse, never clamp
  if (far < cfg.get("pd.far_min") || far > cfg.get("pd.far_max")) return refuse(R, "far_out_of_range");
  double hmin = cfg.get("pd.far_min") / 2 - 5, hmax = cfg.get("pd.far_max") / 2 + 5;
  if (R.right < hmin || R.right > hmax || R.left < hmin || R.left > hmax) return refuse(R, "mono_out_of_range");
  if (std::fabs(R.right - R.left) > cfg.get("pd.asym_max")) return refuse(R, "asymmetry");

  // two scale sources in the same frames: card against iris
  double s_iris = med_of(&FrameCalc::scale_iris), scale_gap = (o.mode == "card" && s_iris > 0) ? std::fabs(R.scale_corrected - s_iris) / R.scale_corrected : 0;
  double conf_frac = double(conflicts) / double(std::max<size_t>(1, good.size()));
  bool scale_conflict = o.mode == "card" && (scale_gap > std::max(cfg.get("pd.scale_conflict"), 2.0 * cfg.get("pd.iris_sd_frac")) || conf_frac > 0.5);
  R.scale_conflict = scale_conflict;
  if (scale_conflict) R.flags.push_back("scale_conflict");

  // error budget: named terms, root sum of squares
  Terms T;
  double iris_mean = med_of(&FrameCalc::iris_mean);
  double Lpx = o.mode == "card" ? CARD_W / R.scale_uncorrected : 0;
  double rel_scale = o.mode == "card" ? std::sqrt(2.0) * cfg.get("pd.edge_sigma_px") / std::max(Lpx, 1.0)
                                      : std::sqrt(std::pow(cfg.get("pd.iris_sd_frac"), 2) + std::pow(cfg.get("pd.edge_sigma_px") / std::max(iris_mean, 1.0), 2));
  T.scale = far * rel_scale;
  T.plane = o.mode == "card" ? far * (cfg.get("pd.plane_unc") / std::max(Dc, 1.0)) : 0;
  T.calib = far * cal_rel(cfg, cam);
  std::vector<double> pdv; for (auto& c : good_calc) pdv.push_back(c.pd_mm);
  T.loc = mad_sd(pdv) / std::sqrt(std::max(1.0, double(good.size()) / 4.0));
  double yawr = std::fabs(R.yaw), pitr = std::fabs(R.pitch), rolr = std::fabs(R.roll);
  T.pose = far * (1 / std::cos(rad(yawr)) - 1) + 0.05 * (yawr + pitr + rolr);
  T.conv = std::sqrt(std::pow(corr * cfg.get("pd.conv_unc_frac"), 2) + std::pow(corr * (R.distance_sigma / std::max(De, 1.0)), 2));
  T.light = (1 - R.light) * 0.8;
  T.trial = health::sd_of(trial_vals) / std::sqrt(double(trial_vals.size()));
  T.conflict = scale_conflict ? std::max(0.5, far * scale_gap) : 0;
  double ss = 0;
  for (double x : {T.scale, T.plane, T.calib, T.loc, T.pose, T.conv, T.light, T.trial, T.conflict}) ss += x * x;
  T.total = std::sqrt(ss) * cfg.get("pd.coverage_inflation");
  R.t = T; R.unc = T.total;

  double sharp = 0, mot = 0;
  for (auto* f : good) { sharp += f->sharp; mot += f->motion; }
  sharp /= double(good.size()); mot /= double(good.size());
  double pose_ok = 1 - clampd((yawr + pitr + rolr / 3) / (3 * tilt), 0, 1);
  double framesq = clampd(double(good.size()) / double(need_frames * need_trials * 2), 0, 1);
  R.sqi = 0.25 * R.light + 0.15 * sharp + 0.15 * (1 - clampd(mot / 4.0, 0, 1)) + 0.15 * pose_ok + 0.15 * R.card_conf + 0.15 * framesq;
  if (R.estimate) R.sqi = std::min(R.sqi, 0.7);
  if (scale_conflict) R.sqi = std::max(0.0, R.sqi - 0.25);
  if (R.light < cfg.get("pd.light_min")) R.flags.push_back("low_light");
  if (!cam.intrinsics_trusted) R.flags.push_back("low_accuracy_camera");
  if (R.sqi < cfg.get("pd.sqi_floor")) return refuse(R, "quality_low");
  if (R.unc > (R.estimate ? cfg.get("pd.unc_max_estimate") : cfg.get("pd.unc_max"))) return refuse(R, "unc_too_large");

  R.far_pd = far;     // a study-fitted correction is applied only when both coefficients are clinic-approved (the bundle layer guarantees signature and version)
  if (cfg.status("pd.fit_a") == "clinic-approved" && cfg.status("pd.fit_b") == "clinic-approved") { R.far_pd = cfg.get("pd.fit_a") * far + cfg.get("pd.fit_b"); R.fit_applied = true; }
  R.ok = true; R.code = "ok"; R.text = R.estimate ? "Estimate" : "Recorded";
  return R;
}

// The same person measured again in the same session must agree (default 2 mm). Both readings are flagged when they do not.
inline bool repeat_ok(double a, double b, const Cfg& cfg) { return std::fabs(a - b) <= cfg.get("pd.repeat_diff"); }

// ---------------- sealed records ----------------
struct Record {
  std::map<std::string, std::string> f;
  std::string canonical() const { std::string s; for (auto& kv : f) s += kv.first + "=" + kv.second + "\n"; return s; }
};
inline std::string fmt(double v, int d = 3) { char b[48]; std::snprintf(b, sizeof b, "%.*f", d, v); return b; }
inline Record build_record(const Result& r, const Cam& cam, const Cfg& cfg, const std::string& device, int64_t ts_ms, const std::string& tier) {
  Record rec; auto& f = rec.f;
  f["tool"] = "pd"; f["far_pd"] = fmt(r.far_pd); f["far_pd_uncorrected"] = fmt(r.far_uncorrected); f["near_pd"] = fmt(r.near_pd); f["right"] = fmt(r.right); f["left"] = fmt(r.left);
  f["unc"] = fmt(r.unc); f["sqi"] = fmt(r.sqi); f["lighting"] = fmt(r.light); f["scale_source"] = r.scale_source; f["card_conf"] = fmt(r.card_conf);
  f["distance_mm"] = fmt(r.distance_mm, 1); f["distance_sigma_mm"] = fmt(r.distance_sigma, 2); f["distance_kind"] = r.distance_kind; f["distance_sources"] = r.distance_sources;
  f["camera"] = device; f["focal_source"] = cam.focal_source; f["calib_resid"] = fmt(cam.calib_resid_frac, 4); f["camera_mode"] = cam.mode_sig;
  f["convergence_model"] = r.convergence_model; f["convergence_corr"] = fmt(r.conv_corr); f["plane_offset"] = fmt(r.plane_offset, 1);
  f["roll"] = fmt(r.roll, 2); f["yaw"] = fmt(r.yaw, 2); f["pitch"] = fmt(r.pitch, 2);
  f["term_scale"] = fmt(r.t.scale); f["term_plane"] = fmt(r.t.plane); f["term_calib"] = fmt(r.t.calib); f["term_loc"] = fmt(r.t.loc); f["term_pose"] = fmt(r.t.pose);
  f["term_conv"] = fmt(r.t.conv); f["term_light"] = fmt(r.t.light); f["term_trial"] = fmt(r.t.trial); f["term_conflict"] = fmt(r.t.conflict);
  std::string tv; for (double x : r.trial_values) tv += fmt(x) + ";"; f["trials"] = tv;
  std::string fl; for (auto& x : r.flags) fl += x + ";"; f["flags"] = fl;
  f["source"] = r.source; f["engine"] = r.engine; f["config_version"] = cfg.version; f["fit_applied"] = r.fit_applied ? "1" : "0"; f["tier"] = tier;
  f["fit_a"] = fmt(cfg.get("pd.fit_a"), 5); f["fit_b"] = fmt(cfg.get("pd.fit_b"), 5); f["fit_status"] = cfg.status("pd.fit_a"); f["trace_digest"] = r.trace_digest; f["ts"] = std::to_string(ts_ms);
  return rec;
}
inline std::string seal(const Record& r, const Bytes& key) { auto h = hmac_sha256(key, r.canonical()); return hex(h.data(), 32); }
inline bool seal_ok(const Record& r, const std::string& s, const Bytes& key) { return ct_equal(seal(r, key), s); }

inline Json result_json(const Result& r) {
  Json o = Json::object();
  o.set("ok", r.ok); o.set("code", r.code); o.set("text", r.text);
  if (r.ok) {
    auto r1 = [](double v) { return health::round_to(v, 10.0); };
    o.set("far_pd", r1(r.far_pd)); o.set("near_pd", r1(r.near_pd)); o.set("right", r1(r.right)); o.set("left", r1(r.left));
    o.set("uncertainty", health::round_to(r.unc, 100.0)); o.set("sqi", health::round_to(r.sqi, 1000.0)); o.set("lighting", health::round_to(r.light, 1000.0));
    o.set("estimate", r.estimate); o.set("scale_source", r.scale_source); o.set("distance_mm", r1(r.distance_mm)); o.set("distance_kind", r.distance_kind);
    o.set("convergence_correction", health::round_to(r.conv_corr, 100.0)); o.set("convergence_label", "model-derived"); o.set("fit_applied", r.fit_applied);
    Json t = Json::object();
    t.set("scale", r.t.scale); t.set("plane", r.t.plane); t.set("calibration", r.t.calib); t.set("localisation", r.t.loc); t.set("pose", r.t.pose); t.set("convergence", r.t.conv); t.set("lighting", r.t.light); t.set("trial", r.t.trial); t.set("scale_conflict", r.t.conflict);
    o.set("terms", t);
  }
  Json f = Json::array(); for (auto& x : r.flags) f.push(x); o.set("flags", f);
  return o;
}

}  // namespace kp::pd
