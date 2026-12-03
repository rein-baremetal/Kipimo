// Frame fitting from a photo: measurement maths, scale, plane correction, uncertainty, plausibility (master prompt section 5).
// Pure and deterministic. A fitting aid only: never a prescription tool, never a diagnosis.
#pragma once
#include <algorithm>
#include <cctype>
#include <cmath>
#include <map>
#include <string>
#include <vector>

#include "pd.hpp"

namespace kp::fit {

using pd::P2; using pd::Cam; using health::Cfg;

// ---------------- temple code "54-18-140" ----------------
struct Code { bool ok = false; int a = 0, dbl = 0, temple = 0; std::string why; };
inline Code parse_temple_code(const std::string& s) {
  Code c;
  std::vector<int> nums; std::string cur;
  auto flush = [&] { if (!cur.empty()) { nums.push_back(std::atoi(cur.c_str())); cur.clear(); } };
  for (unsigned char ch : s) { if (std::isdigit(ch)) cur.push_back(char(ch)); else flush(); }
  flush();
  if (nums.size() == 1 && s.size() >= 6) {           // "5418140" written without separators
    std::string d; for (char ch : s) if (std::isdigit((unsigned char)ch)) d.push_back(ch);
    if (d.size() == 7) nums = {std::atoi(d.substr(0, 2).c_str()), std::atoi(d.substr(2, 2).c_str()), std::atoi(d.substr(4, 3).c_str())};
  }
  if (nums.size() < 2 || nums.size() > 3) { c.why = "format"; return c; }
  c.a = nums[0]; c.dbl = nums[1]; c.temple = nums.size() == 3 ? nums[2] : 0;
  if (c.a < 40 || c.a > 62) { c.why = "lens width out of range"; return c; }
  if (c.dbl < 8 || c.dbl > 30) { c.why = "bridge out of range"; return c; }
  if (c.temple && (c.temple < 100 || c.temple > 160)) { c.why = "temple out of range"; return c; }
  c.ok = true; return c;
}

// ---------------- input ----------------
struct Pins {
  P2 pupR, pupL;                       // pupil (iris centre) of the PATIENT's right and left eye
  P2 lensR_out, lensR_in, lensR_top, lensR_bot;   // right lens: outer edge, inner (bridge side) edge, top, bottom
  P2 lensL_in, lensL_out, lensL_top, lensL_bot;
  P2 bridge;                           // centre of the bridge (nose bridge centre)
  std::vector<P2> outlineR, outlineL;  // optional traced lens outline (polygon); empty = use the four extreme points
  std::string origin = "manual"; double moved_px = 0;
};
struct Calib { std::string source = "temple-code"; double real_mm = 0; P2 a, b; bool has_card = false; double card_px = 0; double profile_scale = 0; };
struct Shot {
  Pins pins; Calib cal; Cam cam; double d_mm = 0;      // d: camera to lens plane when known (0 = unknown)
  double level_deg = NAN, sharp = 1, light = 1, width_px = 0; bool mirrored_confirmed = true, imported = false, intrinsics_known = true;
  double frame_roll_deg = 0;
};

struct Meas { double v = 0, u = 0; };
struct FitResult {
  bool ok = false; std::string code, text;
  std::vector<std::string> flags;
  Meas pd, pd_photo, near_pd, pdR, pdL, A, DBL, B, hR, hL, bR, bL, ED_R, ED_L, MBS_R, MBS_L, decR, decL;
  double scale_lens = 0, scale_pupil = 0, scale_pupil_uncorrected = 0, d_used = 0, vertex = 0, conv_corr = 0, quality = 0, q_photo = 0, q_cal = 0, q_pose = 0;
  std::string method = "photo-frame", cal_source, tip;
  bool scale_conflict = false, single = false;
};

inline double dist(P2 a, P2 b) { return pd::dist2(a, b); }
inline std::string refusal(const std::string& code) {
  static const std::map<std::string, std::string> m = {
      {"sides_mirrored", "Right and left look swapped. Confirm which side is the patient's right."}, {"pose", "Retake the photo, keep the phone level and the face straight."},
      {"lens_small", "The lens is too small in the photo. Move closer within the marked distance."}, {"implausible", "A measurement is outside the possible range. Check the pins."},
      {"no_scale", "Add a calibration: a temple code or a card in the lens plane."}, {"vary", "Results vary. Retake."}, {"quality_low", "Could not measure reliably"},
      {"pupil_outside", "A pupil pin is outside its lens. Check the pins."}};
  auto it = m.find(code); return it == m.end() ? "Could not measure reliably" : it->second;
}
inline FitResult refuse(FitResult r, const std::string& code) { r.ok = false; r.code = code; r.text = refusal(code); return r; }

// Plane correction: pupil-plane size = lens-plane size * (d + v) / d.
inline double plane_scale(double lens_scale, double d, double v) { return lens_scale * (d + v) / d; }

// ED = twice the largest distance from the pupil to the lens edge. MBS = ED + 2 x |decentration| + margin.
inline double ed_of(P2 pupil, const std::vector<P2>& edge, double scale) { double m = 0; for (auto& p : edge) m = std::max(m, dist(pupil, p) * scale); return 2 * m; }
inline double decentration(double A, double DBL, double mono_pd) { return (A + DBL) / 2 - mono_pd; }
inline double mbs(double ED, double dec, double margin) { return ED + 2 * std::fabs(dec) + margin; }

// Optional lens thickness estimate. Every constant is a placeholder. Sag s = P r^2 / (2000 (n - 1)), r in mm, P in dioptres.
struct Thick { double centre = 0, edge = 0; };
inline Thick thickness(double sphere, double ED, double index, double min_edge, double min_centre) {
  double r = ED / 2, sag = std::fabs(sphere) * r * r / (2000.0 * (index - 1.0));
  Thick t;
  if (sphere < 0) { t.centre = min_centre; t.edge = min_centre + sag; } else { t.edge = min_edge; t.centre = min_edge + sag; }
  return t;
}

inline std::vector<P2> outline_of(const std::vector<P2>& traced, P2 out, P2 in, P2 top, P2 bot) {
  if (traced.size() >= 6) return traced;
  return {out, in, top, bot, {out.x, top.y}, {in.x, top.y}, {out.x, bot.y}, {in.x, bot.y}};   // the four extreme points and the corners of their box
}

struct One {
  bool ok = false; std::string code;
  Meas pd, pdR, pdL, A, DBL, B, hR, hL, bR, bL, EDR, EDL, MBSR, MBSL, decR, decL, pdphoto, nearpd;
  double scale_lens = 0, scale_pupil = 0, scale_unc = 0, d = 0, conv = 0, conflict = 0, q_photo = 0, q_cal = 0, q_pose = 0, roll = 0;
  bool scale_conflict = false; std::string tip;
};

inline One measure_one(const Cfg& cfg, const Shot& s) {
  One o;
  if (!s.mirrored_confirmed) { o.code = "sides_mirrored"; return o; }
  const Cam& cam = s.cam;
  auto U = [&](P2 p) { return cam.fx > 0 ? pd::undistort(cam, p) : p; };
  const Pins& p = s.pins;
  P2 pupR = U(p.pupR), pupL = U(p.pupL);
  // the patient's right must sit on the image left unless the image is declared mirrored: a wrong side is a refusal, never a swap
  if (cam.mirrored ? pupR.x < pupL.x : pupR.x > pupL.x) { o.code = "sides_mirrored"; return o; }
  P2 lRo = U(p.lensR_out), lRi = U(p.lensR_in), lRt = U(p.lensR_top), lRb = U(p.lensR_bot), lLi = U(p.lensL_in), lLo = U(p.lensL_out), lLt = U(p.lensL_top), lLb = U(p.lensL_bot), br = U(p.bridge);
  // scale from the calibration: real width over pixel width
  double px_cal = dist(U(s.cal.a), U(s.cal.b));
  double real = s.cal.real_mm;
  if (s.cal.source == "profile") { o.scale_lens = s.cal.profile_scale; }
  else { if (px_cal < 1 || real <= 0) { o.code = "no_scale"; return o; } o.scale_lens = real / px_cal; }
  double lens_px = std::min(dist(lRo, lRi), dist(lLo, lLi));
  if (lens_px < cfg.get("fit.min_lens_px")) { o.code = "lens_small"; return o; }
  // distance and vertex plane correction
  o.d = s.d_mm > 0 ? s.d_mm : cfg.get("fit.default_d");
  double v = cfg.get("fit.vertex");
  o.scale_pupil = plane_scale(o.scale_lens, o.d, v);
  // pose: level sensor and frame roll
  double roll = s.frame_roll_deg; o.roll = roll;
  double tilt = std::max(std::fabs(std::isfinite(s.level_deg) ? s.level_deg : 0), std::fabs(roll));
  if (tilt > cfg.get("fit.tilt_max")) { o.code = "pose"; char b[80]; std::snprintf(b, sizeof b, "Tilted %.0f degrees. Retake level.", tilt); o.tip = b; return o; }
  // pupil inside its lens (bounding box of the lens)
  auto inside = [&](P2 pu, P2 a, P2 b, P2 t, P2 bo) { double xl = std::min(a.x, b.x), xr = std::max(a.x, b.x), yt = std::min(t.y, bo.y), yb = std::max(t.y, bo.y); return pu.x >= xl && pu.x <= xr && pu.y >= yt && pu.y <= yb; };
  if (!inside(pupR, lRo, lRi, lRt, lRb) || !inside(pupL, lLi, lLo, lLt, lLb)) { o.code = "pupil_outside"; return o; }
  // lens-plane dimensions use the lens scale; pupil-plane dimensions use the corrected scale
  double sl = o.scale_lens, sp = o.scale_pupil;
  double u_pin = cfg.get("fit.pin_sigma_px");
  o.A = {0.5 * (dist(lRo, lRi) + dist(lLo, lLi)) * sl, std::sqrt(2.0) * u_pin * sl};
  o.DBL = {dist(lRi, lLi) * sl, std::sqrt(2.0) * u_pin * sl};
  o.B = {0.5 * (dist(lRt, lRb) + dist(lLt, lLb)) * sl, std::sqrt(2.0) * u_pin * sl};
  o.pd = {dist(pupR, pupL) * sp, std::sqrt(2.0) * u_pin * sp};
  // convergence: the pupils were measured at the photo distance (d + v). Far PD and the monocular halves come from the same model as the pd tool.
  double De = o.d + v, Rrot = cfg.get("pd.eyeball_r");
  double far = pd::fixed_far(o.pd.v, De, Rrot), ratio = far / o.pd.v;
  double ux = pupL.x - pupR.x, uy = pupL.y - pupR.y, un = std::hypot(ux, uy); ux /= un; uy /= un;
  o.pdR = {((br.x - pupR.x) * ux + (br.y - pupR.y) * uy) * sp * ratio, u_pin * sp * ratio};
  o.pdL = {((pupL.x - br.x) * ux + (pupL.y - br.y) * uy) * sp * ratio, u_pin * sp * ratio};
  o.hR = {(std::max(lRb.y, lRt.y) - pupR.y) * sp, u_pin * sp}; o.hL = {(std::max(lLb.y, lLt.y) - pupL.y) * sp, u_pin * sp};      // pupil to bottom of lens
  o.bR = {dist(pupR, br) * sp, u_pin * sp}; o.bL = {dist(pupL, br) * sp, u_pin * sp};                                             // pupil to centre of bridge
  o.decR = {decentration(o.A.v, o.DBL.v, o.pdR.v), 0}; o.decL = {decentration(o.A.v, o.DBL.v, o.pdL.v), 0};
  o.EDR = {ed_of(pupR, outline_of(p.outlineR, lRo, lRi, lRt, lRb), sl), 2 * u_pin * sl}; o.EDL = {ed_of(pupL, outline_of(p.outlineL, lLo, lLi, lLt, lLb), sl), 2 * u_pin * sl};
  o.MBSR = {mbs(o.EDR.v, o.decR.v, cfg.get("fit.mbs_margin")), o.EDR.u + 2 * o.pdR.u}; o.MBSL = {mbs(o.EDL.v, o.decL.v, cfg.get("fit.mbs_margin")), o.EDL.u + 2 * o.pdL.u};
  // plausibility
  if (o.A.v < cfg.get("fit.a_min") || o.A.v > cfg.get("fit.a_max") || o.DBL.v < cfg.get("fit.dbl_min") || o.DBL.v > cfg.get("fit.dbl_max") || o.B.v < cfg.get("fit.b_min") || o.B.v > cfg.get("fit.b_max") ||
      o.pd.v < cfg.get("pd.far_min") - 8 || o.pd.v > cfg.get("pd.far_max") || o.pdR.v < 20 || o.pdL.v < 20 || o.pdR.v > 45 || o.pdL.v > 45) { o.code = "implausible"; return o; }
  // scale cross-check: the temple code against a card in the lens plane or the phone profile (never silently pick one)
  if (s.cal.has_card && s.cal.card_px > 1) {
    double s2 = pd::CARD_W / s.cal.card_px;
    if (std::fabs(s2 - o.scale_lens) / o.scale_lens > cfg.get("fit.scale_conflict")) { o.scale_conflict = true; o.conflict = std::fabs(s2 - o.scale_lens) / o.scale_lens; }
  }
  double R = Rrot;
  o.pdphoto = {o.pd.v, o.pd.u}; o.conv = far - o.pd.v; o.pd = {far, o.pd.u};
  double dn = cfg.get("fit.near_dist");
  o.nearpd = {far - 2 * R * std::sin(std::atan((far / 2) / (dn + R))), o.pd.u};
  // scale uncertainty: calibration edge, vertex distance, distance, camera intrinsics
  double rel_cal = std::sqrt(2.0) * u_pin / std::max(px_cal, 1.0);
  double rel_vertex = cfg.get("fit.vertex_unc") / std::max(o.d, 1.0);
  o.scale_unc = std::sqrt(rel_cal * rel_cal + rel_vertex * rel_vertex + (s.d_mm > 0 ? 0.0 : std::pow(0.08, 2)));
  // quality scores
  double res = pd::clampd((s.width_px - 1200.0) / 1800.0 + 0.4, 0, 1);
  o.q_photo = pd::clampd(0.4 * s.sharp + 0.4 * s.light + 0.2 * res, 0, 1);
  o.q_cal = s.cal.source == "card-lens" ? 0.95 : s.cal.source == "profile" ? 0.85 : 0.7; if (o.scale_conflict) o.q_cal -= 0.3;
  o.q_pose = 1 - pd::clampd(tilt / (2 * cfg.get("fit.tilt_max")), 0, 1);
  o.ok = true;
  return o;
}

inline Meas combine(std::vector<Meas> v) { std::vector<double> x; double u = 0; for (auto& m : v) { x.push_back(m.v); u = std::max(u, m.u); } return {pd::median_of(x), u}; }
inline double spread_of(const std::vector<Meas>& v) { double lo = 1e9, hi = -1e9; for (auto& m : v) { lo = std::min(lo, m.v); hi = std::max(hi, m.v); } return hi - lo; }

inline FitResult measure(const Cfg& cfg, const std::vector<Shot>& shots, const std::string& method, bool daily_check_ok) {
  FitResult R; R.method = method;
  std::vector<One> ones;
  for (auto& s : shots) { One o = measure_one(cfg, s); if (!o.ok) { R.tip = o.tip; return refuse(R, o.code); } ones.push_back(o); }
  if (ones.empty()) return refuse(R, "no_scale");
  R.single = ones.size() == 1;
  auto col = [&](Meas One::*m) { std::vector<Meas> v; for (auto& o : ones) v.push_back(o.*m); return v; };
  if (!R.single) {                           // multi-shot agreement: PD within fit.agree_pd, others within fit.agree_other
    if (spread_of(col(&One::pd)) > cfg.get("fit.agree_pd")) return refuse(R, "vary");
    for (auto m : {&One::A, &One::DBL, &One::B, &One::pdR, &One::pdL}) if (spread_of(col(m)) > cfg.get("fit.agree_other")) return refuse(R, "vary");
  }
  R.pd = combine(col(&One::pd)); R.pd_photo = combine(col(&One::pdphoto)); R.near_pd = combine(col(&One::nearpd)); R.pdR = combine(col(&One::pdR)); R.pdL = combine(col(&One::pdL));
  R.A = combine(col(&One::A)); R.DBL = combine(col(&One::DBL)); R.B = combine(col(&One::B)); R.hR = combine(col(&One::hR)); R.hL = combine(col(&One::hL)); R.bR = combine(col(&One::bR)); R.bL = combine(col(&One::bL));
  R.ED_R = combine(col(&One::EDR)); R.ED_L = combine(col(&One::EDL)); R.MBS_R = combine(col(&One::MBSR)); R.MBS_L = combine(col(&One::MBSL)); R.decR = combine(col(&One::decR)); R.decL = combine(col(&One::decL));
  double conf = 0; for (auto& o : ones) { R.scale_conflict = R.scale_conflict || o.scale_conflict; conf = std::max(conf, o.conflict); }
  R.scale_lens = ones[0].scale_lens; R.scale_pupil = ones[0].scale_pupil; R.d_used = ones[0].d; R.vertex = cfg.get("fit.vertex"); R.conv_corr = ones[0].conv; R.cal_source = shots[0].cal.source;
  R.scale_pupil_uncorrected = R.scale_lens;
  // full uncertainty: scale terms scale the value, then the convergence model, spread across shots, widening factors, expansion factor
  double rel = ones[0].scale_unc; double spread_pd = ones.size() > 1 ? health::sd_of([&] { std::vector<double> x; for (auto& o : ones) x.push_back(o.pd.v); return x; }()) / std::sqrt(double(ones.size())) : 0;
  double conv_u = std::sqrt(std::pow(R.conv_corr * cfg.get("pd.conv_unc_frac"), 2) + std::pow(R.conv_corr * (cfg.get("fit.vertex_unc") / (R.d_used + R.vertex)), 2));
  double widen = (R.single ? cfg.get("fit.single_widen") : 1.0) * (shots[0].intrinsics_known ? 1.0 : cfg.get("fit.unknown_intrinsics_widen")) * (daily_check_ok ? 1.0 : cfg.get("fit.overdue_widen"));
  if (R.single) R.flags.push_back("single_photo");
  if (!shots[0].intrinsics_known) R.flags.push_back("intrinsics_unknown");
  if (!daily_check_ok) R.flags.push_back("daily_check_overdue");
  if (shots[0].imported) R.flags.push_back("imported_photo");
  if (R.scale_conflict) R.flags.push_back("scale_conflict");
  auto widen_all = [&](Meas& m, bool scaled) { double base = scaled ? m.v * rel : 0; double u = std::sqrt(m.u * m.u + base * base + (m.v == R.pd.v ? conv_u * conv_u + spread_pd * spread_pd : 0.0) + std::pow(R.scale_conflict ? m.v * conf : 0.0, 2)); m.u = u * widen * cfg.get("pd.coverage_inflation"); };
  for (Meas* m : {&R.pd, &R.pd_photo, &R.near_pd, &R.pdR, &R.pdL, &R.A, &R.DBL, &R.B, &R.hR, &R.hL, &R.bR, &R.bL, &R.ED_R, &R.ED_L, &R.MBS_R, &R.MBS_L}) widen_all(*m, true);
  R.q_photo = pd::median_of(std::vector<double>{ones[0].q_photo}); R.q_cal = ones[0].q_cal; R.q_pose = ones[0].q_pose;
  for (auto& o : ones) { R.q_photo = std::min(R.q_photo, o.q_photo); R.q_cal = std::min(R.q_cal, o.q_cal); R.q_pose = std::min(R.q_pose, o.q_pose); }
  R.quality = 0.4 * R.q_photo + 0.35 * R.q_cal + 0.25 * R.q_pose;
  if (!daily_check_ok) R.quality *= 0.9;
  if (R.quality < cfg.get("pd.sqi_floor")) return refuse(R, "quality_low");
  R.ok = true; R.code = "ok"; R.text = "Recorded";
  return R;
}

}  // namespace kp::fit
