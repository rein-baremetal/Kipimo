// Kipimo backend: self-contained crypto (SHA-256, HMAC, PBKDF2, base64url, CSPRNG). No third-party code.
#pragma once
#include <array>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>

namespace kp {

using Bytes = std::vector<uint8_t>;

struct Sha256 {
  uint32_t h[8];
  uint8_t buf[64];
  uint64_t total = 0;
  size_t fill = 0;
  Sha256() { reset(); }
  void reset() {
    static const uint32_t iv[8] = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
                                   0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19};
    std::memcpy(h, iv, sizeof h);
    total = 0;
    fill = 0;
  }
  static inline uint32_t rotr(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }
  void block(const uint8_t* p) {
    static const uint32_t K[64] = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2};
    uint32_t w[64];
    for (int i = 0; i < 16; i++)
      w[i] = (uint32_t(p[i * 4]) << 24) | (uint32_t(p[i * 4 + 1]) << 16) | (uint32_t(p[i * 4 + 2]) << 8) | p[i * 4 + 3];
    for (int i = 16; i < 64; i++) {
      uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
      uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
      w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
    for (int i = 0; i < 64; i++) {
      uint32_t S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
      uint32_t ch = (e & f) ^ (~e & g);
      uint32_t t1 = hh + S1 + ch + K[i] + w[i];
      uint32_t S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
      uint32_t mj = (a & b) ^ (a & c) ^ (b & c);
      uint32_t t2 = S0 + mj;
      hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
  }
  void update(const uint8_t* p, size_t n) {
    total += n;
    while (n) {
      size_t take = 64 - fill;
      if (take > n) take = n;
      std::memcpy(buf + fill, p, take);
      fill += take; p += take; n -= take;
      if (fill == 64) { block(buf); fill = 0; }
    }
  }
  std::array<uint8_t, 32> finish() {
    uint64_t bits = total * 8;
    uint8_t pad = 0x80;
    update(&pad, 1);
    uint8_t z = 0;
    while (fill != 56) update(&z, 1);
    uint8_t len[8];
    for (int i = 0; i < 8; i++) len[i] = uint8_t(bits >> (56 - 8 * i));
    update(len, 8);
    std::array<uint8_t, 32> out;
    for (int i = 0; i < 8; i++) {
      out[i * 4] = uint8_t(h[i] >> 24); out[i * 4 + 1] = uint8_t(h[i] >> 16);
      out[i * 4 + 2] = uint8_t(h[i] >> 8); out[i * 4 + 3] = uint8_t(h[i]);
    }
    return out;
  }
};

inline std::array<uint8_t, 32> sha256(const uint8_t* p, size_t n) {
  Sha256 s; s.update(p, n); return s.finish();
}
inline std::array<uint8_t, 32> sha256(const std::string& s) {
  return sha256(reinterpret_cast<const uint8_t*>(s.data()), s.size());
}

struct Hmac {
  uint8_t ipad[64], opad[64];
  Sha256 inner;
  Hmac(const uint8_t* key, size_t klen) {
    uint8_t k[64] = {0};
    if (klen > 64) { auto d = sha256(key, klen); std::memcpy(k, d.data(), 32); }
    else if (klen) std::memcpy(k, key, klen);
    for (int i = 0; i < 64; i++) { ipad[i] = k[i] ^ 0x36; opad[i] = k[i] ^ 0x5c; }
    inner.update(ipad, 64);
  }
  void update(const uint8_t* p, size_t n) { inner.update(p, n); }
  std::array<uint8_t, 32> finish() {
    auto ih = inner.finish();
    Sha256 o; o.update(opad, 64); o.update(ih.data(), 32);
    return o.finish();
  }
};

inline std::array<uint8_t, 32> hmac_sha256(const Bytes& key, const std::string& msg) {
  Hmac h(key.data(), key.size());
  h.update(reinterpret_cast<const uint8_t*>(msg.data()), msg.size());
  return h.finish();
}

// PBKDF2-HMAC-SHA256, one 32-byte block (dkLen = 32).
inline std::array<uint8_t, 32> pbkdf2_sha256(const std::string& pw, const Bytes& salt, uint32_t iters) {
  Hmac base(reinterpret_cast<const uint8_t*>(pw.data()), pw.size());
  Hmac h1 = base;
  h1.update(salt.data(), salt.size());
  const uint8_t one[4] = {0, 0, 0, 1};
  h1.update(one, 4);
  auto u = h1.finish();
  auto t = u;
  for (uint32_t i = 1; i < iters; i++) {
    Hmac h = base;
    h.update(u.data(), 32);
    u = h.finish();
    for (int j = 0; j < 32; j++) t[j] ^= u[j];
  }
  return t;
}

inline bool ct_equal(const uint8_t* a, const uint8_t* b, size_t n) {
  uint8_t d = 0;
  for (size_t i = 0; i < n; i++) d |= a[i] ^ b[i];
  return d == 0;
}
inline bool ct_equal(const std::string& a, const std::string& b) {
  if (a.size() != b.size()) return false;
  return ct_equal(reinterpret_cast<const uint8_t*>(a.data()), reinterpret_cast<const uint8_t*>(b.data()), a.size());
}

inline std::string hex(const uint8_t* p, size_t n) {
  static const char* d = "0123456789abcdef";
  std::string s;
  s.reserve(n * 2);
  for (size_t i = 0; i < n; i++) { s.push_back(d[p[i] >> 4]); s.push_back(d[p[i] & 15]); }
  return s;
}
inline bool unhex(const std::string& s, Bytes& out) {
  if (s.size() % 2) return false;
  out.clear();
  auto v = [](char c) -> int {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
  };
  for (size_t i = 0; i < s.size(); i += 2) {
    int a = v(s[i]), b = v(s[i + 1]);
    if (a < 0 || b < 0) return false;
    out.push_back(uint8_t(a * 16 + b));
  }
  return true;
}

inline std::string b64url(const uint8_t* p, size_t n) {
  static const char* t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
  std::string o;
  o.reserve((n + 2) / 3 * 4);
  size_t i = 0;
  for (; i + 2 < n; i += 3) {
    uint32_t v = (uint32_t(p[i]) << 16) | (uint32_t(p[i + 1]) << 8) | p[i + 2];
    o.push_back(t[v >> 18]); o.push_back(t[(v >> 12) & 63]); o.push_back(t[(v >> 6) & 63]); o.push_back(t[v & 63]);
  }
  if (i + 1 == n) {
    uint32_t v = uint32_t(p[i]) << 16;
    o.push_back(t[v >> 18]); o.push_back(t[(v >> 12) & 63]);
  } else if (i + 2 == n) {
    uint32_t v = (uint32_t(p[i]) << 16) | (uint32_t(p[i + 1]) << 8);
    o.push_back(t[v >> 18]); o.push_back(t[(v >> 12) & 63]); o.push_back(t[(v >> 6) & 63]);
  }
  return o;
}
inline std::string b64url(const std::string& s) { return b64url(reinterpret_cast<const uint8_t*>(s.data()), s.size()); }
inline bool unb64url(const std::string& s, Bytes& out) {
  out.clear();
  uint32_t acc = 0;
  int bits = 0;
  for (char c : s) {
    int v;
    if (c >= 'A' && c <= 'Z') v = c - 'A';
    else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
    else if (c >= '0' && c <= '9') v = c - '0' + 52;
    else if (c == '-') v = 62;
    else if (c == '_') v = 63;
    else return false;
    acc = (acc << 6) | uint32_t(v);
    bits += 6;
    if (bits >= 8) { bits -= 8; out.push_back(uint8_t(acc >> bits)); acc &= (1u << bits) - 1; }
  }
  return bits < 6;
}

inline void random_bytes(uint8_t* p, size_t n) {
  FILE* f = std::fopen("/dev/urandom", "rb");
  if (!f) throw std::runtime_error("cannot open /dev/urandom");
  size_t got = std::fread(p, 1, n, f);
  std::fclose(f);
  if (got != n) throw std::runtime_error("short read from /dev/urandom");
}
inline Bytes random_bytes(size_t n) { Bytes b(n); random_bytes(b.data(), n); return b; }

inline uint32_t crc32(const uint8_t* p, size_t n) {
  static const std::array<uint32_t, 256> table = [] {
    std::array<uint32_t, 256> t{};
    for (uint32_t i = 0; i < 256; i++) {
      uint32_t c = i;
      for (int k = 0; k < 8; k++) c = (c & 1) ? 0xEDB88320u ^ (c >> 1) : c >> 1;
      t[i] = c;
    }
    return t;
  }();
  uint32_t c = 0xFFFFFFFFu;
  for (size_t i = 0; i < n; i++) c = table[(c ^ p[i]) & 0xFF] ^ (c >> 8);
  return c ^ 0xFFFFFFFFu;
}

}  // namespace kp
