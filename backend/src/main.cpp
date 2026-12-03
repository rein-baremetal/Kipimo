// kipimod: the Kipimo sync and study server. C++17, POSIX only, zero third-party dependencies.
#include <signal.h>
#include <sys/stat.h>

#include <atomic>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <thread>

#include "api.hpp"

static std::atomic<bool> g_stop{false};
extern "C" void on_signal(int) { g_stop = true; }

static std::string env(const char* k, const std::string& d = "") {
  const char* v = std::getenv(k);
  return v && *v ? std::string(v) : d;
}

static void usage() {
  std::cout <<
      "kipimod " << "1.0.0" << "\n"
      "usage: kipimod [--host H] [--port P] [--data DIR] [--workers N] [--no-open-registration] [--trust-proxy] [--no-fsync] [--repair-journal]\n"
      "environment (flags win):\n"
      "  KIPIMO_HOST (127.0.0.1)  KIPIMO_PORT (8080)  KIPIMO_DATA (./data)  KIPIMO_WORKERS (8)\n"
      "  KIPIMO_ADMIN_TOKEN       enables GET /v1/study/export.csv and PUT /v1/admin/config for that bearer token\n"
      "  KIPIMO_CONFIG_PUBKEY     130 hex chars, the clinic config public key. Without it every config bundle counts as unsigned\n"
      "  KIPIMO_PBKDF2_ITERS      password hashing cost (default 600000)\n"
      "  KIPIMO_TRUST_PROXY=1     use the last X-Forwarded-For entry as the client address\n"
      "Terminate TLS in a reverse proxy. Do not expose this port directly to the internet.\n";
}

int main(int argc, char** argv) {
  std::string host = env("KIPIMO_HOST", "127.0.0.1"), data = env("KIPIMO_DATA", "./data");
  int port = std::atoi(env("KIPIMO_PORT", "8080").c_str());
  int workers = std::atoi(env("KIPIMO_WORKERS", "8").c_str());
  bool open_reg = env("KIPIMO_OPEN_REGISTRATION", "1") != "0";
  bool trust = env("KIPIMO_TRUST_PROXY", "0") == "1";
  bool fsync_each = env("KIPIMO_FSYNC", "1") != "0";
  bool repair = false;
  kp::ApiConfig ac;
  ac.admin_token = env("KIPIMO_ADMIN_TOKEN");
  ac.config_pubkey_hex = env("KIPIMO_CONFIG_PUBKEY");
  if (!env("KIPIMO_PBKDF2_ITERS").empty()) ac.pbkdf2_iters = uint32_t(std::strtoul(env("KIPIMO_PBKDF2_ITERS").c_str(), nullptr, 10));

  for (int i = 1; i < argc; i++) {
    std::string a = argv[i];
    auto next = [&]() -> std::string { if (i + 1 >= argc) { usage(); std::exit(2); } return argv[++i]; };
    if (a == "--host") host = next();
    else if (a == "--port") port = std::atoi(next().c_str());
    else if (a == "--data") data = next();
    else if (a == "--workers") workers = std::atoi(next().c_str());
    else if (a == "--no-open-registration") open_reg = false;
    else if (a == "--trust-proxy") trust = true;
    else if (a == "--no-fsync") fsync_each = false;
    else if (a == "--repair-journal") repair = true;
    else if (a == "-h" || a == "--help") { usage(); return 0; }
    else { std::cerr << "unknown flag " << a << "\n"; usage(); return 2; }
  }
  if (port < 0 || port > 65535 || workers < 1 || workers > 256) { std::cerr << "bad port or worker count\n"; return 2; }
  if (ac.pbkdf2_iters < 1000) { std::cerr << "KIPIMO_PBKDF2_ITERS too low\n"; return 2; }
  ac.open_registration = open_reg;
  if (!ac.admin_token.empty() && ac.admin_token.size() < 24) { std::cerr << "KIPIMO_ADMIN_TOKEN must be at least 24 characters\n"; return 2; }

  try {
    ::mkdir(data.c_str(), 0700);
    // Signing secret: generated once, kept in the data directory with owner-only permissions.
    std::string kf = data + "/secret.key";
    kp::Bytes secret;
    {
      FILE* f = std::fopen(kf.c_str(), "rb");
      if (f) {
        kp::Bytes b(64);
        size_t n = std::fread(b.data(), 1, b.size(), f);
        std::fclose(f);
        b.resize(n);
        if (n >= 32) secret = b;
      }
      if (secret.empty()) {
        secret = kp::random_bytes(32);
        int fd = ::open(kf.c_str(), O_WRONLY | O_CREAT | O_EXCL, 0600);
        if (fd < 0) throw std::runtime_error("cannot create secret.key");
        if (::write(fd, secret.data(), secret.size()) != ssize_t(secret.size())) { ::close(fd); throw std::runtime_error("cannot write secret.key"); }
        ::fsync(fd);
        ::close(fd);
      }
    }

    kp::Store::Options so;
    so.dir = data;
    so.fsync_each = fsync_each;
    so.repair = repair;
    kp::Store store(so);
    ac.data_dir = data;
    kp::Api api(store, ac, secret);

    kp::HttpServer::Config hc;
    hc.host = host; hc.port = port; hc.workers = workers; hc.trust_proxy = trust;
    kp::HttpServer srv(hc, [&](const kp::Request& rq, kp::Response& rs) { api.handle(rq, rs); });

    struct sigaction sa{};
    sa.sa_handler = on_signal;
    sigemptyset(&sa.sa_mask);
    ::sigaction(SIGINT, &sa, nullptr);
    ::sigaction(SIGTERM, &sa, nullptr);
    ::signal(SIGPIPE, SIG_IGN);

    int bound = srv.start();
    std::cerr << "kipimod listening on " << host << ":" << bound << " data=" << data << " workers=" << workers
              << " users=" << store.user_count() << (open_reg ? "" : " registration=closed") << "\n";

    int tick = 0;
    while (!g_stop) {
      std::this_thread::sleep_for(std::chrono::milliseconds(250));
      if (++tick % 240 == 0) {  // every minute
        try { store.maybe_compact(); } catch (const std::exception& e) { std::cerr << "compact failed: " << e.what() << "\n"; }
      }
    }
    std::cerr << "shutting down\n";
    srv.stop();
    return 0;
  } catch (const std::exception& e) {
    std::cerr << "fatal: " << e.what() << "\n";
    return 1;
  }
}
