// Kipimo analysis engine. The same algorithms the phone runs, in C++, so recordings can be re-analysed on the server
// (study verification, batch reprocessing, regression tests against the app). Pure functions, no I/O, no dependencies.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <string>
#include <vector>

namespace kp::dsp {

using Vec = std::vector<double>;
constexpr double PI = 3.14159265358979323846;

inline double clamp(double x, double a, double b) { return std::max(a, std::min(b, x)); }
inline double mean(const Vec& a) { if (a.empty()) return 0; double s = 0; for (double v : a) s += v; return s / double(a.size()); }
inline double stdev(const Vec& a) {
  if (a.size() < 2) return 0;
  double m = mean(a), s = 0;
  for (double v : a) s += (v - m) * (v - m);
  return std::sqrt(s / double(a.size() - 1));
}
inline double rms(const Vec& a) { if (a.empty()) return 0; double s = 0; for (double v : a) s += v * v; return std::sqrt(s / double(a.size())); }
inline double median(Vec a) {
  if (a.empty()) return 0;
  std::sort(a.begin(), a.end());
  size_t m = a.size() / 2;
  return a.size() % 2 ? a[m] : (a[m - 1] + a[m]) / 2;
}
inline Vec slice(const Vec& a, size_t from, size_t to) { return Vec(a.begin() + long(from), a.begin() + long(to)); }
inline Vec head(const Vec& a, size_t n) { return Vec(a.begin(), a.begin() + long(std::min(n, a.size()))); }

struct Biquad {
  double b0, b1, b2, a1, a2, x1 = 0, x2 = 0, y1 = 0, y2 = 0;
  Biquad(bool lowpass, double fs, double f0, double q = 0.7071067811865476) {
    double w = 2 * PI * f0 / fs, c = std::cos(w), s = std::sin(w), al = s / (2 * q);
    double nb0 = lowpass ? (1 - c) / 2 : (1 + c) / 2, nb1 = lowpass ? 1 - c : -(1 + c), a0 = 1 + al;
    b0 = nb0 / a0; b1 = nb1 / a0; b2 = nb0 / a0; a1 = -2 * c / a0; a2 = (1 - al) / a0;
  }
  double step(double x) {
    double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
    x2 = x1; x1 = x; y2 = y1; y1 = y;
    return y;
  }
};

struct BpStream {
  Biquad hp0, hp1, lp0, lp1;
  BpStream(double fs, double f1, double f2) : hp0(false, fs, f1), hp1(false, fs, f1), lp0(true, fs, f2), lp1(true, fs, f2) {}
  double step(double x) { return lp1.step(lp0.step(hp1.step(hp0.step(x)))); }
};

inline Vec bandpass(const Vec& x, double fs, double f1, double f2) {
  double m = mean(x);
  Vec z(x.size());
  for (size_t i = 0; i < x.size(); i++) z[i] = x[i] - m;
  auto run = [&](const Vec& a) { BpStream f(fs, f1, f2); Vec o(a.size()); for (size_t i = 0; i < a.size(); i++) o[i] = f.step(a[i]); return o; };
  Vec y = run(z);
  std::reverse(y.begin(), y.end());
  Vec r = run(y);
  std::reverse(r.begin(), r.end());
  return r;
}

inline Vec resample(const Vec& ts, const Vec& v, double fs) {
  size_t n = ts.size();
  Vec out;
  if (n < 2 || v.size() < n) return out;
  double dt = 1000.0 / fs, t = ts[0];
  size_t j = 0;
  while (t <= ts[n - 1]) {
    while (j + 2 < n && ts[j + 1] < t) j++;
    double a = ts[j], b = ts[j + 1], u = b > a ? (t - a) / (b - a) : 0;
    out.push_back(v[j] + (v[j + 1] - v[j]) * clamp(u, 0, 1));
    t += dt;
  }
  return out;
}

struct Peak { double f = 0, share = 0, p = 0, pw = 0; };

inline Peak peak(const Vec& x, double fs, double f1, double f2, double df) {
  size_t n = x.size();
  if (n < 8) return {};
  double m = mean(x);
  Vec w(n);
  for (size_t i = 0; i < n; i++) w[i] = (x[i] - m) * (0.5 - 0.5 * std::cos(2 * PI * double(i) / double(n - 1)));
  Vec fl, pl;
  double tot = 0;
  size_t bi = 0;
  for (double f = f1; f <= f2 + 1e-9; f += df) {
    double re = 0, im = 0, om = 2 * PI * f / fs;
    for (size_t i = 0; i < n; i++) { re += w[i] * std::cos(om * double(i)); im += w[i] * std::sin(om * double(i)); }
    double p = re * re + im * im;
    fl.push_back(f); pl.push_back(p); tot += p;
    if (p > pl[bi]) bi = pl.size() - 1;
  }
  double f0 = fl[bi];
  if (bi > 0 && bi + 1 < pl.size()) {
    double a = pl[bi - 1], b = pl[bi], c = pl[bi + 1], d = a - 2 * b + c;
    if (d < 0) f0 += df * 0.5 * (a - c) / d;
  }
  double lobe = 2 * fs / double(n), lp = 0;
  for (size_t i = 0; i < fl.size(); i++) if (std::fabs(fl[i] - fl[bi]) <= lobe + 1e-9) lp += pl[i];
  Peak r;
  r.f = f0; r.share = tot > 0 ? lp / tot : 0; r.p = pl[bi]; r.pw = tot / double(std::max<size_t>(1, pl.size()));
  return r;
}

struct Auto { double f = 0, r = 0; };

inline Auto autoperiod(const Vec& x, double fs, double f1, double f2) {
  long n = long(x.size());
  long lo = std::max(2L, long(std::floor(fs / f2))), hi = std::min(n - 2, long(std::ceil(fs / f1)));
  if (hi <= lo + 2) return {};
  double m = mean(x);
  Vec z(static_cast<size_t>(n), 0.0);
  double e0 = 0;
  for (long i = 0; i < n; i++) { z[size_t(i)] = x[size_t(i)] - m; e0 += z[size_t(i)] * z[size_t(i)]; }
  if (e0 == 0) return {};
  Vec r(size_t(hi + 2), 0.0);
  for (long l = lo - 1; l <= hi + 1; l++) {
    double s = 0;
    for (long i = 0; i + l < n; i++) s += z[size_t(i)] * z[size_t(i + l)];
    r[size_t(l)] = s / e0 * double(n) / double(n - l);
  }
  long best = lo;
  double bv = -9;
  for (long l = lo; l <= hi; l++) {
    double v = r[size_t(l)];
    if (v > bv && v >= r[size_t(l - 1)] && v >= r[size_t(l + 1)]) { bv = v; best = l; }
  }
  if (bv < -8) return {};
  double l0 = double(best), a = r[size_t(best - 1)], b = r[size_t(best)], c = r[size_t(best + 1)], d = a - 2 * b + c;
  if (d < 0) l0 += 0.5 * (a - c) / d;
  return {fs / l0, bv};
}

struct Pca { double v[3]; Vec proj; double share = 0; };

inline Pca pca3(const Vec& X, const Vec& Y, const Vec& Z) {
  size_t n = X.size();
  double mx = mean(X), my = mean(Y), mz = mean(Z), a = 0, b = 0, c = 0, d = 0, e = 0, f = 0;
  for (size_t i = 0; i < n; i++) {
    double x = X[i] - mx, y = Y[i] - my, z = Z[i] - mz;
    a += x * x; b += x * y; c += x * z; d += y * y; e += y * z; f += z * z;
  }
  double v[3] = {0.58, 0.58, 0.58}, L = 0;
  for (int k = 0; k < 40; k++) {
    double u0 = a * v[0] + b * v[1] + c * v[2], u1 = b * v[0] + d * v[1] + e * v[2], u2 = c * v[0] + e * v[1] + f * v[2];
    L = std::hypot(std::hypot(u0, u1), u2);
    if (L == 0) L = 1;
    v[0] = u0 / L; v[1] = u1 / L; v[2] = u2 / L;
  }
  double tr = (a + d + f == 0) ? 1 : a + d + f;
  Pca r;
  r.v[0] = v[0]; r.v[1] = v[1]; r.v[2] = v[2];
  r.proj.resize(n);
  for (size_t i = 0; i < n; i++) r.proj[i] = (X[i] - mx) * v[0] + (Y[i] - my) * v[1] + (Z[i] - mz) * v[2];
  r.share = clamp(L / tr, 0, 1);
  return r;
}

inline int rising_count(const Vec& x, double fs) {
  double h = stdev(x) * 0.15, last = -1e9;
  int st = -1, c = 0;
  for (size_t i = 0; i < x.size(); i++) {
    if (st <= 0 && x[i] > h) {
      if (st < 0 || double(i) - last > fs * 0.25) { c++; last = double(i); }
      st = 1;
    } else if (x[i] < -h) st = 0;
  }
  return std::max(0, c);
}

struct Timing { double hz = 0, jit = 1, q = 0, rq = 0, jq = 0; };

inline Timing timing(const Vec& ts, double target) {
  size_t n = ts.size();
  if (n < 4) return {};
  Vec d(n - 1);
  for (size_t i = 0; i + 1 < n; i++) d[i] = ts[i + 1] - ts[i];
  double md = median(d);
  if (md <= 0) return {};
  Vec kept;
  for (double v : d) if (v < md * 4) kept.push_back(v);
  Timing t;
  t.hz = 1000 / md;
  t.jit = stdev(kept) / md;
  t.rq = clamp(t.hz / (target * 0.8), 0, 1);
  t.jq = clamp(1.25 - t.jit * 2.5, 0, 1);
  t.q = t.rq * 0.5 + t.jq * 0.5;
  return t;
}

// ---------------- breathing rate ----------------
struct RR {
  double rate = 0, unc = 99, sqi = 0, W = 0, hz = 0, ac = 0, peaks = 0, share = 0, amp = 0, ampQ = 0;
  std::string why, from;
};

inline RR analyse_rr(const Vec& ts, const Vec& ax, const Vec& ay, const Vec& az, const Vec* gx, const Vec* gy, const Vec* gz, double hz_target, double tier_unc) {
  RR out;
  if (ts.size() < 30 || ax.size() != ts.size() || ay.size() != ts.size() || az.size() != ts.size()) { out.why = "short"; return out; }
  double W = (ts.back() - ts.front()) / 1000, fs = 25, F1 = 0.1, F2 = 1.5;
  out.W = W;
  if (W < 8) { out.why = "short"; return out; }
  Timing tm = timing(ts, hz_target);
  Vec A0 = resample(ts, ax, fs), A1 = resample(ts, ay, fs), A2 = resample(ts, az, fs);
  size_t n = std::min({A0.size(), A1.size(), A2.size()});
  if (double(n) < fs * 8) { out.why = "short"; return out; }
  Pca pa = pca3(head(A0, n), head(A1, n), head(A2, n));
  struct Cand { std::string k; Vec x, bp, core; Peak pk; Auto ac; double amp = 0; };
  std::vector<Cand> cand;
  cand.push_back({"accel", pa.proj, {}, {}, {}, {}, 0});
  if (gx && gy && gz && gx->size() == ts.size() && gy->size() == ts.size() && gz->size() == ts.size()) {
    Vec G0 = resample(ts, *gx, fs), G1 = resample(ts, *gy, fs), G2 = resample(ts, *gz, fs);
    size_t m = std::min({n, G0.size(), G1.size(), G2.size()});
    if (double(m) >= fs * 8) cand.push_back({"gyro", pca3(head(G0, m), head(G1, m), head(G2, m)).proj, {}, {}, {}, {}, 0});
  }
  double sd0 = stdev(pa.proj);
  for (auto& c : cand) {
    c.bp = bandpass(c.x, fs, F1, F2);
    size_t trim = size_t(std::floor(fs * 1.5));
    Vec core = c.bp.size() > 2 * trim ? slice(c.bp, trim, c.bp.size() - trim) : c.bp;
    c.core = double(core.size()) > fs * 5 ? core : c.bp;
    c.pk = peak(c.core, fs, F1, F2, 0.01);
    c.ac = autoperiod(c.core, fs, F1, F2);
    c.amp = rms(c.core);
  }
  std::stable_sort(cand.begin(), cand.end(), [](const Cand& a, const Cand& b) { return a.pk.share > b.pk.share; });
  Cand& best = cand[0];
  Peak pk = best.pk;
  Auto ac = best.ac;
  double fused = pk.f;
  out.from = "spectrum";
  if (cand.size() > 1) {
    Cand& o2 = cand[1];
    if (pk.f > 0 && std::fabs(o2.pk.f - pk.f) / pk.f < 0.1 && o2.pk.share > 0.2) {
      fused = (pk.f * pk.share + o2.pk.f * o2.pk.share) / (pk.share + o2.pk.share);
      out.from = "accel+gyro";
    }
  }
  int cnt = rising_count(best.core, fs);
  double fpk = double(cnt) / (double(best.core.size()) / fs);
  double agree = ac.f != 0 && fused > 0 ? std::fabs(ac.f - fused) / fused : 1;
  double agreeP = fpk != 0 && fused > 0 ? std::fabs(fpk - fused) / fused : 1;
  double shareQ = clamp((pk.share - 0.12) / 0.38, 0, 1), agQ = clamp(1 - (agree - 0.06) / 0.2, 0, 1), pkQ = clamp(1 - (agreeP - 0.1) / 0.25, 0, 1);
  double ampQ = clamp((best.amp - 0.002) / 0.006, 0, 1);
  double motQ = clamp((best.amp / (sd0 == 0 ? 1 : sd0) - 0.15) / 0.35, 0, 1);
  double sqi = (0.34 * shareQ + 0.22 * agQ + 0.1 * pkQ + 0.14 * motQ + 0.2 * tm.q) * (0.4 + 0.6 * ampQ);
  if (agree > 0.25 && agreeP > 0.25) sqi = std::min(sqi, 0.45);
  double res = 60 / std::max(W, 1.0), dis = std::min(std::fabs(ac.f - fused), std::fabs(fpk - fused)) * 60;
  out.rate = 60 * fused; out.unc = std::max(0.6, std::sqrt(res * res + dis * dis)) * (0.5 + 0.5 * tier_unc);
  out.sqi = clamp(sqi, 0, 1); out.hz = tm.hz; out.ac = ac.f * 60; out.peaks = fpk * 60; out.share = pk.share; out.amp = best.amp; out.ampQ = ampQ;
  return out;
}

// ---------------- tremor ----------------
struct Tremor { double f = 0, rms_g = 0, share = 0, sqi = 0, hz = 0, unc = 0, W = 0; bool present = false; std::string why; };

inline Tremor analyse_tremor(const Vec& ts, const Vec& ax, const Vec& ay, const Vec& az, double hz_target, double tier_unc) {
  Tremor out;
  if (ts.size() < 30 || ax.size() != ts.size() || ay.size() != ts.size() || az.size() != ts.size()) { out.why = "short"; return out; }
  double W = (ts.back() - ts.front()) / 1000;
  Timing tm = timing(ts, hz_target);
  out.W = W; out.hz = tm.hz;
  if (W < 3) { out.why = "short"; return out; }
  double fs = std::min(50.0, std::max(25.0, std::round(tm.hz > 0 && std::isfinite(tm.hz) ? tm.hz : 50.0)));
  Vec A[3] = {resample(ts, ax, fs), resample(ts, ay, fs), resample(ts, az, fs)};
  size_t n = std::min({A[0].size(), A[1].size(), A[2].size()});
  double hi = std::min(14.0, fs * 0.45);
  Vec H[3];
  for (int k = 0; k < 3; k++) H[k] = bandpass(head(A[k], n), fs, 1.5, hi);
  Pca p = pca3(H[0], H[1], H[2]);
  size_t trim = size_t(std::floor(fs * 0.5));
  if (n <= 2 * trim + 8) { out.why = "short"; return out; }
  Vec x = slice(p.proj, trim, n - trim);
  Peak pk = peak(x, fs, 3.0, 12.0, 0.05);
  double r = rms(x) / 9.81;
  Vec slow;
  for (int k = 0; k < 3; k++) { Vec b = bandpass(head(A[k], n), fs, 0.2, 1.4); slow.insert(slow.end(), b.begin(), b.end()); }
  double slowRms = rms(slow) / 9.81, motQ = clamp(1 - (slowRms / std::max(r, 1e-4) - 1.5) / 3, 0, 1), rateQ = clamp((tm.hz - 25) / 15, 0, 1);
  bool present = r >= 0.004;
  double shareQ = present ? clamp((pk.share - 0.1) / 0.3, 0, 1) : 1;
  out.f = pk.f; out.rms_g = r; out.share = pk.share; out.present = present;
  out.sqi = clamp((0.4 * shareQ + 0.3 * motQ + 0.3 * std::min(rateQ, tm.q + 0.2)) * (tm.hz < 25 ? 0.5 : 1.0), 0, 1);
  out.unc = std::max(0.1, 1 / W) * tier_unc;
  return out;
}

// ---------------- standing sway ----------------
struct Sway { double rms = 0, f = 0, sqi = 0, hz = 0, W = 0, gm = 9.81; int score = 0; std::string why; };

inline Sway analyse_sway(const Vec& ts, const Vec& ax, const Vec& ay, const Vec& az, double hz_target) {
  Sway out;
  if (ts.size() < 30 || ax.size() != ts.size() || ay.size() != ts.size() || az.size() != ts.size()) { out.why = "short"; return out; }
  double W = (ts.back() - ts.front()) / 1000, fs = 25;
  Timing tm = timing(ts, hz_target);
  out.W = W; out.hz = tm.hz;
  if (W < 3) { out.why = "short"; return out; }
  Vec A[3] = {resample(ts, ax, fs), resample(ts, ay, fs), resample(ts, az, fs)};
  size_t n = std::min({A[0].size(), A[1].size(), A[2].size()});
  double g[3] = {mean(head(A[0], n)), mean(head(A[1], n)), mean(head(A[2], n))};
  double gm = std::hypot(std::hypot(g[0], g[1]), g[2]);
  if (gm == 0) gm = 1;
  double u[3] = {g[0] / gm, g[1] / gm, g[2] / gm};
  double e1[3] = {1, 0, 0};
  if (std::fabs(u[0]) >= 0.8) { e1[0] = 0; e1[1] = 1; }
  double dp = e1[0] * u[0] + e1[1] * u[1] + e1[2] * u[2];
  for (int i = 0; i < 3; i++) e1[i] -= dp * u[i];
  double l = std::hypot(std::hypot(e1[0], e1[1]), e1[2]);
  if (l == 0) l = 1;
  for (int i = 0; i < 3; i++) e1[i] /= l;
  double e2[3] = {u[1] * e1[2] - u[2] * e1[1], u[2] * e1[0] - u[0] * e1[2], u[0] * e1[1] - u[1] * e1[0]};
  Vec X(n), Y(n), tilt(n);
  for (size_t i = 0; i < n; i++) {
    X[i] = A[0][i] * e1[0] + A[1][i] * e1[1] + A[2][i] * e1[2];
    Y[i] = A[0][i] * e2[0] + A[1][i] * e2[1] + A[2][i] * e2[2];
    tilt[i] = A[0][i] * u[0] + A[1][i] * u[1] + A[2][i] * u[2];
  }
  Vec bx = bandpass(X, fs, 0.3, 3.0), by = bandpass(Y, fs, 0.3, 3.0);
  size_t trim = size_t(std::floor(fs * 0.7));
  if (n <= 2 * trim + 8) { out.why = "short"; return out; }
  Vec cx = slice(bx, trim, n - trim), cy = slice(by, trim, n - trim);
  double r = std::hypot(rms(cx), rms(cy)), tiltDrift = stdev(tilt) / gm;
  double walkQ = clamp(1 - (r - 0.8) / 1.2, 0, 1), tiltQ = clamp(1 - (tiltDrift - 0.02) / 0.08, 0, 1);
  out.rms = r; out.gm = gm;
  out.sqi = clamp(std::min(0.4 * walkQ + 0.3 * tiltQ + 0.3 * tm.q, 0.25 + 0.75 * walkQ), 0, 1);
  out.f = peak(cx, fs, 0.3, 3.0, 0.02).f;
  out.score = int(std::round(clamp(r / 0.25, 0, 1) * 100));
  return out;
}

// ---------------- audio events ----------------
struct Env { double t, v; };
struct Cough { double t, len, p; };

inline std::vector<Cough> detect_coughs(const std::vector<Env>& env, double floor_lin) {
  double thr = std::max(floor_lin * 4, 0.02), onT = -1, onP = 0, onE = 0, last = -1e9;
  bool on = false;
  std::vector<Cough> out;
  for (auto& e : env) {
    if (e.v > thr) {
      if (!on) {
        if (e.t - last < 400) continue;
        on = true; onT = e.t; onP = e.v;
      }
      onP = std::max(onP, e.v); onE = e.t;
    } else if (on) {
      double len = onE - onT;
      if (len >= 70 && len <= 1200) out.push_back({onT, len, onP});
      last = e.t; on = false;
    }
  }
  if (on) { double len = onE - onT; if (len >= 70 && len <= 1200) out.push_back({onT, len, onP}); }
  return out;
}

struct Blow { double area = 0, pk = 0, dur = 0; };

inline Blow blow_index(const std::vector<Env>& env, double floor_lin) {
  Blow b;
  for (size_t i = 1; i < env.size(); i++) {
    double dt = (env[i].t - env[i - 1].t) / 1000, v = std::max(0.0, env[i].v - floor_lin * 1.5);
    b.area += v * dt; b.pk = std::max(b.pk, env[i].v);
    if (v > 0.3 * std::max(0.05, b.pk)) b.dur += dt;
  }
  return b;
}

inline double floor_quality(double floor_db) { return clamp((-30 - floor_db) / 25, 0, 1); }

// ---------------- capillary refill, replayed over a recorded fingertip trace ----------------
struct Frame { double t, r, g, b, clip; };
struct Crt { bool ok = false; double seconds = 0, unc = 0, press_depth = 0, fps = 0, sqi = 0; std::string why; };

inline bool is_finger(const Frame& f) { return f.r > 70 && f.r > 1.35 * f.g && f.clip < 0.25; }

inline Crt analyse_crt(const std::vector<Frame>& fr, double fps_target, double tier_unc) {
  Crt out;
  if (fr.size() < 30) { out.why = "short"; return out; }
  int si = 0;
  double base = 0, t0 = fr[0].t, tPress = 0, dev = 0, tCue = 0, tOn = 0, hi = 0, lowT = 0, offT = 0;
  int lowRun = 0, restarts = 0;
  bool onset = false;
  std::vector<double> sm;
  for (size_t i = 0; i < fr.size(); i++) {
    const Frame& f = fr[i];
    bool on = is_finger(f);
    sm.push_back(f.r);
    if (sm.size() > 3) sm.erase(sm.begin());
    double rs = mean(sm);
    if (si == 0) {
      if (!on) t0 = f.t;
      else {
        Vec win;
        for (size_t k = i >= 30 ? i - 30 : 0; k <= i; k++) win.push_back(fr[k].r);
        double cv = stdev(win) / std::max(1.0, mean(win));
        if (f.t - t0 >= 2500 && cv < 0.04 && win.size() >= 20) { base = mean(win); si = 1; tPress = f.t; }
      }
    } else if (si == 1) {
      double el = f.t - tPress;
      if (el >= 3000) {
        Vec last;
        for (size_t k = i >= 12 ? i - 12 : 0; k <= i; k++) last.push_back(fr[k].r);
        dev = mean(last) / base - 1;
        if (std::fabs(dev) >= 0.03) { si = 2; tCue = f.t; hi = f.t; onset = false; lowRun = 0; }
        else if (el > 9000) { out.why = "no press seen"; return out; }
      }
    } else {
      if (!on) {
        if (offT == 0) offT = f.t;
        if (f.t - offT > 1500) { offT = 0; si = 0; t0 = f.t; sm.clear(); onset = false; if (++restarts >= 3) { out.why = "finger kept lifting"; return out; } continue; }
      } else offT = 0;
      double u = (rs / base - 1) / dev;
      if (!onset) {
        if (u >= 0.95) hi = f.t;
        if (u < 0.85 && f.t - hi < 1500) { onset = true; tOn = hi; }
        else if (f.t - tCue > 9000) { out.why = "release not seen"; return out; }
      } else {
        if (u <= 0.1) {
          if (++lowRun == 1) lowT = f.t;
          if (lowRun >= 2) {
            Vec tt;
            for (size_t k = i >= 40 ? i - 40 : 0; k <= i; k++) tt.push_back(fr[k].t);
            Timing tm = timing(tt, fps_target);
            double dt = tm.hz > 0 ? 1000 / tm.hz : 70;
            out.ok = true; out.seconds = (lowT - tOn) / 1000; out.unc = (2 * dt / 1000 + 0.1) * tier_unc;
            out.press_depth = std::fabs(dev * 100); out.fps = tm.hz; out.sqi = clamp(tm.q, 0, 1);
            return out;
          }
        } else lowRun = 0;
        if (f.t - tOn > 8000) { out.why = "signal did not return"; return out; }
      }
    }
  }
  out.why = "incomplete";
  return out;
}

// ---------------- pupil light reflex: timing analysis over per-frame pupil diameters ----------------
// Segmentation (finding the pupil in each camera frame) runs on the phone. The server re-analyses the resulting series.
struct PFrame { double t, d, lum; bool ok; };
struct Pupil { bool valid = false; std::string why; double latency = 0, constr = 0, base = 0, sqi = 0, unc = 0, fps = 0, flash_at = 0; };

inline Pupil analyse_pupil(const std::vector<PFrame>& fr, double t_cmd, double fps_target) {
  Pupil out;
  if (fr.size() < 20) { out.why = "too few frames"; return out; }
  Vec dts;
  for (size_t i = 1; i < fr.size(); i++) dts.push_back(fr[i].t - fr[i - 1].t);
  double md = median(dts);
  if (!(md > 0)) { out.why = "bad timing"; return out; }
  double fps = 1000 / md;
  out.fps = fps;
  Vec pre;
  for (auto& f : fr) if (f.t < t_cmd - 30 && f.t >= t_cmd - 1500) pre.push_back(f.lum);
  if (pre.size() < 8) { out.why = "no baseline"; return out; }
  double bl = median(pre), t_flash = -1;
  bool seen = false;
  for (auto& f : fr) {
    if (f.t < t_cmd - 30) continue;
    if (f.lum > bl * 1.15 + 3) { t_flash = f.t; seen = true; break; }
  }
  if (!seen) { out.why = "flash not seen"; return out; }
  out.flash_at = t_flash;
  Vec bw;
  for (auto& f : fr) if (f.ok && f.t >= t_flash - 1200 && f.t < t_flash - 30) bw.push_back(f.d);
  if (double(bw.size()) < fps * 1.17 * 0.6) { out.why = "pupil not visible before the flash"; return out; }
  double d0 = median(bw), sb = stdev(bw);
  out.base = d0;
  double stab = clamp(1 - (sb / d0 - 0.02) / 0.06, 0, 1);
  if (sb / d0 > 0.08) { out.why = "eye moved before the flash"; return out; }
  std::vector<PFrame> okp;
  for (auto& f : fr) if (f.ok && f.t >= t_flash && f.t <= t_flash + 2000) okp.push_back(f);
  if (double(okp.size()) < fps * 2 * 0.5) { out.why = "pupil lost after the flash"; return out; }
  struct S { double t, d; };
  std::vector<S> sm;
  for (size_t i = 0; i < okp.size(); i++) {
    double a = okp[i > 0 ? i - 1 : 0].d, c = okp[std::min(okp.size() - 1, i + 1)].d;
    sm.push_back({okp[i].t, median({a, okp[i].d, c})});
  }
  double th = std::max(2.5 * sb, 0.04 * d0);
  long cross = -1;
  for (size_t i = 0; i + 2 < sm.size(); i++)
    if (sm[i].d <= d0 - th && sm[i + 1].d <= d0 - th && sm[i + 2].d <= d0 - th) { cross = long(i); break; }
  double mn = 1e300;
  for (auto& s : sm) mn = std::min(mn, s.d);
  out.constr = (d0 - mn) / d0;
  if (out.constr < 0.08) { out.why = "no constriction seen"; return out; }
  if (cross < 0) { out.why = "no clear constriction"; return out; }
  double tc;
  if (cross == 0) tc = sm[0].t;
  else {
    const S& a = sm[size_t(cross) - 1];
    const S& b = sm[size_t(cross)];
    tc = a.t + (b.t - a.t) * clamp((a.d - (d0 - th)) / std::max(1e-9, a.d - b.d), 0, 1);
  }
  out.latency = std::max(0.0, tc - t_flash);
  double rq = clamp(fps / (fps_target * 0.8), 0, 1), vq = clamp(double(okp.size()) / (fps * 2), 0, 1);
  out.sqi = clamp(0.35 * stab + 0.3 * vq + 0.35 * rq, 0, 1);
  double gap = cross > 0 ? sm[size_t(cross)].t - sm[size_t(cross) - 1].t : 1000 / fps;
  out.unc = std::max(1000 / fps, gap) + 10;
  out.valid = out.sqi >= 0.6;
  if (!out.valid) out.why = "signal quality too low";
  return out;
}

}  // namespace kp::dsp
