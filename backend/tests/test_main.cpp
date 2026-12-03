// Self-contained test runner (no framework). Exit code is the number of failed checks.
#include <sys/stat.h>
#include <sys/socket.h>
#include <arpa/inet.h>

#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <functional>
#include <iostream>
#include <thread>
#include <memory>

#include "../src/api.hpp"

using namespace kp;

static int g_fail = 0, g_checks = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_fail++; std::fprintf(stderr, "FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { g_checks++; auto _a = (a); auto _b = (b); if (!(_a == _b)) { g_fail++; std::cerr << "FAIL " << __FILE__ << ":" << __LINE__ << "  " << #a << " == " << #b << "  (" << _a << " vs " << _b << ")\n"; } } while (0)

static std::string tmpdir() {
  char t[] = "/tmp/kipimo-test-XXXXXX";
  if (!mkdtemp(t)) std::abort();
  return t;
}
static void rmrf(const std::string& d) { std::string c = "rm -rf '" + d + "'"; if (std::system(c.c_str())) {} }

static std::string hexs(const std::array<uint8_t, 32>& a) { return hex(a.data(), 32); }

static void test_crypto() {
  CHECK_EQ(hexs(sha256(std::string("abc"))), std::string("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
  CHECK_EQ(hexs(sha256(std::string(""))), std::string("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"));
  CHECK_EQ(hexs(sha256(std::string("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"))),
           std::string("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1"));
  CHECK_EQ(hexs(sha256(std::string(1000000, 'a'))), std::string("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0"));
  Bytes key = {'J', 'e', 'f', 'e'};
  CHECK_EQ(hexs(hmac_sha256(key, "what do ya want for nothing?")), std::string("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"));
  Bytes salt = {'s', 'a', 'l', 't'};
  CHECK_EQ(hexs(pbkdf2_sha256("passwd", salt, 1)), std::string("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc"));
  CHECK_EQ(hexs(pbkdf2_sha256("password", salt, 4096)), std::string("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a"));
  for (size_t n : {0u, 1u, 2u, 3u, 4u, 31u, 32u, 33u, 100u}) {
    Bytes r = random_bytes(n), back;
    CHECK(unb64url(b64url(r.data(), r.size()), back));
    CHECK(back == r);
  }
  Bytes junk;
  CHECK(!unb64url("ab+/", junk));
  CHECK(ct_equal("same", "same"));
  CHECK(!ct_equal("same", "sam3"));
  CHECK(!ct_equal("same", "sames"));
  CHECK_EQ(crc32(reinterpret_cast<const uint8_t*>("123456789"), 9), 0xCBF43926u);
}

static void test_json() {
  Json j = Json::parse(R"({"a":1,"b":[true,false,null,"x\u00e9\ud83d\ude00"],"c":{"d":-2.5e1}})");
  CHECK_EQ(j.integer("a"), 1);
  CHECK(j.find("b")->arr().size() == 4);
  CHECK_EQ(j.find("b")->arr()[3].as_str(), std::string("x\xc3\xa9\xf0\x9f\x98\x80"));
  CHECK_EQ(j.find("c")->num("d"), -25.0);
  CHECK_EQ(Json::parse(j.dump()).dump(), j.dump());
  const char* bad[] = {"1e999", "-1e999", "[1e400]", "", "{", "[1,]", "{\"a\":1,}", "{\"a\":1,\"a\":2}", "01", "1.", "\"\\x\"", "\"\x01\"", "[1] x", "\"\\ud800\"", "nul", "{'a':1}", "[1 2]"};
  for (auto* b : bad) {
    bool threw = false;
    try { Json::parse(b); } catch (const JsonError&) { threw = true; }
    CHECK(threw);
  }
  std::string deep(200, '[');
  deep += std::string(200, ']');
  bool threw = false;
  try { Json::parse(deep); } catch (const JsonError&) { threw = true; }
  CHECK(threw);
  Json o = Json::object();
  o.set("s", "line\n\"q\"\t\x01");
  CHECK_EQ(Json::parse(o.dump()).str("s"), std::string("line\n\"q\"\t\x01"));
}

static User mkuser(const std::string& h) {
  User u; u.id = hex(random_bytes(16).data(), 16); u.handle = h; u.salt_hex = "00"; u.hash_hex = "11"; u.iters = 1; u.created = now_ms();
  return u;
}

static void test_store() {
  std::string d = tmpdir();
  std::string uid;
  {
    Store::Options o; o.dir = d; o.fsync_each = false;
    Store s(o);
    User u = mkuser("a@x");
    uid = u.id;
    CHECK(s.create_user(u));
    CHECK(!s.create_user(mkuser("a@x")));
    auto r1 = s.put_record(uid, "readings", "r1", "AAA", false, 0);
    CHECK(!r1.conflict);
    CHECK_EQ(r1.rec.rev, uint64_t(1));
    auto c = s.put_record(uid, "readings", "r1", "BBB", false, 0);  // base 0 but exists
    CHECK(c.conflict);
    CHECK_EQ(c.rec.data, std::string("AAA"));
    auto r2 = s.put_record(uid, "readings", "r1", "CCC", false, 1);
    CHECK(!r2.conflict);
    CHECK_EQ(r2.rec.rev, uint64_t(2));
    s.put_record(uid, "people", "p1", "P", false, -1);
    s.put_record(uid, "readings", "r1", "", true, -1);
    bool more;
    auto all = s.pull(uid, 0, 100, more);
    CHECK_EQ(all.size(), size_t(2));  // people p1 (rev 3) + tombstone r1 (rev 4)
    CHECK(all[1].deleted);
    auto page = s.pull(uid, 0, 1, more);
    CHECK(more && page.size() == 1);
    Refresh r; r.uid = uid; r.exp = now_ms() / 1000 + 100;
    s.put_refresh("hh", r);
  }
  {  // replay
    Store::Options o; o.dir = d; o.fsync_each = false;
    Store s(o);
    CHECK(s.user_by_handle("a@x").has_value());
    bool more;
    auto all = s.pull(uid, 0, 100, more);
    CHECK_EQ(all.size(), size_t(2));
    auto rf = s.take_refresh("hh", now_ms() / 1000);
    CHECK(rf.has_value());
    CHECK(!s.take_refresh("hh", now_ms() / 1000).has_value());  // single use
    s.compact();
    CHECK(s.pull(uid, 0, 100, more).size() == 2);
  }
  {  // after compaction + reopen the refresh token stays revoked and records stay
    Store::Options o; o.dir = d;
    Store s(o);
    bool more;
    CHECK_EQ(s.pull(uid, 0, 100, more).size(), size_t(2));
    CHECK(!s.take_refresh("hh", now_ms() / 1000).has_value());
    auto n = s.put_record(uid, "people", "p2", "Q", false, -1);
    CHECK_EQ(n.rec.rev, uint64_t(5));  // revision counter survived
  }
  {  // torn tail variants: partial header, partial payload, zero-filled last record. Data before it must survive.
    std::string jp = d + "/journal.log";
    const std::string partial_hdr("\x20\x00\x00", 3);
    const std::string partial_payload("\x20\x00\x00\x00\xde\xad\xbe\xefTRUNCATED", 17);
    const std::string zero_hdr("\x08\x00\x00\x00\x01\x02\x03\x04", 8);
    const std::string zeroed = zero_hdr + std::string(8, '\0');
    size_t expect = 3;
    for (const std::string* junk : {&partial_hdr, &partial_payload, &zeroed}) {
      { std::ofstream f(jp, std::ios::app | std::ios::binary); f.write(junk->data(), std::streamsize(junk->size())); }
      Store::Options o; o.dir = d;
      Store s(o);
      bool more;
      CHECK_EQ(s.pull(uid, 0, 100, more).size(), expect);
      expect++;
      auto n = s.put_record(uid, "people", "p-" + std::to_string(junk->size()), "Z", false, -1);  // can append after repair
      CHECK(n.rec.rev > 0);
    }
  }
  std::string before;
  {  // corruption in the middle must NOT silently drop later records
    std::string jp = d + "/journal.log";
    { std::ifstream in(jp, std::ios::binary); before.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>()); }
    std::fstream f(jp, std::ios::in | std::ios::out | std::ios::binary);
    f.seekp(60); f.put('X'); f.close();
    Store::Options o; o.dir = d;
    bool refused = false;
    try { Store s(o); } catch (const std::runtime_error& e) { refused = std::string(e.what()).find("Refusing to start") != std::string::npos; }
    CHECK(refused);
    std::ifstream in(jp, std::ios::binary);
    std::string after((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    CHECK_EQ(after.size(), before.size());  // file untouched
    o.repair = true;
    Store s(o);                              // repair keeps the good prefix and a backup copy
    CHECK(s.user_count() <= 1);
    std::string cmd = "ls '" + d + "'/journal.log.corrupt-* >/dev/null 2>&1";
    CHECK(std::system(cmd.c_str()) == 0);
  }
  {  // delete user wipes data
    std::string d2 = tmpdir();
    Store::Options o; o.dir = d2; o.fsync_each = false;
    Store s(o);
    User u = mkuser("z@x");
    s.create_user(u);
    s.put_record(u.id, "c", "i", "d", false, -1);
    s.delete_user(u.id);
    bool more;
    CHECK(s.pull(u.id, 0, 10, more).empty());
    CHECK(!s.user_by_handle("z@x").has_value());
    CHECK(s.create_user(mkuser("z@x")));  // handle is free again
    rmrf(d2);
  }
  rmrf(d);
}

struct Client {
  Api& api;
  Json call(const std::string& method, const std::string& path, const std::string& body, const std::string& tok, int* status = nullptr,
            const std::string& ip = "9.9.9.9") {
    Request rq;
    rq.method = method; rq.ip = ip;
    size_t q = path.find('?');
    rq.path = path.substr(0, q);
    if (q != std::string::npos) {
      std::string qs = path.substr(q + 1);
      size_t eq = qs.find('=');
      rq.query[qs.substr(0, eq)] = qs.substr(eq + 1);
    }
    rq.body = body;
    if (!body.empty()) rq.headers["content-type"] = "application/json";
    if (!tok.empty()) rq.headers["authorization"] = "Bearer " + tok;
    Response rs;
    api.handle(rq, rs);
    if (status) *status = rs.status;
    if (rs.content_type.find("json") == std::string::npos) { Json j = Json::object(); j.set("raw", rs.body); return j; }
    return Json::parse(rs.body);
  }
};

static void test_api() {
  std::string d = tmpdir();
  Store::Options so; so.dir = d; so.fsync_each = false;
  Store store(so);
  ApiConfig ac; ac.pbkdf2_iters = 1000; ac.admin_token = "admin-token-admin-token-1234";
  ac.max_record_bytes = 1000; ac.max_push_batch = 5;
  Api api(store, ac, random_bytes(32));
  Client c{api};
  int st = 0;

  c.call("POST", "/v1/auth/register", R"({"handle":"Mama@Example.com","password":"short"})", "", &st, "1.1.1.1");
  CHECK_EQ(st, 422);
  Json r = c.call("POST", "/v1/auth/register", R"({"handle":"Mama@Example.com","password":"correct horse battery"})", "", &st, "1.1.1.1");
  CHECK_EQ(st, 201);
  std::string acc = r.str("access_token"), ref = r.str("refresh_token");
  CHECK(!acc.empty() && !ref.empty());
  c.call("POST", "/v1/auth/register", R"({"handle":"mama@example.com","password":"another password"})", "", &st, "1.1.1.2");
  CHECK_EQ(st, 409);  // case-insensitive duplicate

  c.call("POST", "/v1/auth/login", R"({"handle":"mama@example.com","password":"wrong password"})", "", &st, "2.2.2.2");
  CHECK_EQ(st, 401);
  r = c.call("POST", "/v1/auth/login", R"({"handle":"MAMA@example.com","password":"correct horse battery"})", "", &st, "2.2.2.2");
  CHECK_EQ(st, 200);

  // tokens
  c.call("GET", "/v1/sync/pull", "", "", &st);
  CHECK_EQ(st, 401);
  c.call("GET", "/v1/sync/pull", "", acc + "x", &st);
  CHECK_EQ(st, 401);
  c.call("GET", "/v1/sync/pull", "", acc, &st);
  CHECK_EQ(st, 200);
  std::string uid;
  CHECK(api.verify_access(acc, uid, now_ms() / 1000));
  CHECK(!api.verify_access(acc, uid, now_ms() / 1000 + 100000));  // expired

  // refresh is single use and rotates
  Json r2 = c.call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + ref + "\"}", "", &st);
  CHECK_EQ(st, 200);
  c.call("POST", "/v1/auth/refresh", "{\"refresh_token\":\"" + ref + "\"}", "", &st);
  CHECK_EQ(st, 401);
  acc = r2.str("access_token");

  // push / pull / conflict
  Json p = c.call("POST", "/v1/sync/push",
                  R"({"records":[{"coll":"people","id":"p1","base":0,"data":"enc1"},{"coll":"readings","id":"r1","base":0,"data":"enc2"},{"coll":"bad coll","id":"x","data":"d"}]})",
                  acc, &st);
  CHECK_EQ(st, 200);
  CHECK_EQ(p.find("results")->arr()[0].str("status"), std::string("ok"));
  CHECK_EQ(p.find("results")->arr()[2].str("status"), std::string("invalid"));
  CHECK_EQ(p.integer("head"), 2);
  p = c.call("POST", "/v1/sync/push", R"({"records":[{"coll":"readings","id":"r1","base":0,"data":"other device"}]})", acc, &st);
  CHECK_EQ(p.find("results")->arr()[0].str("status"), std::string("conflict"));
  CHECK_EQ(p.find("results")->arr()[0].str("server_data"), std::string("enc2"));
  p = c.call("POST", "/v1/sync/push", R"({"records":[{"coll":"readings","id":"r1","base":2,"data":"merged"}]})", acc, &st);
  CHECK_EQ(p.find("results")->arr()[0].str("status"), std::string("ok"));
  p = c.call("POST", "/v1/sync/push", "{\"records\":[{\"coll\":\"readings\",\"id\":\"big\",\"data\":\"" + std::string(2000, 'x') + "\"}]}", acc, &st);
  CHECK_EQ(p.find("results")->arr()[0].str("status"), std::string("too_large"));
  c.call("POST", "/v1/sync/push", R"({"records":[{"coll":"a","id":"1","data":"d"},{"coll":"a","id":"2","data":"d"},{"coll":"a","id":"3","data":"d"},{"coll":"a","id":"4","data":"d"},{"coll":"a","id":"5","data":"d"},{"coll":"a","id":"6","data":"d"}]})", acc, &st);
  CHECK_EQ(st, 413);
  Json pl = c.call("GET", "/v1/sync/pull?since=0", "", acc, &st);
  CHECK_EQ(pl.find("records")->arr().size(), size_t(2));
  CHECK_EQ(pl.integer("next"), pl.integer("head"));
  pl = c.call("GET", "/v1/sync/pull?since=abc", "", acc, &st);
  CHECK_EQ(st, 422);

  // a second account cannot see the first account's records
  Json r3 = c.call("POST", "/v1/auth/register", R"({"handle":"baba@example.com","password":"another long one"})", "", &st, "3.3.3.3");
  Json pl2 = c.call("GET", "/v1/sync/pull?since=0", "", r3.str("access_token"), &st);
  CHECK_EQ(pl2.find("records")->arr().size(), size_t(0));

  // study
  Json sp = c.call("POST", "/v1/study/pairs",
                   R"({"pairs":[{"tool":"crt","tier":"entry","app":2.2,"ref":2.0,"q":88,"skin":4},{"tool":"crt","tier":"high","app":1.8,"ref":2.0,"q":90,"skin":2},{"tool":"nope","tier":"high","app":1,"ref":1},{"tool":"crt","tier":"mid","app":"x","ref":1}]})",
                   acc, &st);
  CHECK_EQ(sp.integer("accepted"), 2);
  CHECK_EQ(sp.integer("rejected"), 2);
  Json sm = c.call("GET", "/v1/study/summary?tool=crt", "", "", &st);
  CHECK_EQ(st, 200);
  CHECK_EQ(sm.find("overall")->integer("n"), 2);
  CHECK(std::fabs(sm.find("overall")->num("bias")) < 1e-9);
  CHECK(std::fabs(sm.find("overall")->num("mae") - 0.2) < 1e-9);
  CHECK(sm.find("by_tier")->find("entry") != nullptr);
  c.call("GET", "/v1/study/summary?tool=zzz", "", "", &st);
  CHECK_EQ(st, 422);
  c.call("GET", "/v1/study/export.csv", "", "", &st);
  CHECK_EQ(st, 403);
  Json csv = c.call("GET", "/v1/study/export.csv", "", "admin-token-admin-token-1234", &st);
  CHECK_EQ(st, 200);
  CHECK(csv.str("raw").find("crt,entry,4,88,2.2,2,") != std::string::npos);

  // erase account: needs password; afterwards token is dead and handle is free
  c.call("DELETE", "/v1/account", R"({"password":"nope nope nope"})", acc, &st);
  CHECK_EQ(st, 403);
  c.call("DELETE", "/v1/account", R"({"password":"correct horse battery"})", acc, &st);
  CHECK_EQ(st, 200);
  c.call("GET", "/v1/sync/pull", "", acc, &st);
  CHECK_EQ(st, 401);

  // rate limit on login
  int limited = 0;
  for (int i = 0; i < 20; i++) {
    c.call("POST", "/v1/auth/login", R"({"handle":"nobody@x.com","password":"guess guess"})", "", &st, "7.7.7.7");
    if (st == 429) limited++;
  }
  CHECK(limited > 0);

  c.call("GET", "/nothing", "", "", &st);
  CHECK_EQ(st, 404);
  Json met = c.call("GET", "/metrics", "", "", &st);
  CHECK_EQ(st, 200);
  rmrf(d);
}

// Talks to a real listening server over TCP.
static std::string http_raw(int port, const std::string& req, bool half_close = false) {
  int fd = ::socket(AF_INET, SOCK_STREAM, 0);
  sockaddr_in a{};
  a.sin_family = AF_INET; a.sin_port = htons(uint16_t(port)); ::inet_pton(AF_INET, "127.0.0.1", &a.sin_addr);
  timeval tv{5, 0};
  ::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
  if (::connect(fd, reinterpret_cast<sockaddr*>(&a), sizeof a) != 0) { ::close(fd); return "CONNECT_FAILED"; }
  ::send(fd, req.data(), req.size(), MSG_NOSIGNAL);
  if (half_close) ::shutdown(fd, SHUT_WR);
  std::string out;
  char b[4096];
  ssize_t n;
  while ((n = ::recv(fd, b, sizeof b, 0)) > 0) out.append(b, size_t(n));
  ::close(fd);
  return out;
}

static void test_http() {
  std::string d = tmpdir();
  Store::Options so; so.dir = d; so.fsync_each = false;
  Store store(so);
  ApiConfig ac; ac.pbkdf2_iters = 1000;
  Api api(store, ac, random_bytes(32));
  HttpServer::Config hc;
  hc.port = 0; hc.workers = 4; hc.max_body = 4096; hc.io_timeout_s = 2; hc.idle_timeout_s = 2;
  HttpServer srv(hc, [&](const Request& rq, Response& rs) { api.handle(rq, rs); });
  int port = srv.start();
  CHECK(port > 0);

  std::string r = http_raw(port, "GET /healthz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
  CHECK(r.find("HTTP/1.1 200 OK") == 0);
  CHECK(r.find("{\"status\":\"ok\"}") != std::string::npos);
  CHECK(r.find("X-Content-Type-Options: nosniff") != std::string::npos);

  // keep-alive: two requests on one connection
  r = http_raw(port, "GET /healthz HTTP/1.1\r\nHost: x\r\n\r\nGET /readyz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
  size_t first = r.find("HTTP/1.1 200"), second = r.find("HTTP/1.1 200", first + 1);
  CHECK(first != std::string::npos && second != std::string::npos);

  // register over the wire
  std::string body = R"({"handle":"wire@test.org","password":"wire password 1"})";
  r = http_raw(port, "POST /v1/auth/register HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\nContent-Length: " + std::to_string(body.size()) + "\r\nConnection: close\r\n\r\n" + body);
  CHECK(r.find("HTTP/1.1 201") == 0);
  CHECK(r.find("access_token") != std::string::npos);

  // hostile inputs
  r = http_raw(port, "POST /v1/auth/login HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{}");
  CHECK(r.find("HTTP/1.1 411") == 0);
  r = http_raw(port, "POST /v1/auth/login HTTP/1.1\r\nHost: x\r\nContent-Length: 99999\r\nConnection: close\r\n\r\n");
  CHECK(r.find("HTTP/1.1 413") == 0);
  r = http_raw(port, "POST /v1/auth/login HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n0\r\n\r\n");
  CHECK(r.find("HTTP/1.1 501") == 0);
  r = http_raw(port, "GET /../etc/passwd HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
  CHECK(r.find("HTTP/1.1 400") == 0);
  r = http_raw(port, "POST /v1/auth/login HTTP/1.1\r\nContent-Length: 2\r\nContent-Length: 3\r\nConnection: close\r\n\r\n{}");
  CHECK(r.find("HTTP/1.1 400") == 0);
  r = http_raw(port, "GARBAGE\r\n\r\n");
  CHECK(r.find("HTTP/1.1 400") == 0);
  r = http_raw(port, "GET /healthz HTTP/1.1\r\nX: " + std::string(20000, 'a') + "\r\n\r\n");
  CHECK(r.find("HTTP/1.1 431") == 0);
  r = http_raw(port, "POST /v1/auth/login HTTP/1.1\r\nContent-Type: text/plain\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}");
  CHECK(r.find("HTTP/1.1 415") == 0);

  // a stalled client does not hold a worker forever
  auto t0 = std::chrono::steady_clock::now();
  r = http_raw(port, "GET /healthz HTTP/1.1\r\nHost: x\r\n");  // never finishes the header
  double secs = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
  CHECK(secs < 5.0);

  // concurrent load
  std::atomic<int> okc{0};
  std::vector<std::thread> th;
  for (int i = 0; i < 16; i++)
    th.emplace_back([&] {
      for (int k = 0; k < 20; k++) {
        std::string x = http_raw(port, "GET /healthz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        if (x.find("200 OK") != std::string::npos) okc++;
      }
    });
  for (auto& t : th) t.join();
  CHECK(okc.load() > 300);  // some may be rate limited by design, but healthz is exempt: expect all
  CHECK_EQ(okc.load(), 320);
  srv.stop();
  rmrf(d);
}


// ---- the C++ engine must reproduce the prototype's JavaScript DSP on the same inputs (tests/golden.json) ----
static std::string slurp(const std::string& p) { std::ifstream f(p, std::ios::binary); return std::string((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>()); }
static dsp::Vec vec_of(const Json& j) { dsp::Vec v; for (auto& x : j.arr()) v.push_back(x.as_num()); return v; }
static bool near(double a, double b, double rel = 1e-5, double abs_ = 1e-7) { return std::fabs(a - b) <= std::max(abs_, rel * std::fabs(b)); }
#define CHECK_NEAR(a, b) do { g_checks++; double _a = (a), _b = (b); if (!near(_a, _b)) { g_fail++; std::cerr << "FAIL " << __FILE__ << ":" << __LINE__ << "  " << #a << " ~ " << #b << "  (" << _a << " vs " << _b << ")  case " << name << "\n"; } } while (0)

static void test_golden() {
  const char* env = std::getenv("KIPIMO_GOLDEN");
  std::string text = slurp(env ? env : "tests/golden.json");
  CHECK(!text.empty());
  if (text.empty()) return;
  Json cases = Json::parse(text, 64);
  int n = 0;
  for (const Json& c : cases.arr()) {
    std::string kind = c.str("kind"), name = c.str("name"), tier = c.str("tier");
    double acc = tier == "high" ? 200 : tier == "mid" ? 100 : 50, unc = tier == "high" ? 0.7 : tier == "mid" ? 1.0 : 1.6;
    const Json* out = c.find("out");
    n++;
    if (kind == "rr" || kind == "tremor" || kind == "sway") {
      const Json* in = c.find("in");
      dsp::Vec ts = vec_of(*in->find("ts")), ax = vec_of(*in->find("ax")), ay = vec_of(*in->find("ay")), az = vec_of(*in->find("az"));
      if (kind == "rr") {
        bool g = c.boolean("gyro");
        dsp::Vec gx = vec_of(*in->find("gx")), gy = vec_of(*in->find("gy")), gz = vec_of(*in->find("gz"));
        auto r = dsp::analyse_rr(ts, ax, ay, az, g ? &gx : nullptr, g ? &gy : nullptr, g ? &gz : nullptr, acc, unc);
        CHECK_NEAR(r.rate, out->num("rate")); CHECK_NEAR(r.unc, out->num("unc")); CHECK_NEAR(r.sqi, out->num("sqi"));
      } else if (kind == "tremor") {
        auto r = dsp::analyse_tremor(ts, ax, ay, az, acc, unc);
        CHECK_NEAR(r.f, out->num("f")); CHECK_NEAR(r.rms_g, out->num("rmsG")); CHECK_NEAR(r.share, out->num("share"));
        CHECK_NEAR(r.sqi, out->num("sqi")); CHECK_NEAR(r.unc, out->num("unc"));
        CHECK(r.present == out->boolean("present"));
      } else {
        auto r = dsp::analyse_sway(ts, ax, ay, az, acc);
        CHECK_NEAR(r.rms, out->num("rms")); CHECK_NEAR(r.f, out->num("f")); CHECK_NEAR(r.sqi, out->num("sqi"));
        CHECK_EQ(r.score, int(out->integer("score")));
      }
    } else {
      std::vector<dsp::Env> env_;
      for (auto& r : c.find("env")->arr()) env_.push_back({r.arr()[0].as_num(), r.arr()[1].as_num()});
      double fl = c.num("floor");
      if (kind == "cough") {
        auto cs = dsp::detect_coughs(env_, fl);
        CHECK_EQ(int64_t(cs.size()), out->integer("n"));
        auto& lens = out->find("lens")->arr();
        for (size_t i = 0; i < cs.size() && i < lens.size(); i++) CHECK_NEAR(cs[i].len, lens[i].as_num());
      } else {
        auto b = dsp::blow_index(env_, fl);
        CHECK_NEAR(b.area, out->num("area")); CHECK_NEAR(b.pk, out->num("pk")); CHECK_NEAR(b.dur, out->num("dur"));
      }
    }
  }
  CHECK_EQ(n, 11);
}

// ---- pupil timing analysis must reproduce the reference implementation on simulated frame streams ----
static void test_pupil_golden() {
  const char* env = std::getenv("KIPIMO_PUPIL_GOLDEN");
  std::string text = slurp(env ? env : "tests/pupil_golden.json");
  CHECK(!text.empty());
  if (text.empty()) return;
  Json cases = Json::parse(text, 64);
  int n = 0, valid = 0;
  for (const Json& c : cases.arr()) {
    if (c.str("kind") != "pupil") continue;
    std::string name = c.str("name");
    std::vector<dsp::PFrame> fr;
    for (auto& r : c.find("frames")->arr()) fr.push_back({r.arr()[0].as_num(), r.arr()[1].as_num(), r.arr()[2].as_num(), r.arr()[3].as_num() != 0});
    auto got = dsp::analyse_pupil(fr, c.num("tCmd"), c.num("fpsT"));
    const Json* out = c.find("out");
    n++;
    CHECK(got.valid == out->boolean("valid"));
    CHECK_NEAR(got.fps, out->num("fps"));
    if (out->boolean("valid")) {
      valid++;
      CHECK_NEAR(got.latency, out->num("latency")); CHECK_NEAR(got.constr, out->num("constr")); CHECK_NEAR(got.base, out->num("base"));
      CHECK_NEAR(got.sqi, out->num("sqi")); CHECK_NEAR(got.unc, out->num("unc")); CHECK_NEAR(got.flash_at, out->num("flashAt"));
    } else {
      const Json* w = out->find("why");
      CHECK(w && w->is_str() && got.why == w->as_str());
    }
  }
  CHECK_EQ(n, 8);
  CHECK_EQ(valid, 5);
}

static void test_pupil_api() {
  std::string d = tmpdir();
  Store::Options so; so.dir = d; so.fsync_each = false;
  Store store(so);
  ApiConfig ac; ac.pbkdf2_iters = 1000;
  Api api(store, ac, random_bytes(32));
  Client c{api};
  int st = 0;
  Json r = c.call("POST", "/v1/auth/register", R"({"handle":"pupil@x.org","password":"pupil password"})", "", &st, "8.8.8.8");
  std::string tok = r.str("access_token");
  Json cases = Json::parse(slurp("tests/pupil_golden.json"), 64);
  for (const Json& cs : cases.arr()) {
    if (cs.str("kind") != "pupil" || cs.str("name") != "pu_slow400") continue;
    Json body = Json::object();
    body.set("frames", *cs.find("frames")); body.set("t_cmd", cs.num("tCmd")); body.set("fps_target", cs.num("fpsT")); body.set("tier", "mid");
    Json a = c.call("POST", "/v1/analyse/pupil", body.dump(), tok, &st);
    CHECK_EQ(st, 200);
    CHECK(a.boolean("valid"));
    CHECK_EQ(a.str("unit"), std::string("ms"));
    CHECK(a.integer("value") > 400 && a.integer("value") < 500);
    CHECK_EQ(a.find("verdict")->str("level"), std::string("warn"));      // above 300 ms
    body.set("t_cmd", Json());                                           // missing flash time must be refused, not guessed
    c.call("POST", "/v1/analyse/pupil", body.dump(), tok, &st);
    CHECK_EQ(st, 422);
  }
  Json healthy = Json::object();
  for (const Json& cs : cases.arr()) {
    if (cs.str("name") != "pu_healthy200") continue;
    healthy.set("frames", *cs.find("frames")); healthy.set("t_cmd", cs.num("tCmd"));
    Json a = c.call("POST", "/v1/analyse/pupil", healthy.dump(), tok, &st);
    CHECK_EQ(a.find("verdict")->str("level"), std::string("info"));      // a normal-looking response is never labelled "normal"
  }
  rmrf(d);
}

// ---- hostile and degenerate inputs must never crash or hang the engine ----
static void test_engine_robust() {
  dsp::Vec e;
  auto r = dsp::analyse_rr(e, e, e, e, nullptr, nullptr, nullptr, 50, 1);
  CHECK(!r.why.empty());
  dsp::Vec ts, z;
  for (int i = 0; i < 400; i++) { ts.push_back(i * 20.0); z.push_back(0); }
  auto r2 = dsp::analyse_rr(ts, z, z, z, nullptr, nullptr, nullptr, 50, 1);   // dead flat signal
  CHECK(r2.sqi < 0.6);
  dsp::Vec same(400, 1000.0);                                                  // identical timestamps
  auto t3 = dsp::analyse_tremor(same, z, z, z, 50, 1);
  CHECK(t3.sqi <= 1.0);
  auto s4 = dsp::analyse_sway(ts, z, z, z, 50);                                // zero gravity vector
  CHECK(std::isfinite(s4.rms));
  std::vector<dsp::Frame> fr;
  for (int i = 0; i < 200; i++) fr.push_back({i * 33.0, 10, 10, 10, 0});       // no finger at all
  CHECK(!dsp::analyse_crt(fr, 30, 1).ok);
}

// ---- capillary refill replay on a synthetic fingertip trace: rest, press, release, recover ----
static void test_crt_synthetic() {
  std::vector<dsp::Frame> fr;
  double base = 180, press = 130, rel = 2.4;                                    // true refill time 2.4 s
  for (double t = 0; t < 14000; t += 33) {
    double r;
    if (t < 3500) r = base;
    else if (t < 7000) r = press;
    else { double u = (t - 7000) / 1000 / rel; r = u >= 1 ? base : press + (base - press) * u; }
    fr.push_back({t, r, 60, 40, 0.01});
  }
  auto c = dsp::analyse_crt(fr, 30, 1.0);
  CHECK(c.ok);
  CHECK(std::fabs(c.seconds - 2.4) < 0.45);
  CHECK(c.unc > 0 && c.unc < 0.6);
}

// ---- the HTTP surface of the engine ----
static void test_engine_api() {
  std::string d = tmpdir();
  Store::Options so; so.dir = d; so.fsync_each = false;
  Store store(so);
  ApiConfig ac; ac.pbkdf2_iters = 1000;
  Api api(store, ac, random_bytes(32));
  Client c{api};
  int st = 0;
  Json r = c.call("POST", "/v1/auth/register", R"({"handle":"eng@x.org","password":"engine password"})", "", &st, "5.5.5.5");
  std::string tok = r.str("access_token");
  c.call("POST", "/v1/analyse/rr", "{}", "", &st);
  CHECK_EQ(st, 401);

  Json body = Json::object();
  Json ts = Json::array(), ax = Json::array(), ay = Json::array(), az = Json::array();
  for (int i = 0; i < 1500; i++) {
    double t = i * 20.0, w = std::sin(2 * dsp::PI * 0.5 * t / 1000);
    ts.push(t); ax.push(0.01 * w); ay.push(0.02 * w); az.push(9.81 + 0.12 * w);
  }
  body.set("ts", ts); body.set("ax", ax); body.set("ay", ay); body.set("az", az); body.set("tier", "entry"); body.set("cutoff", 40); body.set("under5", true);
  Json a = c.call("POST", "/v1/analyse/rr", body.dump(), tok, &st);
  CHECK_EQ(st, 200);
  CHECK(a.boolean("valid"));
  CHECK_EQ(a.integer("value"), 30);
  CHECK_EQ(a.find("verdict")->str("level"), std::string("ok"));
  body.set("cutoff", 30);                                                       // 30 >= 30 counts as fast
  a = c.call("POST", "/v1/analyse/rr", body.dump(), tok, &st);
  CHECK_EQ(a.find("verdict")->str("level"), std::string("bad"));

  body.set("tier", "turbo");
  c.call("POST", "/v1/analyse/rr", body.dump(), tok, &st);
  CHECK_EQ(st, 422);
  body.set("tier", "entry");
  body.set("ax", Json("not an array"));
  c.call("POST", "/v1/analyse/rr", body.dump(), tok, &st);
  CHECK_EQ(st, 422);
  c.call("POST", "/v1/analyse/unknown", "{}", tok, &st);
  CHECK_EQ(st, 404);
  c.call("POST", "/v1/analyse/cough", R"({"env":[[0,0.1]]})", tok, &st);
  CHECK_EQ(st, 422);
  Json cough = c.call("POST", "/v1/analyse/cough", R"({"env":[[0,0.004],[16,0.004],[32,0.3],[48,0.3],[64,0.3],[80,0.3],[96,0.3],[112,0.3],[128,0.3],[144,0.004],[160,0.004]],"floor":0.004})", tok, &st);
  CHECK_EQ(st, 200);
  CHECK_EQ(cough.integer("value"), 1);
  rmrf(d);
}

// ---- deterministic fuzzing: nothing a client sends may crash, hang or corrupt memory ----
static void test_fuzz() {
  uint64_t s = 0x9E3779B97F4A7C15ull;
  auto rnd = [&]() { s ^= s << 13; s ^= s >> 7; s ^= s << 17; return s; };
  const std::string seeds[] = {
      R"({"records":[{"coll":"people","id":"1","base":0,"data":"abc"}],"x":[1,2.5e3,-0.1,true,null,"\u00e9"]})",
      R"({"ts":[0,20,40],"ax":[1,2,3],"tier":"entry","env":[[0,1],[16,2]]})", "[[[[]]]]", "\"str\"", "-0.0e+10", "{}"};
  size_t parsed = 0;
  for (int it = 0; it < 30000; it++) {
    std::string m = seeds[rnd() % 6];
    int muts = 1 + int(rnd() % 4);
    for (int k = 0; k < muts && !m.empty(); k++) {
      size_t p = size_t(rnd() % m.size());
      switch (rnd() % 4) {
        case 0: m[p] = char(rnd() & 0xFF); break;
        case 1: m.erase(p, 1 + size_t(rnd() % 3)); break;
        case 2: m.insert(p, 1, "{}[]\",:\\0-e."[rnd() % 12]); break;
        default: m.insert(p, m.substr(p, size_t(rnd() % 8))); break;
      }
    }
    try { Json j = Json::parse(m); parsed++; (void)j.dump(); } catch (const JsonError&) {}
  }
  CHECK(parsed > 100);
  // raw bytes into the engine's analysis endpoints through a real Api instance
  std::string d = tmpdir();
  Store::Options so; so.dir = d; so.fsync_each = false;
  Store store(so);
  ApiConfig ac; ac.pbkdf2_iters = 1000;
  Api api(store, ac, random_bytes(32));
  Client c{api};
  int st = 0;
  Json r = c.call("POST", "/v1/auth/register", R"({"handle":"fuzz@x.org","password":"fuzz password"})", "", &st, "6.6.6.6");
  std::string tok = r.str("access_token");
  for (int it = 0; it < 3000; it++) {
    std::string m = seeds[1 + rnd() % 2];
    size_t p = size_t(rnd() % m.size());
    m[p] = char(rnd() & 0xFF);
    const char* kinds[] = {"rr", "tremor", "gait", "cough", "blow", "crt", "pupil"};
    Request rq;
    rq.method = "POST"; rq.ip = "fuzz" + std::to_string(it);   // new bucket each time so rate limiting does not hide the code path
    rq.path = std::string("/v1/analyse/") + kinds[rnd() % 7];
    rq.body = m;
    rq.headers["content-type"] = "application/json";
    rq.headers["authorization"] = "Bearer " + tok;
    Response rs;
    api.handle(rq, rs);
    CHECK(rs.status == 200 || rs.status == 400 || rs.status == 422 || rs.status == 429);
  }
  rmrf(d);
  // raw malformed HTTP at a live server
  std::string d2 = tmpdir();
  Store::Options so2; so2.dir = d2; so2.fsync_each = false;
  Store st2(so2);
  Api api2(st2, ac, random_bytes(32));
  HttpServer::Config hc; hc.port = 0; hc.workers = 2; hc.io_timeout_s = 1; hc.idle_timeout_s = 1;
  HttpServer srv(hc, [&](const Request& rq, Response& rs) { api2.handle(rq, rs); });
  int port = srv.start();
  for (int it = 0; it < 200; it++) {
    std::string raw = "GET /healthz HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
    for (int k = 0; k < 3; k++) raw[size_t(rnd() % raw.size())] = char(rnd() & 0xFF);
    http_raw(port, raw, true);
  }
  std::string alive = http_raw(port, "GET /healthz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
  CHECK(alive.find("200 OK") != std::string::npos);                          // still serving after the abuse
  srv.stop();
  rmrf(d2);
}

// ---- governance and the new engines over the API ----
static void test_gov_api() {
  Json man = Json::parse(slurp("tests/bundles/manifest.json"), 64);
  std::string k1 = man.str("k1");
  auto B = [&](const char* n) { return slurp(std::string("tests/bundles/") + n + ".json"); };
  std::string d = tmpdir();
  Store::Options so; so.dir = d; so.fsync_each = false;
  Store store(so);
  ApiConfig ac; ac.pbkdf2_iters = 1000; ac.admin_token = "admin-token-admin-token-1234"; ac.config_pubkey_hex = k1; ac.data_dir = d;
  Json pdcases = Json::parse(slurp("tests/health_golden.json"), 64);
  const Json* base_case = nullptr; const Json* est_case = nullptr;
  for (auto& c : pdcases.arr()) { if (c.str("name") == "pd_base") base_case = &c; if (c.str("name") == "pd_estimate") est_case = &c; }
  CHECK(base_case != nullptr && est_case != nullptr);
  auto put = [&](Api& api, const std::string& body, const std::string& tok, int& st) {
    Request rq; rq.method = "PUT"; rq.path = "/v1/admin/config"; rq.ip = "4.4.4.4"; rq.body = body; rq.headers["content-type"] = "application/json"; if (!tok.empty()) rq.headers["authorization"] = "Bearer " + tok;
    Response rs; api.handle(rq, rs); st = rs.status; return rs.body; };
  {
    Api api(store, ac, random_bytes(32));
    Client c{api}; int st = 0;
    Json g0 = c.call("GET", "/v1/config", "", "", &st); CHECK_EQ(st, 200); CHECK_EQ(g0.integer("config_version"), 0); CHECK(g0.boolean("unsigned_banner"));
    put(api, B("v1_valid"), "", st); CHECK_EQ(st, 403);                                    // admin token required
    put(api, B("v1_tampered"), "admin-token-admin-token-1234", st); CHECK_EQ(st, 422);      // a tampered bundle is never installed or served
    put(api, B("v3_wrong_key"), "admin-token-admin-token-1234", st); CHECK_EQ(st, 422);
    std::string ok = put(api, B("v1_valid"), "admin-token-admin-token-1234", st); CHECK_EQ(st, 200); CHECK(ok.find("pd.plane_offset") != std::string::npos);
    Json g1 = c.call("GET", "/v1/config", "", "", &st); CHECK_EQ(g1.integer("config_version"), 1); CHECK(g1.boolean("signature_ok")); CHECK(!g1.boolean("unsigned_banner"));
    put(api, B("v1_valid"), "admin-token-admin-token-1234", st); CHECK_EQ(st, 422);        // no re-install of the same or an older version
    // the engines run with the config in force
    Json reg = c.call("POST", "/v1/auth/register", R"({"handle":"gov@x.org","password":"gov password 1"})", "", &st, "1.2.3.4"); std::string tok = reg.str("access_token");
    Json body = Json::object(); for (auto& kv : base_case->find("in")->obj()) body.set(kv.first, kv.second);
    Json a = c.call("POST", "/v1/analyse/pd", body.dump(), tok, &st);
    CHECK_EQ(st, 200); CHECK(a.boolean("ok")); CHECK(std::fabs(a.num("far_pd") - 62.0) < 1.0); CHECK(a.num("uncertainty") > 0.5); CHECK_EQ(a.str("config_version"), std::string("1")); CHECK_EQ(a.str("convergence_label"), std::string("model-derived"));
    CHECK(a.find("terms") != nullptr); CHECK_EQ(a.str("text"), std::string("Recorded"));
    Json e = Json::object(); for (auto& kv : est_case->find("in")->obj()) e.set(kv.first, kv.second);
    Json ea = c.call("POST", "/v1/analyse/pd", e.dump(), tok, &st); CHECK(ea.boolean("ok")); CHECK(ea.boolean("estimate")); CHECK_EQ(ea.str("text"), std::string("Estimate")); CHECK(ea.num("uncertainty") > a.num("uncertainty"));
    Json bad = body; bad.set("mode", "turbo"); c.call("POST", "/v1/analyse/pd", bad.dump(), tok, &st); CHECK_EQ(st, 422);
    Json nofx = body; nofx.set("fx", 0); c.call("POST", "/v1/analyse/pd", nofx.dump(), tok, &st); CHECK_EQ(st, 422);
    Json badrow = Json::object(); badrow.set("fx", 1500); badrow.set("frames", Json::parse("[[1,2],[3,4]]")); c.call("POST", "/v1/analyse/pd", badrow.dump(), tok, &st); CHECK_EQ(st, 422);
    // a refused measurement is a normal answer, not an error
    Json blk = body; blk.set("gates", 4); Json r = c.call("POST", "/v1/analyse/pd", blk.dump(), tok, &st); CHECK_EQ(st, 200); CHECK(!r.boolean("ok")); CHECK_EQ(r.str("code"), std::string("lighting")); CHECK(r.find("far_pd") == nullptr);
    Json reg2 = c.call("POST", "/v1/auth/register", R"({"handle":"gov2@x.org","password":"gov password 2"})", "", &st, "1.2.3.5"); tok = reg2.str("access_token");   // a fresh user: analysis is rate limited per user
    // fit over HTTP
    std::string fitjson = R"({"shots":[{"cam":{"fx":1500,"fy":1500,"cx":960,"cy":540},"d_mm":350,"level_deg":0,"sharp":1,"light":1,"width_px":4000,
      "pins":{"pupR":[460,500],"pupL":[750,500],"lensR_out":[300,500],"lensR_in":[560,500],"lensR_top":[430,400],"lensR_bot":[430,600],"lensL_in":[650,500],"lensL_out":[910,500],"lensL_top":[780,400],"lensL_bot":[780,600],"bridge":[605,500]},
      "calibration":{"source":"temple-code","real_mm":52,"a":[300,500],"b":[560,500]}}]})";
    Json f = c.call("POST", "/v1/analyse/fit", fitjson, tok, &st); CHECK_EQ(st, 200); CHECK(f.boolean("ok")); CHECK(f.boolean("single_photo")); CHECK(std::fabs(f.find("measurements")->find("A")->num("value") - 52.0) < 0.01);
    CHECK(f.find("measurements")->find("MBS_right")->num("value") > 70); CHECK(f.find("measurements")->find("pd")->num("uncertainty") > 0);
    Json f2 = Json::parse(fitjson); const_cast<Json*>(f2.find("shots"))->push(Json::parse(fitjson).find("shots")->arr()[0]); c.call("POST", "/v1/analyse/fit", "{\"shots\":[]}", tok, &st); CHECK_EQ(st, 422);
    c.call("POST", "/v1/analyse/fit", "{\"shots\":[{\"cam\":{\"fx\":1500},\"pins\":{}}]}", tok, &st); CHECK_EQ(st, 422);
    // kill switch: pd is switched off by a signed bundle, fit is not, protected features cannot be switched off
    put(api, B("v8_killswitch"), "admin-token-admin-token-1234", st); CHECK_EQ(st, 200);
    Json off = c.call("POST", "/v1/analyse/pd", body.dump(), tok, &st); CHECK_EQ(st, 503); CHECK(off.str("error").find("Temporarily unavailable") == 0); CHECK(off.str("error").find("Update pending.") != std::string::npos);
    c.call("POST", "/v1/analyse/fit", fitjson, tok, &st); CHECK_EQ(st, 200);
    Json g2 = c.call("GET", "/v1/config", "", "", &st); CHECK(!g2.find("tools")->find("pd")->boolean("enabled")); CHECK(g2.find("tools")->find("fit")->boolean("enabled"));
  }
  {   // restart: the bundle on disk is verified again and the engine keeps the installed version
    Api again(store, ac, random_bytes(32)); Client c{again}; int st = 0;
    Json g = c.call("GET", "/v1/config", "", "", &st); CHECK_EQ(g.integer("config_version"), 8); CHECK(g.boolean("signature_ok"));
  }
  {   // a file edited on disk after installation is not trusted
    std::string p = d + "/config.bundle.json"; std::string t = slurp(p); t[t.size() / 2] ^= 1; { std::ofstream f(p, std::ios::binary | std::ios::trunc); f << t; }
    Api edited(store, ac, random_bytes(32)); Client c{edited}; int st = 0;
    Json g = c.call("GET", "/v1/config", "", "", &st); CHECK(!(g.integer("config_version") == 8 && g.boolean("signature_ok")));
  }
  {   // a server with no public key treats every bundle as unsigned and refuses to install one
    ApiConfig nk = ac; nk.config_pubkey_hex = ""; nk.data_dir = ""; Api nokey(store, nk, random_bytes(32)); int st = 0; put(nokey, B("v1_valid"), "admin-token-admin-token-1234", st); CHECK_EQ(st, 409);
  }
  rmrf(d);
}


int main(int argc, char** argv) {
  std::string only = argc > 1 ? argv[1] : "";
  struct T { const char* n; std::function<void()> f; };
  T tests[] = {{"crypto", test_crypto}, {"json", test_json}, {"store", test_store}, {"api", test_api}, {"http", test_http}, {"golden", test_golden}, {"robust", test_engine_robust}, {"crt", test_crt_synthetic}, {"engine", test_engine_api}, {"govapi", test_gov_api}, {"pupil", test_pupil_golden}, {"pupilapi", test_pupil_api}, {"fuzz", test_fuzz}};
  for (auto& t : tests) {
    if (!only.empty() && only != t.n) continue;
    int before = g_fail;
    auto t0 = std::chrono::steady_clock::now();
    t.f();
    double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    std::printf("%-8s %s  (%.0f ms)\n", t.n, g_fail == before ? "ok" : "FAILED", ms);
  }
  std::printf("%d checks, %d failed\n", g_checks, g_fail);
  return g_fail;
}
