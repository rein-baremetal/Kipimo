// Kipimo health core: civil dates, clinic configuration, cycle engine, pregnancy engine. Pure, deterministic, no I/O.
// Cycle and pregnancy data never reach the server: this core exists so the logic is testable here and ports 1:1 to the phone.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "json.hpp"

namespace kp::health {

// ---------------- civil dates as integer epoch days (1970-01-01 = 0) ----------------
inline int64_t civil_to_days(int y, int m, int d) {
  y -= m <= 2;
  int64_t era = (y >= 0 ? y : y - 399) / 400;
  unsigned yoe = unsigned(y - era * 400);
  unsigned doy = unsigned((153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1);
  unsigned doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
  return era * 146097 + int64_t(doe) - 719468;
}
inline void days_to_civil(int64_t z, int& y, int& m, int& d) {
  z += 719468;
  int64_t era = (z >= 0 ? z : z - 146096) / 146097;
  unsigned doe = unsigned(z - era * 146097);
  unsigned yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
  int64_t yy = int64_t(yoe) + era * 400;
  unsigned doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
  unsigned mp = (5 * doy + 2) / 153;
  d = int(doy - (153 * mp + 2) / 5 + 1);
  m = int(mp < 10 ? mp + 3 : mp - 9);
  y = int(yy + (m <= 2));
}
inline bool leap(int y) { return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0; }
inline int weekday(int64_t days) { return int(((days % 7) + 11) % 7); }  // 0 = Sunday (1970-01-01 was a Thursday)

// ---------------- clinic configuration: every clinical number carries a status and a source ----------------
struct Item { std::string key, status, source, text; double value = 0, lo = 0, hi = 0; bool is_text = false; };

class Cfg {
 public:
  std::string version = "1.0.0";
  std::vector<Item> items;
  std::string notice;  // set when an invalid file was rejected and defaults were used

  static const std::vector<std::string>& statuses() { static const std::vector<std::string> s = {"placeholder", "published", "fitted-by-study", "clinic-approved"}; return s; }
  static bool valid_status(const std::string& s) { for (auto& x : statuses()) if (x == s) return true; return false; }

  double get(const std::string& k) const { for (auto& i : items) if (i.key == k) return i.value; return 0; }
  const Item* find(const std::string& k) const { for (auto& i : items) if (i.key == k) return &i; return nullptr; }
  std::string status(const std::string& k) const { auto* i = find(k); return i ? i->status : ""; }

  static Cfg defaults() {
    Cfg c;
    auto n = [&](const char* k, double v, double lo, double hi, const char* st, const char* src) { c.items.push_back({k, st, src, "", v, lo, hi, false}); };
    auto t = [&](const char* k, const char* v, const char* st, const char* src) { c.items.push_back({k, st, src, v, 0, 0, 0, true}); };
    const char* P = "placeholder"; const char* PUB = "published";
    n("cycle.history_n", 6, 3, 12, P, "Number of recent cycles used. Clinic to confirm");
    n("cycle.min_cycles_predict", 2, 2, 6, P, "Completed cycles needed for any prediction");
    n("cycle.min_cycles_fertile", 3, 3, 12, P, "Completed cycles needed before a fertile window is shown");
    n("cycle.z", 1.96, 1, 3, P, "Width of the next-period range in standard deviations");
    n("cycle.range_min_half", 1, 0, 5, P, "Minimum days each side of the next-period estimate");
    n("cycle.luteal", 14, 10, 18, PUB, "Typical luteal phase, plausible 12 to 16 days. To be confirmed by the clinic");
    n("cycle.luteal_half", 2, 0, 4, PUB, "Plausible spread of the luteal phase in days");
    n("cycle.fertile_before", 5, 0, 10, PUB, "Fertile window starts this many days before estimated ovulation. To be confirmed");
    n("cycle.fertile_after", 1, 0, 5, PUB, "Fertile window ends this many days after estimated ovulation. To be confirmed");
    n("cycle.irregular_sd", 4, 1, 10, P, "Cycle spread above this many days counts as irregular");
    n("cycle.typical_min", 21, 15, 30, P, "Typical cycle length lower bound");
    n("cycle.typical_max", 35, 28, 50, P, "Typical cycle length upper bound");
    n("cycle.outlier_days", 10, 4, 30, P, "A cycle this far from the median is treated as an outlier");
    n("cycle.late_days", 7, 1, 30, P, "Days beyond the range before a late-period prompt");
    n("cycle.flag_bleed_days", 7, 3, 14, P, "Bleeding longer than this is worth mentioning at a clinic");
    n("cycle.flag_short", 21, 15, 28, P, "Repeated cycles shorter than this are worth mentioning");
    n("cycle.flag_long", 38, 30, 60, P, "Repeated cycles longer than this are worth mentioning");
    n("cycle.flag_amenorrhea", 90, 45, 180, P, "No period for this many days (not pregnant, not breastfeeding)");
    n("cycle.backdate_days", 60, 7, 365, P, "Entries older than this many days are flagged as back-dated");
    n("cycle.good_n", 6, 3, 12, P, "Cycles needed for Good confidence");
    n("cycle.good_sd", 2.5, 0.5, 6, P, "Maximum spread for Good confidence");
    n("cycle.coverage_floor", 0.8, 0.5, 1.0, P, "Simulation test fails below this coverage of the stated range");
    n("cycle.remind_lead_days", 2, 0, 7, P, "Reminder this many days before the expected period range. Clinic to confirm");
    n("bbt.rise", 0.2, 0.1, 0.6, PUB, "Rise in degrees C above the previous days. To be confirmed");
    n("bbt.days_high", 3, 2, 5, PUB, "Consecutive high days needed to mark ovulation as confirmed in hindsight");
    n("bbt.days_base", 6, 3, 10, PUB, "Previous days used as the baseline");
    n("bbt.min_c", 35.0, 33, 36, P, "Lowest plausible basal temperature");
    n("bbt.max_c", 38.5, 37, 41, P, "Highest plausible basal temperature");
    n("preg.term_days", 280, 250, 300, PUB, "Due date is LMP plus this many days");
    n("preg.redate_a", 5, 1, 30, P, "Re-date from scan if dating differs by more than this up to 8w6d. Clinician to confirm");
    n("preg.redate_b", 7, 1, 30, P, "Threshold 9w0d to 15w6d. Clinician to confirm");
    n("preg.redate_c", 10, 1, 30, P, "Threshold 16w0d to 21w6d. Clinician to confirm");
    n("preg.redate_d", 14, 1, 30, P, "Threshold 22w0d to 27w6d. Clinician to confirm");
    n("preg.redate_e", 21, 1, 40, P, "Threshold from 28w0d. Clinician to confirm");
    n("preg.tri2_days", 98, 90, 110, PUB, "Second trimester starts at 14w0d");
    n("preg.tri3_days", 196, 185, 210, PUB, "Third trimester starts at 28w0d");
    const char* anc[] = {"preg.anc1", "preg.anc2", "preg.anc3", "preg.anc4", "preg.anc5", "preg.anc6", "preg.anc7", "preg.anc8"};
    double aw[] = {12, 20, 26, 30, 34, 36, 38, 40};
    for (int i = 0; i < 8; i++) n(anc[i], aw[i], 4, 42, PUB, "WHO 8-contact model, to be confirmed against the Kenya MoH schedule");
    t("preg.danger_signs", "bleeding,severe_headache,blurred_vision,fits,severe_abdominal_pain,fever,leaking_fluid,face_hand_swelling,baby_moving_less,fainting,one_sided_pain,severe_vomiting,breathing_difficulty", P, "Clinician to confirm the list");
    t("post.danger_signs", "heavy_bleeding,fever,severe_headache,foul_discharge,low_mood,breathing_difficulty", P, "Clinician to confirm the list");
    t("cycle.suppress_contexts", "hormonal_contraception,postpartum,breastfeeding,recently_stopped_hormonal,perimenopause,early_years_after_first_period", P, "Clinician to confirm the list");
    n("fit.vertex", 13, 8, 20, P, "Vertex distance (lens plane to pupil plane) in mm. Optician or clinic to fit");
    n("fit.vertex_unc", 2.5, 0, 8, P, "Uncertainty of the vertex distance in mm");
    n("fit.default_d", 350, 250, 500, P, "Camera to lens distance used when no distance is known, in mm");
    n("fit.agree_pd", 0.7, 0.2, 3, P, "Photos must agree within this many mm for PD");
    n("fit.agree_other", 1.0, 0.2, 4, P, "Photos must agree within this many mm for other measurements");
    n("fit.scale_conflict", 0.03, 0.01, 0.2, P, "Two calibration sources may differ by this fraction");
    n("fit.tilt_max", 3, 1, 10, P, "Largest accepted camera or frame tilt in degrees");
    n("fit.mbs_margin", 2, 0, 6, P, "Safety margin added to the minimum blank size in mm. Optician to confirm");
    n("fit.near_dist", 400, 250, 600, P, "Reading distance used for near PD in mm. Optician to confirm");
    n("fit.pin_sigma_px", 1.5, 0.3, 6, P, "Pin placement spread in pixels");
    n("fit.min_lens_px", 150, 60, 600, P, "A lens narrower than this many pixels is refused");
    n("fit.a_min", 40, 30, 50, P, "Plausible eye size A, lowest, mm"); n("fit.a_max", 62, 55, 75, P, "Plausible eye size A, highest, mm");
    n("fit.dbl_min", 8, 2, 14, P, "Plausible bridge width, lowest, mm"); n("fit.dbl_max", 30, 20, 40, P, "Plausible bridge width, highest, mm");
    n("fit.b_min", 20, 10, 30, P, "Plausible lens height B, lowest, mm"); n("fit.b_max", 55, 40, 70, P, "Plausible lens height B, highest, mm");
    n("fit.single_widen", 1.5, 1, 3, P, "A single photo widens the uncertainty by this factor");
    n("fit.unknown_intrinsics_widen", 1.5, 1, 3, P, "Unknown camera intrinsics widen the uncertainty by this factor");
    n("fit.index_1_5", 1.5, 1.4, 1.9, PUB, "Lens material index"); n("fit.min_edge", 1.5, 0.8, 3, P, "Minimum edge thickness for plus lenses, mm"); n("fit.min_centre", 1.5, 0.8, 3, P, "Minimum centre thickness for minus lenses, mm");
    n("fit.daily_check_hours", 30, 6, 168, P, "Daily accuracy check is overdue after this many hours");
    n("fit.overdue_widen", 1.3, 1, 3, P, "An overdue or failed daily check widens uncertainty by this factor");
    n("pd.far_min", 40, 30, 60, P, "Far PD below this is refused");
    n("pd.far_max", 80, 60, 100, P, "Far PD above this is refused");
    n("pd.asym_max", 3, 1, 6, P, "Left and right half-PD may differ by at most this many mm");
    n("pd.trial_agree", 0.5, 0.1, 2, P, "Trials must agree within this many mm");
    n("pd.repeat_diff", 2, 0.5, 5, P, "A repeat in the same session may differ by at most this many mm");
    n("pd.dist_min", 300, 200, 400, P, "Nearest allowed face distance in mm");
    n("pd.dist_max", 450, 350, 700, P, "Farthest allowed face distance in mm");
    n("pd.plane_offset", 10, 0, 25, P, "Card on the forehead sits this many mm in front of the eye plane. Clinic to fit");
    n("pd.plane_unc", 4, 0, 15, P, "Uncertainty of the plane offset in mm (the spec range for card-plane error is 3 to 6 mm). Clinic to fit");
    n("pd.eyeball_r", 13.5, 10, 16, P, "Eye rotation radius in mm used by the convergence model. Clinic to fit");
    n("pd.conv_unc_frac", 0.25, 0, 1, P, "Share of the convergence correction treated as uncertain");
    n("pd.tilt_max", 3, 1, 10, P, "Largest accepted yaw, pitch or roll in degrees");
    n("pd.min_frames", 20, 5, 200, P, "Good frames needed per trial");
    n("pd.min_trial_s", 2, 0.5, 10, P, "Shortest accepted trial in seconds");
    n("pd.frame_spread_max", 1.0, 0.2, 5, P, "Largest frame-to-frame spread (robust SD) in mm");
    n("pd.trials", 3, 3, 6, P, "Independent trials per measurement");
    n("pd.scale_conflict", 0.10, 0.03, 0.3, P, "Card scale and iris scale may differ by this fraction");
    n("pd.iris_mm", 11.7, 10.5, 13, PUB, "Population-typical visible iris diameter, used for estimate mode");
    n("pd.iris_sd_frac", 0.045, 0.01, 0.15, PUB, "Spread of iris diameter in people");
    n("pd.calib_resid_frac", 0.005, 0, 0.05, P, "Camera calibration residual as a fraction of PD");
    n("pd.calib_untrusted_mult", 3, 1, 10, P, "Calibration residual multiplier when intrinsics are not trusted");
    n("pd.edge_sigma_px", 0.6, 0.1, 3, P, "Card edge localisation error in pixels");
    n("pd.px_mm_max", 0.32, 0.05, 1, P, "Largest accepted millimetres per pixel at the eye plane. Target is about 0.25, so use 1080p or better");
    n("pd.light_min", 0.5, 0.1, 1, P, "Lighting score below this pauses the run");
    n("pd.light_good_ms", 700, 100, 5000, P, "A lighting condition must be good this long before the run resumes");
    n("pd.sqi_floor", 0.5, 0.1, 1, P, "Below this quality no number is shown");
    n("pd.unc_max_estimate", 9, 2, 14, P, "Estimate mode (no card) is refused above this uncertainty in mm");
    n("pd.unc_max", 3.5, 1, 10, P, "Above this uncertainty in mm no number is shown");
    n("pd.liveness_min_motion_px", 0.04, 0, 1, P, "Smallest natural micro-motion of the eyes in pixels");
    n("pd.liveness_max_motion_px", 6, 1, 50, P, "Largest accepted motion in pixels");
    n("pd.screen_score_max", 0.6, 0.1, 1, P, "Above this the picture looks like a screen");
    n("pd.coverage_inflation", 2.0, 1, 4, P, "Expanded-uncertainty factor (about 2 for a 95% interval). Raise it if the study shows coverage under 95%");
    n("pd.min_age_years", 10, 0, 18, P, "Below this age show a note instead of a number");
    n("pd.fit_a", 1.0, 0.5, 1.5, P, "Study-fitted slope. Applied only when its status is clinic-approved");
    n("pd.fit_b", 0.0, -5, 5, P, "Study-fitted offset in mm. Applied only when its status is clinic-approved");
    return c;
  }

  static const char* range_why(const Item& i) { return (i.value < i.lo || i.value > i.hi) ? "out of range" : nullptr; }

  Json to_json() const {
    Json o = Json::object(), it = Json::object();
    o.set("config_version", version);
    for (auto& i : items) {
      Json e = Json::object();
      if (i.is_text) e.set("text", i.text); else { e.set("value", i.value); e.set("min", i.lo); e.set("max", i.hi); }
      e.set("status", i.status); e.set("source", i.source);
      it.set(i.key, e);
    }
    o.set("items", it);
    return o;
  }

  // Returns defaults with a notice when the file is invalid. Never throws.
  static Cfg load(const std::string& text) {
    Cfg d = defaults();
    try {
      Json j = Json::parse(text);
      if (!j.is_obj() || j.str("config_version").empty()) throw std::runtime_error("missing config_version");
      auto* its = j.find("items");
      if (!its || !its->is_obj()) throw std::runtime_error("missing items");
      Cfg c = d;
      c.version = j.str("config_version");
      for (auto& kv : its->obj()) {
        Item* tgt = nullptr;
        for (auto& i : c.items) if (i.key == kv.first) tgt = &i;
        if (!tgt) throw std::runtime_error("unknown key " + kv.first);
        const Json& e = kv.second;
        if (!Cfg::valid_status(e.str("status"))) throw std::runtime_error("bad status for " + kv.first);
        tgt->status = e.str("status");
        tgt->source = e.str("source", tgt->source);
        if (tgt->is_text) { if (!e.find("text") || e.str("text").empty()) throw std::runtime_error("empty list " + kv.first); tgt->text = e.str("text"); }
        else {
          if (!e.find("value") || !e.find("value")->is_num()) throw std::runtime_error("bad value for " + kv.first);
          tgt->value = e.num("value");
          if (range_why(*tgt)) throw std::runtime_error(kv.first + " " + range_why(*tgt));
        }
      }
      return c;
    } catch (const std::exception& e) {
      d.notice = std::string("Clinic settings were not valid and built-in defaults are in use: ") + e.what();
      return d;
    }
  }
};

// ---------------- helpers ----------------
inline double med(std::vector<double> v) {
  if (v.empty()) return 0;
  std::sort(v.begin(), v.end());
  size_t m = v.size() / 2;
  return v.size() % 2 ? v[m] : (v[m - 1] + v[m]) / 2;
}
inline double sd_of(const std::vector<double>& v) {
  if (v.size() < 2) return 0;
  double m = 0;
  for (double x : v) m += x;
  m /= double(v.size());
  double s = 0;
  for (double x : v) s += (x - m) * (x - m);
  return std::sqrt(s / double(v.size() - 1));
}
inline int64_t rnd(double x) { return int64_t(std::floor(x + 0.5)); }
inline double round_to(double v, double k) { return std::round(v * k) / k; }

// ---------------- cycle engine ----------------
enum Ctx : uint32_t { HORMONAL = 1, POSTPARTUM = 2, BREASTFEEDING = 4, STOPPED_HORMONAL = 8, PERIMENOPAUSE = 16, EARLY_YEARS = 32, PREGNANT = 64 };

struct Temp { int64_t day; double c; };
struct CycleIn {
  std::vector<int64_t> starts;   // period start days, any order
  int64_t today = 0;
  std::vector<int64_t> lh_pos, eggwhite;
  std::vector<Temp> bbt;
  uint32_t ctx = 0;
  int max_bleed_days = 0;
  bool heavy_flow = false, severe_pain = false;
};
struct CycleOut {
  int n_cycles = 0, n_used = 0, ignored_future = 0;
  std::vector<int> lengths;
  double median = 0, sd = 0, completeness = 1;
  std::string status;       // ok | not_enough_data | not_enough_regular_data | suppressed
  std::string reason;       // too_few | irregular_sd | atypical_length | context
  std::string confidence;   // Good | Fair | Low | ""
  bool has_next = false; int64_t next_lo = 0, next_hi = 0, next_c = 0;
  bool has_ov = false; int64_t ov_lo = 0, ov_hi = 0;
  bool has_fw = false; int64_t fw_lo = 0, fw_hi = 0;
  bool late = false; int64_t late_by = 0;
  bool ov_confirmed = false; int64_t ov_day = 0;
  double luteal_used = 14; std::string luteal_source;   // config | own
  bool lh_sign = false; int64_t lh_lo = 0, lh_hi = 0;
  bool mucus_sign = false;
  std::vector<std::string> flags;
};

// Hindsight rule: bbt.days_high consecutive days at least bbt.rise above the mean of the bbt.days_base days before them.
inline bool bbt_ovulation(const std::vector<Temp>& all, int64_t from, int64_t to, const Cfg& c, int64_t& ov_day) {
  std::map<int64_t, double> t;
  for (auto& x : all) if (x.c >= c.get("bbt.min_c") && x.c <= c.get("bbt.max_c")) t[x.day] = x.c;
  int hi_n = int(c.get("bbt.days_high")), base_n = int(c.get("bbt.days_base"));
  for (int64_t d = from + base_n; d + hi_n - 1 <= to; d++) {
    double s = 0; bool ok = true;
    for (int k = 1; k <= base_n; k++) { auto it = t.find(d - k); if (it == t.end()) { ok = false; break; } s += it->second; }
    if (!ok) continue;
    double base = s / base_n;
    for (int k = 0; k < hi_n && ok; k++) { auto it = t.find(d + k); if (it == t.end() || it->second < base + c.get("bbt.rise") - 1e-9) ok = false; }
    if (ok) { ov_day = d - 1; return true; }
  }
  return false;
}

inline CycleOut cycle_predict(CycleIn in, const Cfg& c) {
  CycleOut o;
  std::vector<int64_t> st;
  for (int64_t s : in.starts) { if (s > in.today) o.ignored_future++; else st.push_back(s); }
  std::sort(st.begin(), st.end());
  st.erase(std::unique(st.begin(), st.end()), st.end());
  std::vector<double> raw; int excluded = 0;
  for (size_t i = 1; i < st.size(); i++) {
    int64_t L = st[i] - st[i - 1];
    if (L < 10 || L > 120) { excluded++; continue; }
    raw.push_back(double(L));
  }
  // A gap that is close to a whole multiple of the usual length means one or more periods were not logged.
  // It is left out of the statistics and reported in the completeness figure, not treated as a long cycle.
  std::vector<double> lens;
  double usual = med(raw);
  for (double L : raw) {
    double k = L / (usual > 0 ? usual : 1);
    if (k >= 1.6 && std::fabs(k - std::floor(k + 0.5)) < 0.25) { excluded++; continue; }
    lens.push_back(L);
  }
  o.n_cycles = int(lens.size());
  size_t hn = size_t(c.get("cycle.history_n"));
  std::vector<double> recent(lens.end() - long(std::min(hn, lens.size())), lens.end());
  double m0 = med(recent), od = c.get("cycle.outlier_days");
  std::vector<double> kept;
  for (double x : recent) if (std::fabs(x - m0) <= od) kept.push_back(x);
  if (kept.empty()) kept = recent;
  o.n_used = int(kept.size());
  for (double x : recent) o.lengths.push_back(int(x));
  o.median = med(kept); o.sd = sd_of(kept);
  o.completeness = (lens.size() + size_t(excluded)) ? double(lens.size()) / double(lens.size() + size_t(excluded)) : 1.0;
  if (excluded) o.flags.push_back("missed_or_split_cycles");
  if (o.ignored_future) o.flags.push_back("future_entries_ignored");

  if (in.ctx & PREGNANT) { o.status = "suppressed"; o.reason = "context"; return o; }
  if (st.empty() || o.n_cycles < int(c.get("cycle.min_cycles_predict"))) { o.status = "not_enough_data"; o.reason = "too_few"; return o; }

  int64_t last = st.back();
  double w = std::max(c.get("cycle.range_min_half"), c.get("cycle.z") * o.sd);
  double cen = double(last) + o.median;
  o.has_next = true; o.next_c = rnd(cen); o.next_lo = int64_t(std::floor(cen - w)); o.next_hi = int64_t(std::ceil(cen + w));
  o.confidence = (o.n_used >= int(c.get("cycle.good_n")) && o.sd <= c.get("cycle.good_sd")) ? "Good" : (o.n_used >= int(c.get("cycle.min_cycles_fertile")) && o.sd <= c.get("cycle.irregular_sd")) ? "Fair" : "Low";

  // late-period prompt
  if (in.today > o.next_hi + int64_t(c.get("cycle.late_days"))) { o.late = true; o.late_by = in.today - o.next_hi; }

  // the person's own luteal phase from confirmed ovulations in completed cycles
  std::vector<double> lut;
  for (size_t i = 1; i < st.size(); i++) { int64_t d; if (bbt_ovulation(in.bbt, st[i - 1], st[i] - 1, c, d)) { double l = double(st[i] - d); if (l >= 8 && l <= 20) lut.push_back(l); } }
  o.luteal_used = c.get("cycle.luteal"); o.luteal_source = "config";
  if (lut.size() >= 2) { o.luteal_used = med(lut); o.luteal_source = "own"; }

  // signs in the current cycle
  int64_t d;
  if (bbt_ovulation(in.bbt, last, in.today, c, d)) { o.ov_confirmed = true; o.ov_day = d; }
  for (int64_t l : in.lh_pos) if (l >= last && l <= in.today) { o.lh_sign = true; o.lh_lo = l + 1; o.lh_hi = l + 2; }
  for (int64_t e : in.eggwhite) if (e >= last && e <= in.today) o.mucus_sign = true;

  // pattern flags: wording is "consider mentioning this at a clinic", never a diagnosis
  if (in.max_bleed_days > int(c.get("cycle.flag_bleed_days"))) o.flags.push_back("long_bleeding");
  int odd = 0, cnt = 0;
  for (size_t i = lens.size() > 3 ? lens.size() - 3 : 0; i < lens.size(); i++) { cnt++; if (lens[i] < c.get("cycle.flag_short") || lens[i] > c.get("cycle.flag_long")) odd++; }
  if (cnt >= 2 && odd >= 2) o.flags.push_back("repeated_atypical_cycles");
  if (in.today - last > int64_t(c.get("cycle.flag_amenorrhea")) && !(in.ctx & (BREASTFEEDING | POSTPARTUM | PREGNANT))) o.flags.push_back("no_period_90_days");
  if (in.heavy_flow) o.flags.push_back("very_heavy_flow");
  if (in.severe_pain) o.flags.push_back("severe_pain");

  // ovulation and fertile window only when the data are regular and no suppressing context applies
  uint32_t sup = in.ctx & (HORMONAL | POSTPARTUM | BREASTFEEDING | STOPPED_HORMONAL | PERIMENOPAUSE | EARLY_YEARS);
  if (sup) { o.status = "suppressed"; o.reason = "context"; return o; }
  if (o.n_cycles < int(c.get("cycle.min_cycles_fertile"))) { o.status = "not_enough_regular_data"; o.reason = "too_few"; return o; }
  if (o.sd > c.get("cycle.irregular_sd")) { o.status = "not_enough_regular_data"; o.reason = "irregular_sd"; return o; }
  if (o.median < c.get("cycle.typical_min") || o.median > c.get("cycle.typical_max")) { o.status = "not_enough_regular_data"; o.reason = "atypical_length"; return o; }
  double ow = std::sqrt((c.get("cycle.z") * o.sd) * (c.get("cycle.z") * o.sd) + c.get("cycle.luteal_half") * c.get("cycle.luteal_half"));
  double ov = double(o.next_c) - o.luteal_used;
  o.has_ov = true; o.ov_lo = int64_t(std::floor(ov - ow)); o.ov_hi = int64_t(std::ceil(ov + ow));
  o.has_fw = true; o.fw_lo = o.ov_lo - int64_t(c.get("cycle.fertile_before")); o.fw_hi = o.ov_hi + int64_t(c.get("cycle.fertile_after"));
  o.status = "ok";
  return o;
}

// Entry checks: future dates ignored, old dates flagged, clock moved backwards, duplicates.
inline std::string check_entry(int64_t day, int64_t today, int64_t last_seen_clock, const std::vector<int64_t>& existing, const Cfg& c) {
  if (today < last_seen_clock) return "clock_backwards";
  if (day > today) return "future_ignored";
  if (std::find(existing.begin(), existing.end(), day) != existing.end()) return "duplicate";
  if (today - day > int64_t(c.get("cycle.backdate_days"))) return "backdated_flag";
  return "ok";
}
inline bool temp_plausible(double c_, const Cfg& c) { return c_ >= c.get("bbt.min_c") && c_ <= c.get("bbt.max_c"); }

// ---------------- pregnancy engine ----------------
struct PregIn { int64_t today = 0; bool has_lmp = false; int64_t lmp = 0; bool has_scan = false; int64_t scan_day = 0; int scan_ga_days = 0; };
struct PregOut {
  bool valid = false; std::string why, method;
  int64_t due = 0, start = 0; int ga_days = 0, weeks = 0, days = 0, trimester = 0, month = 0, days_to_due = 0, diff_days = 0;
  bool redated = false; int next_anc_week = 0; int64_t next_anc_day = 0; std::vector<int> anc_weeks;
};
inline int redate_threshold(int ga_days, const Cfg& c) {
  if (ga_days <= 62) return int(c.get("preg.redate_a"));
  if (ga_days <= 111) return int(c.get("preg.redate_b"));
  if (ga_days <= 153) return int(c.get("preg.redate_c"));
  if (ga_days <= 195) return int(c.get("preg.redate_d"));
  return int(c.get("preg.redate_e"));
}
inline PregOut preg_calc(const PregIn& in, const Cfg& c) {
  PregOut o;
  int term = int(c.get("preg.term_days"));
  if (!in.has_lmp && !in.has_scan) { o.why = "no_date"; return o; }
  if (in.has_lmp && in.lmp > in.today) { o.why = "future_lmp"; return o; }
  if (in.has_scan && (in.scan_ga_days < 0 || in.scan_ga_days > term || in.scan_day > in.today)) { o.why = "bad_scan"; return o; }
  if (in.has_lmp && !in.has_scan) { o.start = in.lmp; o.method = "lmp"; }
  else if (!in.has_lmp) { o.start = in.scan_day - in.scan_ga_days; o.method = "scan"; }
  else {
    int64_t lmp_ga = in.scan_day - in.lmp;
    o.diff_days = int(std::llabs(lmp_ga - in.scan_ga_days));
    if (o.diff_days > redate_threshold(in.scan_ga_days, c)) { o.start = in.scan_day - in.scan_ga_days; o.method = "scan"; o.redated = true; }
    else { o.start = in.lmp; o.method = "lmp"; }
  }
  o.due = o.start + term;
  o.ga_days = int(in.today - o.start);
  if (o.ga_days < 0 || o.ga_days > term + 21) { o.why = "implausible_ga"; return o; }
  o.valid = true;
  o.weeks = o.ga_days / 7; o.days = o.ga_days % 7;
  o.trimester = o.ga_days < int(c.get("preg.tri2_days")) ? 1 : o.ga_days < int(c.get("preg.tri3_days")) ? 2 : 3;
  o.month = int(std::floor(double(o.ga_days) / 30.4375)) + 1;
  o.days_to_due = int(o.due - in.today);
  for (int i = 1; i <= 8; i++) o.anc_weeks.push_back(int(c.get("preg.anc" + std::to_string(i))));
  for (int w : o.anc_weeks) if (w * 7 >= o.ga_days) { o.next_anc_week = w; o.next_anc_day = o.start + w * 7; break; }
  return o;
}

// Danger signs: any one means "go to a health facility today". The list comes from the config and a clinician confirms it.
inline bool danger_any(const std::vector<std::string>& ticked, const std::string& list_csv) {
  for (auto& t : ticked) {
    size_t p = 0;
    while (p <= list_csv.size()) {
      size_t q = list_csv.find(',', p);
      std::string id = list_csv.substr(p, q == std::string::npos ? std::string::npos : q - p);
      if (id == t) return true;
      if (q == std::string::npos) break;
      p = q + 1;
    }
  }
  return false;
}

}  // namespace kp::health
