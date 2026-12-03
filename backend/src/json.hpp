// Kipimo backend: minimal strict JSON (RFC 8259) value, parser and writer.
#pragma once
#include <cerrno>
#include <cmath>
#include <cstdlib>
#include <cstdint>
#include <cstdio>
#include <map>
#include <memory>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

namespace kp {

struct JsonError : std::runtime_error {
  using std::runtime_error::runtime_error;
};

class Json {
 public:
  enum Type { Null, Bool, Num, Str, Arr, Obj };
  using Array = std::vector<Json>;
  using Object = std::vector<std::pair<std::string, Json>>;  // insertion order, duplicates rejected at parse

  Json() = default;
  Json(std::nullptr_t) {}
  Json(bool b) : t_(Bool), b_(b) {}
  Json(int v) : t_(Num), n_(v) {}
  Json(int64_t v) : t_(Num), n_(double(v)) {}
  Json(uint64_t v) : t_(Num), n_(double(v)) {}
  Json(double v) : t_(Num), n_(v) {}
  Json(const char* s) : t_(Str), s_(s) {}
  Json(std::string s) : t_(Str), s_(std::move(s)) {}
  static Json array() { Json j; j.t_ = Arr; return j; }
  static Json object() { Json j; j.t_ = Obj; return j; }

  Type type() const { return t_; }
  bool is_null() const { return t_ == Null; }
  bool is_bool() const { return t_ == Bool; }
  bool is_num() const { return t_ == Num; }
  bool is_str() const { return t_ == Str; }
  bool is_arr() const { return t_ == Arr; }
  bool is_obj() const { return t_ == Obj; }

  bool as_bool(bool d = false) const { return t_ == Bool ? b_ : d; }
  double as_num(double d = 0) const { return t_ == Num ? n_ : d; }
  int64_t as_int(int64_t d = 0) const { return t_ == Num ? int64_t(n_) : d; }
  const std::string& as_str() const { static const std::string e; return t_ == Str ? s_ : e; }
  const Array& arr() const { static const Array e; return t_ == Arr ? a_ : e; }
  const Object& obj() const { static const Object e; return t_ == Obj ? o_ : e; }

  const Json* find(const std::string& k) const {
    if (t_ != Obj) return nullptr;
    for (auto& kv : o_) if (kv.first == k) return &kv.second;
    return nullptr;
  }
  std::string str(const std::string& k, const std::string& d = "") const {
    auto* v = find(k); return v && v->is_str() ? v->s_ : d;
  }
  double num(const std::string& k, double d = 0) const { auto* v = find(k); return v && v->is_num() ? v->n_ : d; }
  int64_t integer(const std::string& k, int64_t d = 0) const { auto* v = find(k); return v && v->is_num() ? int64_t(v->n_) : d; }
  bool boolean(const std::string& k, bool d = false) const { auto* v = find(k); return v && v->is_bool() ? v->b_ : d; }

  Json& set(const std::string& k, Json v) {
    if (t_ != Obj) { t_ = Obj; o_.clear(); }
    for (auto& kv : o_) if (kv.first == k) { kv.second = std::move(v); return kv.second; }
    o_.emplace_back(k, std::move(v));
    return o_.back().second;
  }
  Json& push(Json v) {
    if (t_ != Arr) { t_ = Arr; a_.clear(); }
    a_.push_back(std::move(v));
    return a_.back();
  }

  std::string dump() const { std::string o; write(o); return o; }

  static Json parse(const std::string& s, size_t max_depth = 48) {
    Parser p{s, 0, max_depth};
    p.ws();
    Json v = p.value(0);
    p.ws();
    if (p.i != s.size()) throw JsonError("trailing data");
    return v;
  }

  static void escape(const std::string& s, std::string& o) {
    o.push_back('"');
    for (unsigned char c : s) {
      switch (c) {
        case '"': o += "\\\""; break;
        case '\\': o += "\\\\"; break;
        case '\n': o += "\\n"; break;
        case '\r': o += "\\r"; break;
        case '\t': o += "\\t"; break;
        case '\b': o += "\\b"; break;
        case '\f': o += "\\f"; break;
        default:
          if (c < 0x20) { char b[8]; std::snprintf(b, sizeof b, "\\u%04x", c); o += b; }
          else o.push_back(char(c));
      }
    }
    o.push_back('"');
  }

 private:
  Type t_ = Null;
  bool b_ = false;
  double n_ = 0;
  std::string s_;
  Array a_;
  Object o_;

  void write(std::string& o) const {
    switch (t_) {
      case Null: o += "null"; break;
      case Bool: o += b_ ? "true" : "false"; break;
      case Num: {
        if (!std::isfinite(n_)) { o += "null"; break; }
        if (n_ == std::floor(n_) && std::fabs(n_) < 9e15) { char b[32]; std::snprintf(b, sizeof b, "%lld", (long long)n_); o += b; }
        else { char b[40]; std::snprintf(b, sizeof b, "%.10g", n_); o += b; }
        break;
      }
      case Str: escape(s_, o); break;
      case Arr: {
        o.push_back('[');
        bool f = true;
        for (auto& v : a_) { if (!f) o.push_back(','); f = false; v.write(o); }
        o.push_back(']');
        break;
      }
      case Obj: {
        o.push_back('{');
        bool f = true;
        for (auto& kv : o_) { if (!f) o.push_back(','); f = false; escape(kv.first, o); o.push_back(':'); kv.second.write(o); }
        o.push_back('}');
        break;
      }
    }
  }

  struct Parser {
    const std::string& s;
    size_t i;
    size_t max_depth;
    void ws() { while (i < s.size() && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++; }
    [[noreturn]] void fail(const char* m) { throw JsonError(std::string(m) + " at " + std::to_string(i)); }
    Json value(size_t depth) {
      if (depth > max_depth) fail("too deep");
      if (i >= s.size()) fail("unexpected end");
      char c = s[i];
      if (c == '{') return object(depth);
      if (c == '[') return array_(depth);
      if (c == '"') return Json(string());
      if (c == 't') { lit("true"); return Json(true); }
      if (c == 'f') { lit("false"); return Json(false); }
      if (c == 'n') { lit("null"); return Json(); }
      return number();
    }
    void lit(const char* w) {
      size_t n = std::char_traits<char>::length(w);
      if (s.compare(i, n, w) != 0) fail("bad literal");
      i += n;
    }
    Json number() {
      size_t st = i;
      if (i < s.size() && s[i] == '-') i++;
      if (i >= s.size()) fail("bad number");
      if (s[i] == '0') i++;
      else if (s[i] >= '1' && s[i] <= '9') while (i < s.size() && s[i] >= '0' && s[i] <= '9') i++;
      else fail("bad number");
      if (i < s.size() && s[i] == '.') {
        i++;
        size_t d = i;
        while (i < s.size() && s[i] >= '0' && s[i] <= '9') i++;
        if (d == i) fail("bad fraction");
      }
      if (i < s.size() && (s[i] == 'e' || s[i] == 'E')) {
        i++;
        if (i < s.size() && (s[i] == '+' || s[i] == '-')) i++;
        size_t d = i;
        while (i < s.size() && s[i] >= '0' && s[i] <= '9') i++;
        if (d == i) fail("bad exponent");
      }
      std::string lit_ = s.substr(st, i - st);
      errno = 0;
      char* end = nullptr;
      double v = std::strtod(lit_.c_str(), &end);
      if (end != lit_.c_str() + lit_.size() || !std::isfinite(v)) fail("number out of range");
      return Json(v);
    }
    static void utf8(uint32_t cp, std::string& o) {
      if (cp < 0x80) o.push_back(char(cp));
      else if (cp < 0x800) { o.push_back(char(0xC0 | (cp >> 6))); o.push_back(char(0x80 | (cp & 63))); }
      else if (cp < 0x10000) { o.push_back(char(0xE0 | (cp >> 12))); o.push_back(char(0x80 | ((cp >> 6) & 63))); o.push_back(char(0x80 | (cp & 63))); }
      else { o.push_back(char(0xF0 | (cp >> 18))); o.push_back(char(0x80 | ((cp >> 12) & 63))); o.push_back(char(0x80 | ((cp >> 6) & 63))); o.push_back(char(0x80 | (cp & 63))); }
    }
    uint32_t hex4() {
      if (i + 4 > s.size()) fail("bad escape");
      uint32_t v = 0;
      for (int k = 0; k < 4; k++) {
        char c = s[i++];
        v <<= 4;
        if (c >= '0' && c <= '9') v |= uint32_t(c - '0');
        else if (c >= 'a' && c <= 'f') v |= uint32_t(c - 'a' + 10);
        else if (c >= 'A' && c <= 'F') v |= uint32_t(c - 'A' + 10);
        else fail("bad hex");
      }
      return v;
    }
    std::string string() {
      i++;  // opening quote
      std::string o;
      while (true) {
        if (i >= s.size()) fail("unterminated string");
        unsigned char c = (unsigned char)s[i++];
        if (c == '"') break;
        if (c < 0x20) fail("control char in string");
        if (c != '\\') { o.push_back(char(c)); continue; }
        if (i >= s.size()) fail("bad escape");
        char e = s[i++];
        switch (e) {
          case '"': o.push_back('"'); break;
          case '\\': o.push_back('\\'); break;
          case '/': o.push_back('/'); break;
          case 'b': o.push_back('\b'); break;
          case 'f': o.push_back('\f'); break;
          case 'n': o.push_back('\n'); break;
          case 'r': o.push_back('\r'); break;
          case 't': o.push_back('\t'); break;
          case 'u': {
            uint32_t cp = hex4();
            if (cp >= 0xD800 && cp <= 0xDBFF) {
              if (i + 6 <= s.size() && s[i] == '\\' && s[i + 1] == 'u') {
                i += 2;
                uint32_t lo = hex4();
                if (lo < 0xDC00 || lo > 0xDFFF) fail("bad surrogate");
                cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
              } else fail("lone surrogate");
            } else if (cp >= 0xDC00 && cp <= 0xDFFF) fail("lone surrogate");
            utf8(cp, o);
            break;
          }
          default: fail("bad escape");
        }
      }
      return o;
    }
    Json array_(size_t depth) {
      i++;
      Json a = Json::array();
      ws();
      if (i < s.size() && s[i] == ']') { i++; return a; }
      while (true) {
        ws();
        a.push(value(depth + 1));
        ws();
        if (i >= s.size()) fail("unterminated array");
        if (s[i] == ',') { i++; continue; }
        if (s[i] == ']') { i++; break; }
        fail("expected , or ]");
      }
      return a;
    }
    Json object(size_t depth) {
      i++;
      Json o = Json::object();
      ws();
      if (i < s.size() && s[i] == '}') { i++; return o; }
      while (true) {
        ws();
        if (i >= s.size() || s[i] != '"') fail("expected key");
        std::string k = string();
        if (o.find(k)) fail("duplicate key");
        ws();
        if (i >= s.size() || s[i] != ':') fail("expected :");
        i++;
        ws();
        o.set(k, value(depth + 1));
        ws();
        if (i >= s.size()) fail("unterminated object");
        if (s[i] == ',') { i++; continue; }
        if (s[i] == '}') { i++; break; }
        fail("expected , or }");
      }
      return o;
    }
  };
};

}  // namespace kp
