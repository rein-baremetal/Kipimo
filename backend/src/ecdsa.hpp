// ECDSA P-256 verification (FIPS 186-4) in plain C++. Used to check signed clinic config bundles. Verification only: the private key
// never ships. Variable-time arithmetic is acceptable here because verification handles only public data.
#pragma once
#include <array>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#include "crypto.hpp"

namespace kp::ec {

struct U256 {
  uint32_t w[8] = {0};  // little-endian words
  bool operator==(const U256& o) const { return std::memcmp(w, o.w, sizeof w) == 0; }
  bool is_zero() const { for (uint32_t x : w) if (x) return false; return true; }
  bool bit(int i) const { return (w[i >> 5] >> (i & 31)) & 1u; }
};

inline U256 from_be(const uint8_t* p) {
  U256 r;
  for (int i = 0; i < 8; i++) r.w[7 - i] = (uint32_t(p[i * 4]) << 24) | (uint32_t(p[i * 4 + 1]) << 16) | (uint32_t(p[i * 4 + 2]) << 8) | p[i * 4 + 3];
  return r;
}
inline U256 from_hex(const char* h) {
  uint8_t b[32];
  for (int i = 0; i < 32; i++) { auto v = [](char c) { return c <= '9' ? c - '0' : (c | 32) - 'a' + 10; }; b[i] = uint8_t(v(h[i * 2]) * 16 + v(h[i * 2 + 1])); }
  return from_be(b);
}
inline int cmp(const U256& a, const U256& b) { for (int i = 7; i >= 0; i--) { if (a.w[i] != b.w[i]) return a.w[i] < b.w[i] ? -1 : 1; } return 0; }
inline uint32_t add_raw(U256& r, const U256& a, const U256& b) { uint64_t c = 0; for (int i = 0; i < 8; i++) { c += uint64_t(a.w[i]) + b.w[i]; r.w[i] = uint32_t(c); c >>= 32; } return uint32_t(c); }
inline uint32_t sub_raw(U256& r, const U256& a, const U256& b) { int64_t br = 0; for (int i = 0; i < 8; i++) { int64_t d = int64_t(a.w[i]) - b.w[i] - br; br = d < 0; r.w[i] = uint32_t(d); } return uint32_t(br); }

inline U256 add_mod(const U256& a, const U256& b, const U256& m) { U256 r; uint32_t c = add_raw(r, a, b); if (c || cmp(r, m) >= 0) sub_raw(r, r, m); return r; }
inline U256 sub_mod(const U256& a, const U256& b, const U256& m) { U256 r; if (sub_raw(r, a, b)) add_raw(r, r, m); return r; }
inline U256 mul_mod(const U256& a, const U256& b, const U256& m) {
  U256 r;
  for (int i = 255; i >= 0; i--) { r = add_mod(r, r, m); if (b.bit(i)) r = add_mod(r, a, m); }
  return r;
}
inline U256 pow_mod(const U256& a, const U256& e, const U256& m) {
  U256 r; r.w[0] = 1;
  for (int i = 255; i >= 0; i--) { r = mul_mod(r, r, m); if (e.bit(i)) r = mul_mod(r, a, m); }
  return r;
}
inline U256 inv_mod(const U256& a, const U256& m) { U256 two; two.w[0] = 2; U256 e; sub_raw(e, m, two); return pow_mod(a, e, m); }

struct Curve {
  U256 p, n, b, gx, gy;
  Curve() {
    p = from_hex("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff");
    n = from_hex("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551");
    b = from_hex("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b");
    gx = from_hex("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296");
    gy = from_hex("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5");
  }
};
inline const Curve& curve() { static const Curve c; return c; }

struct Pt { U256 x, y, z; bool inf = true; };  // Jacobian

inline Pt jdouble(const Pt& P) {
  const U256& p = curve().p;
  if (P.inf || P.y.is_zero()) return Pt();
  U256 yy = mul_mod(P.y, P.y, p), zz = mul_mod(P.z, P.z, p);
  U256 s = mul_mod(P.x, yy, p); s = add_mod(s, s, p); s = add_mod(s, s, p);          // 4*x*y^2
  U256 xm = sub_mod(P.x, zz, p), xp = add_mod(P.x, zz, p);
  U256 m = mul_mod(xm, xp, p); m = add_mod(add_mod(m, m, p), m, p);                  // 3*(x-z^2)*(x+z^2) because a = -3
  Pt R; R.inf = false;
  R.x = sub_mod(mul_mod(m, m, p), add_mod(s, s, p), p);
  U256 y4 = mul_mod(yy, yy, p); y4 = add_mod(y4, y4, p); y4 = add_mod(y4, y4, p); y4 = add_mod(y4, y4, p);   // 8*y^4
  R.y = sub_mod(mul_mod(m, sub_mod(s, R.x, p), p), y4, p);
  R.z = mul_mod(P.y, P.z, p); R.z = add_mod(R.z, R.z, p);
  return R;
}
inline Pt jadd(const Pt& P, const Pt& Q) {
  const U256& p = curve().p;
  if (P.inf) return Q;
  if (Q.inf) return P;
  U256 z1z1 = mul_mod(P.z, P.z, p), z2z2 = mul_mod(Q.z, Q.z, p);
  U256 u1 = mul_mod(P.x, z2z2, p), u2 = mul_mod(Q.x, z1z1, p);
  U256 s1 = mul_mod(P.y, mul_mod(Q.z, z2z2, p), p), s2 = mul_mod(Q.y, mul_mod(P.z, z1z1, p), p);
  if (u1 == u2) { if (s1 == s2) return jdouble(P); return Pt(); }
  U256 h = sub_mod(u2, u1, p), r = sub_mod(s2, s1, p);
  U256 hh = mul_mod(h, h, p), hhh = mul_mod(h, hh, p), v = mul_mod(u1, hh, p);
  Pt R; R.inf = false;
  R.x = sub_mod(sub_mod(mul_mod(r, r, p), hhh, p), add_mod(v, v, p), p);
  R.y = sub_mod(mul_mod(r, sub_mod(v, R.x, p), p), mul_mod(s1, hhh, p), p);
  R.z = mul_mod(mul_mod(P.z, Q.z, p), h, p);
  return R;
}
inline Pt affine_to_j(const U256& x, const U256& y) { Pt P; P.x = x; P.y = y; P.z.w[0] = 1; P.inf = false; return P; }
inline Pt smul(const U256& k, const Pt& P) { Pt R; for (int i = 255; i >= 0; i--) { R = jdouble(R); if (k.bit(i)) R = jadd(R, P); } return R; }

inline bool on_curve(const U256& x, const U256& y) {
  const U256& p = curve().p;
  U256 lhs = mul_mod(y, y, p), x3 = mul_mod(mul_mod(x, x, p), x, p);
  U256 three_x = add_mod(add_mod(x, x, p), x, p);
  U256 rhs = add_mod(sub_mod(x3, three_x, p), curve().b, p);
  return lhs == rhs && cmp(x, p) < 0 && cmp(y, p) < 0;
}

// pub: 65-byte uncompressed point (0x04 | X | Y). sig: 64 bytes r | s (IEEE P1363). Returns true only for a valid signature over msg.
inline bool verify(const uint8_t* pub, size_t publen, const uint8_t* msg, size_t msglen, const uint8_t* sig, size_t siglen) {
  if (publen != 65 || pub[0] != 4 || siglen != 64) return false;
  const Curve& C = curve();
  U256 qx = from_be(pub + 1), qy = from_be(pub + 33);
  if (!on_curve(qx, qy)) return false;
  U256 r = from_be(sig), s = from_be(sig + 32);
  if (r.is_zero() || s.is_zero() || cmp(r, C.n) >= 0 || cmp(s, C.n) >= 0) return false;
  auto h = sha256(msg, msglen);
  U256 e = from_be(h.data());
  if (cmp(e, C.n) >= 0) sub_raw(e, e, C.n);
  U256 w = inv_mod(s, C.n);
  U256 u1 = mul_mod(e, w, C.n), u2 = mul_mod(r, w, C.n);
  Pt R = jadd(smul(u1, affine_to_j(C.gx, C.gy)), smul(u2, affine_to_j(qx, qy)));
  if (R.inf) return false;
  U256 zi = inv_mod(R.z, C.p), zi2 = mul_mod(zi, zi, C.p);
  U256 x = mul_mod(R.x, zi2, C.p);
  if (cmp(x, C.n) >= 0) sub_raw(x, x, C.n);
  return x == r;
}

}  // namespace kp::ec
