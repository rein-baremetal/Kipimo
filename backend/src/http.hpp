// Kipimo backend: small HTTP/1.1 server on raw POSIX sockets. Thread pool, keep-alive, hard limits.
// Terminate TLS in front of it (Caddy, nginx, a cloud load balancer). It does not speak TLS itself.
#pragma once
#include <arpa/inet.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#include <atomic>
#include <cerrno>
#include <condition_variable>
#include <cstring>
#include <deque>
#include <functional>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace kp {

struct Request {
  std::string method, path, raw_query, body, ip;
  std::map<std::string, std::string> headers;  // lower-case names
  std::map<std::string, std::string> query;
  std::string header(const std::string& k) const {
    auto it = headers.find(k);
    return it == headers.end() ? std::string() : it->second;
  }
};

struct Response {
  int status = 200;
  std::string content_type = "application/json";
  std::string body;
  std::vector<std::pair<std::string, std::string>> headers;
};

inline const char* status_text(int s) {
  switch (s) {
    case 200: return "OK";
    case 201: return "Created";
    case 204: return "No Content";
    case 400: return "Bad Request";
    case 401: return "Unauthorized";
    case 403: return "Forbidden";
    case 404: return "Not Found";
    case 405: return "Method Not Allowed";
    case 408: return "Request Timeout";
    case 409: return "Conflict";
    case 411: return "Length Required";
    case 413: return "Payload Too Large";
    case 415: return "Unsupported Media Type";
    case 422: return "Unprocessable Entity";
    case 429: return "Too Many Requests";
    case 431: return "Request Header Fields Too Large";
    case 500: return "Internal Server Error";
    case 501: return "Not Implemented";
    case 503: return "Service Unavailable";
    default: return "Unknown";
  }
}

inline std::string url_decode(const std::string& s, bool plus_space) {
  std::string o;
  for (size_t i = 0; i < s.size(); i++) {
    if (s[i] == '%' && i + 2 < s.size() + 0 && std::isxdigit((unsigned char)s[i + 1]) && std::isxdigit((unsigned char)s[i + 2])) {
      o.push_back(char(std::stoi(s.substr(i + 1, 2), nullptr, 16)));
      i += 2;
    } else if (plus_space && s[i] == '+') o.push_back(' ');
    else o.push_back(s[i]);
  }
  return o;
}

class HttpServer {
 public:
  struct Config {
    std::string host = "127.0.0.1";
    int port = 8080;
    int workers = 8;
    int max_conns = 512;
    size_t max_header = 16 * 1024;
    size_t max_body = 2 * 1024 * 1024;
    int io_timeout_s = 10;
    int idle_timeout_s = 15;
    int max_keepalive_requests = 200;
    bool trust_proxy = false;
  };
  using Handler = std::function<void(const Request&, Response&)>;

  HttpServer(Config c, Handler h) : cfg_(std::move(c)), handler_(std::move(h)) {}
  ~HttpServer() { stop(); }

  // Binds and starts threads. Returns the bound port (useful when port 0 is requested). Throws on failure.
  int start() {
    bool v6 = cfg_.host.find(':') != std::string::npos;
    lfd_ = ::socket(v6 ? AF_INET6 : AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (lfd_ < 0) throw std::runtime_error("socket: " + std::string(std::strerror(errno)));
    int one = 1;
    ::setsockopt(lfd_, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    int bound_port = cfg_.port;
    if (v6) {
      int off = 0;
      ::setsockopt(lfd_, IPPROTO_IPV6, IPV6_V6ONLY, &off, sizeof off);
      sockaddr_in6 a{};
      a.sin6_family = AF_INET6;
      a.sin6_port = htons(uint16_t(cfg_.port));
      if (::inet_pton(AF_INET6, cfg_.host.c_str(), &a.sin6_addr) != 1) throw std::runtime_error("bad host " + cfg_.host);
      if (::bind(lfd_, reinterpret_cast<sockaddr*>(&a), sizeof a) != 0) throw std::runtime_error("bind: " + std::string(std::strerror(errno)));
      socklen_t l = sizeof a;
      ::getsockname(lfd_, reinterpret_cast<sockaddr*>(&a), &l);
      bound_port = ntohs(a.sin6_port);
    } else {
      sockaddr_in a{};
      a.sin_family = AF_INET;
      a.sin_port = htons(uint16_t(cfg_.port));
      if (::inet_pton(AF_INET, cfg_.host.c_str(), &a.sin_addr) != 1) throw std::runtime_error("bad host " + cfg_.host);
      if (::bind(lfd_, reinterpret_cast<sockaddr*>(&a), sizeof a) != 0) throw std::runtime_error("bind: " + std::string(std::strerror(errno)));
      socklen_t l = sizeof a;
      ::getsockname(lfd_, reinterpret_cast<sockaddr*>(&a), &l);
      bound_port = ntohs(a.sin_port);
    }
    if (::listen(lfd_, 256) != 0) throw std::runtime_error("listen: " + std::string(std::strerror(errno)));
    running_ = true;
    for (int i = 0; i < cfg_.workers; i++) pool_.emplace_back([this] { worker(); });
    acceptor_ = std::thread([this] { accept_loop(); });
    return bound_port;
  }

  void stop() {
    bool was = running_.exchange(false);
    if (!was) return;
    cv_.notify_all();
    if (acceptor_.joinable()) acceptor_.join();
    for (auto& t : pool_) if (t.joinable()) t.join();
    pool_.clear();
    if (lfd_ >= 0) { ::close(lfd_); lfd_ = -1; }
    for (int fd : queue_) ::close(fd);
    queue_.clear();
  }

  size_t active() const { return active_.load(); }
  uint64_t served() const { return served_.load(); }

 private:
  Config cfg_;
  Handler handler_;
  int lfd_ = -1;
  std::atomic<bool> running_{false};
  std::atomic<size_t> active_{0};
  std::atomic<uint64_t> served_{0};
  std::thread acceptor_;
  std::vector<std::thread> pool_;
  std::mutex mu_;
  std::condition_variable cv_;
  std::deque<int> queue_;

  void accept_loop() {
    while (running_) {
      pollfd p{lfd_, POLLIN, 0};
      int r = ::poll(&p, 1, 250);
      if (r <= 0) continue;
      sockaddr_storage ss{};
      socklen_t sl = sizeof ss;
      int fd = ::accept4(lfd_, reinterpret_cast<sockaddr*>(&ss), &sl, SOCK_CLOEXEC);
      if (fd < 0) continue;
      if (active_.load() >= size_t(cfg_.max_conns)) {
        static const char busy[] = "HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
        ssize_t w = ::send(fd, busy, sizeof busy - 1, MSG_NOSIGNAL);
        (void)w;
        ::close(fd);
        continue;
      }
      active_++;
      {
        std::lock_guard<std::mutex> l(mu_);
        queue_.push_back(fd);
      }
      cv_.notify_one();
    }
  }

  void worker() {
    while (true) {
      int fd = -1;
      {
        std::unique_lock<std::mutex> l(mu_);
        cv_.wait(l, [&] { return !queue_.empty() || !running_; });
        if (queue_.empty()) return;
        fd = queue_.front();
        queue_.pop_front();
      }
      try { serve(fd); } catch (...) {}
      ::close(fd);
      active_--;
    }
  }

  static std::string peer_ip(int fd) {
    sockaddr_storage ss{};
    socklen_t sl = sizeof ss;
    if (::getpeername(fd, reinterpret_cast<sockaddr*>(&ss), &sl) != 0) return "?";
    char b[INET6_ADDRSTRLEN] = {0};
    if (ss.ss_family == AF_INET) ::inet_ntop(AF_INET, &reinterpret_cast<sockaddr_in*>(&ss)->sin_addr, b, sizeof b);
    else ::inet_ntop(AF_INET6, &reinterpret_cast<sockaddr_in6*>(&ss)->sin6_addr, b, sizeof b);
    std::string s = b;
    if (s.rfind("::ffff:", 0) == 0) s = s.substr(7);
    return s;
  }

  static bool send_all(int fd, const std::string& s) {
    size_t d = 0;
    while (d < s.size()) {
      ssize_t w = ::send(fd, s.data() + d, s.size() - d, MSG_NOSIGNAL);
      if (w < 0) { if (errno == EINTR) continue; return false; }
      d += size_t(w);
    }
    return true;
  }

  void write_response(int fd, const Response& r, bool keep, bool head) {
    std::string o = "HTTP/1.1 " + std::to_string(r.status) + " " + status_text(r.status) + "\r\n";
    o += "Content-Type: " + r.content_type + "\r\n";
    o += "Content-Length: " + std::to_string(r.body.size()) + "\r\n";
    o += keep ? "Connection: keep-alive\r\n" : "Connection: close\r\n";
    o += "X-Content-Type-Options: nosniff\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n";
    for (auto& h : r.headers) o += h.first + ": " + h.second + "\r\n";
    o += "\r\n";
    if (!head) o += r.body;
    send_all(fd, o);
  }

  static void error(Response& r, int code, const std::string& msg) {
    r.status = code;
    r.content_type = "application/json";
    r.body = "{\"error\":\"" + msg + "\"}";
  }

  void serve(int fd) {
    timeval tv{cfg_.io_timeout_s, 0};
    ::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
    ::setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);
    int one = 1;
    ::setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
    std::string ip = peer_ip(fd);
    std::string buf;
    char tmp[8192];
    for (int n = 0; n < cfg_.max_keepalive_requests && running_; n++) {
      // wait for first byte of next request with the idle timeout
      if (buf.empty()) {
        pollfd p{fd, POLLIN, 0};
        int pr = ::poll(&p, 1, cfg_.idle_timeout_s * 1000);
        if (pr <= 0) return;
      }
      size_t hend;
      while ((hend = buf.find("\r\n\r\n")) == std::string::npos) {
        if (buf.size() > cfg_.max_header) { Response r; error(r, 431, "headers too large"); write_response(fd, r, false, false); return; }
        ssize_t g = ::recv(fd, tmp, sizeof tmp, 0);
        if (g == 0) return;
        if (g < 0) {
          if (errno == EINTR) continue;
          if (!buf.empty() && (errno == EAGAIN || errno == EWOULDBLOCK)) { Response r; error(r, 408, "timeout"); write_response(fd, r, false, false); }
          return;
        }
        buf.append(tmp, size_t(g));
      }
      if (hend > cfg_.max_header) { Response r; error(r, 431, "headers too large"); write_response(fd, r, false, false); return; }
      std::string head = buf.substr(0, hend);
      buf.erase(0, hend + 4);

      Request req;
      req.ip = ip;
      Response res;
      bool keep = true;
      bool ok = parse_head(head, req);
      if (!ok) { error(res, 400, "malformed request"); write_response(fd, res, false, false); return; }
      if (req.headers.count("transfer-encoding")) { error(res, 501, "chunked bodies are not supported"); write_response(fd, res, false, false); return; }
      std::string conn = req.header("connection");
      for (auto& c : conn) c = char(std::tolower((unsigned char)c));
      if (conn == "close") keep = false;
      size_t clen = 0;
      if (req.headers.count("content-length")) {
        const std::string& cl = req.headers["content-length"];
        if (cl.empty() || cl.size() > 10 || cl.find_first_not_of("0123456789") != std::string::npos) { error(res, 400, "bad content-length"); write_response(fd, res, false, false); return; }
        clen = std::stoull(cl);
        if (clen > cfg_.max_body) { error(res, 413, "body too large"); write_response(fd, res, false, false); return; }
      } else if (req.method == "POST" || req.method == "PUT" || req.method == "PATCH") {
        error(res, 411, "content-length required"); write_response(fd, res, false, false); return;
      }
      while (buf.size() < clen) {
        ssize_t g = ::recv(fd, tmp, sizeof tmp, 0);
        if (g == 0) return;
        if (g < 0) { if (errno == EINTR) continue; return; }
        buf.append(tmp, size_t(g));
      }
      req.body = buf.substr(0, clen);
      buf.erase(0, clen);
      if (cfg_.trust_proxy) {
        std::string xff = req.header("x-forwarded-for");
        if (!xff.empty()) {
          size_t c = xff.rfind(',');
          std::string last = c == std::string::npos ? xff : xff.substr(c + 1);
          size_t a = last.find_first_not_of(" \t"), b = last.find_last_not_of(" \t");
          if (a != std::string::npos) req.ip = last.substr(a, b - a + 1);
        }
      }
      try {
        handler_(req, res);
      } catch (const std::exception& e) {
        std::fprintf(stderr, "handler exception: %s\n", e.what());
        res = Response();
        error(res, 500, "internal error");
      } catch (...) {
        res = Response();
        error(res, 500, "internal error");
      }
      served_++;
      write_response(fd, res, keep, req.method == "HEAD");
      if (!keep) return;
    }
  }

  static bool parse_head(const std::string& head, Request& r) {
    size_t le = head.find("\r\n");
    std::string line = le == std::string::npos ? head : head.substr(0, le);
    size_t s1 = line.find(' '), s2 = line.rfind(' ');
    if (s1 == std::string::npos || s2 == s1) return false;
    r.method = line.substr(0, s1);
    std::string target = line.substr(s1 + 1, s2 - s1 - 1);
    std::string ver = line.substr(s2 + 1);
    if (ver != "HTTP/1.1" && ver != "HTTP/1.0") return false;
    if (r.method.empty() || target.empty() || target[0] != '/') return false;
    for (char c : r.method) if (!std::isupper((unsigned char)c)) return false;
    size_t q = target.find('?');
    r.path = url_decode(target.substr(0, q), false);
    if (r.path.find("..") != std::string::npos || r.path.find('\0') != std::string::npos) return false;
    if (q != std::string::npos) {
      r.raw_query = target.substr(q + 1);
      size_t i = 0;
      while (i <= r.raw_query.size()) {
        size_t amp = r.raw_query.find('&', i);
        std::string kv = r.raw_query.substr(i, amp == std::string::npos ? std::string::npos : amp - i);
        if (!kv.empty()) {
          size_t eq = kv.find('=');
          std::string k = url_decode(kv.substr(0, eq), true);
          std::string v = eq == std::string::npos ? "" : url_decode(kv.substr(eq + 1), true);
          r.query[k] = v;
        }
        if (amp == std::string::npos) break;
        i = amp + 1;
      }
    }
    size_t pos = le == std::string::npos ? head.size() : le + 2;
    int count = 0;
    while (pos < head.size()) {
      size_t e = head.find("\r\n", pos);
      std::string h = head.substr(pos, e == std::string::npos ? std::string::npos : e - pos);
      pos = e == std::string::npos ? head.size() : e + 2;
      if (h.empty()) continue;
      size_t c = h.find(':');
      if (c == std::string::npos || c == 0) return false;
      if (++count > 64) return false;
      std::string k = h.substr(0, c);
      for (auto& ch : k) ch = char(std::tolower((unsigned char)ch));
      if (k.find_first_of(" \t") != std::string::npos) return false;
      size_t a = h.find_first_not_of(" \t", c + 1);
      std::string v = a == std::string::npos ? "" : h.substr(a);
      while (!v.empty() && (v.back() == ' ' || v.back() == '\t')) v.pop_back();
      if (r.headers.count(k) && (k == "content-length" || k == "host")) return false;  // smuggling guard
      r.headers[k] = v;
    }
    return true;
  }
};

}  // namespace kp
