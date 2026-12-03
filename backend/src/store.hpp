// Kipimo backend: durable in-memory store backed by a CRC-protected append-only journal.
// No SQL engine, no third-party code. Crash safe: a torn tail record is detected and truncated on open.
#pragma once
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cerrno>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <map>
#include <mutex>
#include <optional>
#include <shared_mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "crypto.hpp"
#include "json.hpp"

namespace kp {

inline int64_t now_ms() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count();
}

struct User {
  std::string id, handle, salt_hex, hash_hex;
  uint32_t iters = 0;
  int64_t created = 0;
  uint64_t rev = 0;  // last revision handed out for this user
  size_t bytes = 0;  // total record payload bytes (quota accounting)
  size_t count = 0;
};

struct Record {
  std::string coll, id, data;
  uint64_t rev = 0;
  bool deleted = false;
  int64_t updated = 0;
};

struct Refresh {
  std::string uid, device;
  int64_t exp = 0;
};

struct StudyPair {
  std::string tool, tier, site;
  double app = 0, ref = 0, q = 0;
  int skin = 0;
  int64_t day = 0;
};

class Store {
 public:
  struct Options {
    std::string dir;
    bool fsync_each = true;
    bool repair = false;               // keep the good prefix of a corrupted journal (after backing it up)
    size_t compact_bytes = 64u << 20;  // compact when journal grows past this and is mostly garbage
  };

  explicit Store(Options o) : opt_(std::move(o)) {
    ::mkdir(opt_.dir.c_str(), 0700);
    path_ = opt_.dir + "/journal.log";
    replay();
    fd_ = ::open(path_.c_str(), O_WRONLY | O_APPEND | O_CREAT | O_CLOEXEC, 0600);
    if (fd_ < 0) throw std::runtime_error("cannot open journal: " + std::string(std::strerror(errno)));
  }
  ~Store() { if (fd_ >= 0) ::close(fd_); }
  Store(const Store&) = delete;
  Store& operator=(const Store&) = delete;

  // ----- users -----
  std::optional<User> user_by_handle(const std::string& h) const {
    std::shared_lock l(mu_);
    auto it = by_handle_.find(h);
    if (it == by_handle_.end()) return std::nullopt;
    return users_.at(it->second);
  }
  std::optional<User> user_by_id(const std::string& id) const {
    std::shared_lock l(mu_);
    auto it = users_.find(id);
    if (it == users_.end()) return std::nullopt;
    return it->second;
  }
  size_t user_count() const { std::shared_lock l(mu_); return users_.size(); }

  // returns false if handle exists
  bool create_user(const User& u) {
    std::unique_lock l(mu_);
    if (by_handle_.count(u.handle)) return false;
    Json o = Json::object();
    o.set("op", "user"); o.set("id", u.id); o.set("handle", u.handle); o.set("salt", u.salt_hex);
    o.set("hash", u.hash_hex); o.set("iters", int64_t(u.iters)); o.set("ts", u.created);
    append(o);
    apply_user(u);
    return true;
  }

  void delete_user(const std::string& id) {
    std::unique_lock l(mu_);
    if (!users_.count(id)) return;
    Json o = Json::object();
    o.set("op", "deluser"); o.set("id", id);
    append(o);
    apply_deluser(id);
    garbage_ += 1;
  }

  // ----- refresh tokens (stored only as SHA-256 hashes) -----
  void put_refresh(const std::string& hash_hex, const Refresh& r) {
    std::unique_lock l(mu_);
    Json o = Json::object();
    o.set("op", "refresh"); o.set("h", hash_hex); o.set("uid", r.uid); o.set("dev", r.device); o.set("exp", r.exp);
    append(o);
    refresh_[hash_hex] = r;
  }
  // consume (single use). Returns the entry if valid and unexpired.
  std::optional<Refresh> take_refresh(const std::string& hash_hex, int64_t now) {
    std::unique_lock l(mu_);
    auto it = refresh_.find(hash_hex);
    if (it == refresh_.end()) return std::nullopt;
    Refresh r = it->second;
    Json o = Json::object();
    o.set("op", "revoke"); o.set("h", hash_hex);
    append(o);
    refresh_.erase(it);
    garbage_ += 2;
    if (r.exp < now) return std::nullopt;
    return r;
  }
  void revoke_all(const std::string& uid) {
    std::unique_lock l(mu_);
    std::vector<std::string> gone;
    for (auto& kv : refresh_) if (kv.second.uid == uid) gone.push_back(kv.first);
    for (auto& h : gone) {
      Json o = Json::object();
      o.set("op", "revoke"); o.set("h", h);
      append(o);
      refresh_.erase(h);
      garbage_ += 2;
    }
  }

  // ----- records -----
  struct PutResult { bool conflict = false; Record rec; };

  // base < 0 means "no precondition" (last write wins). Otherwise base must equal current rev (0 = must not exist).
  PutResult put_record(const std::string& uid, const std::string& coll, const std::string& id,
                       const std::string& data, bool deleted, int64_t base) {
    std::unique_lock l(mu_);
    auto uit = users_.find(uid);
    if (uit == users_.end()) throw std::runtime_error("no such user");
    User& u = uit->second;
    auto& cm = recs_[uid][coll];
    auto rit = cm.find(id);
    uint64_t cur = rit == cm.end() ? 0 : rit->second.rev;
    if (base >= 0 && uint64_t(base) != cur) {
      PutResult r;
      r.conflict = true;
      if (rit != cm.end()) r.rec = rit->second;
      return r;
    }
    Record rec;
    rec.coll = coll; rec.id = id; rec.data = deleted ? std::string() : data; rec.deleted = deleted;
    rec.rev = u.rev + 1; rec.updated = now_ms();
    Json o = Json::object();
    o.set("op", "rec"); o.set("uid", uid); o.set("c", coll); o.set("i", id); o.set("d", rec.data);
    o.set("del", deleted); o.set("rev", int64_t(rec.rev)); o.set("ts", rec.updated);
    append(o);
    apply_rec(uid, rec);
    if (rit != cm.end()) garbage_ += 1;
    PutResult r;
    r.rec = rec;
    return r;
  }

  // records with rev > since, ascending, up to limit. Includes tombstones. Sets `more` if truncated.
  std::vector<Record> pull(const std::string& uid, uint64_t since, size_t limit, bool& more) const {
    std::shared_lock l(mu_);
    std::vector<Record> out;
    more = false;
    auto bit = by_rev_.find(uid);
    if (bit == by_rev_.end()) return out;
    auto& rm = recs_.at(uid);
    for (auto it = bit->second.upper_bound(since); it != bit->second.end(); ++it) {
      if (out.size() >= limit) { more = true; break; }
      out.push_back(rm.at(it->second.first).at(it->second.second));
    }
    return out;
  }

  // ----- study -----
  size_t add_study(const std::vector<StudyPair>& v, size_t cap) {
    std::unique_lock l(mu_);
    size_t n = 0;
    for (auto& p : v) {
      if (study_.size() >= cap) break;
      Json o = Json::object();
      o.set("op", "study"); o.set("tool", p.tool); o.set("tier", p.tier); o.set("site", p.site);
      o.set("app", p.app); o.set("ref", p.ref); o.set("q", p.q); o.set("skin", p.skin); o.set("day", p.day);
      append(o);
      study_.push_back(p);
      n++;
    }
    return n;
  }
  std::vector<StudyPair> study_all() const { std::shared_lock l(mu_); return study_; }

  size_t journal_bytes() const { std::shared_lock l(mu_); return jbytes_; }

  // Rewrites the journal from live state. Safe to call at any time.
  void compact() {
    std::unique_lock l(mu_);
    std::string tmp = path_ + ".tmp";
    int fd = ::open(tmp.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) throw std::runtime_error("compact: cannot open tmp");
    size_t total = 0;
    auto emit = [&](const Json& o) { total += write_rec(fd, o.dump()); };
    for (auto& kv : users_) {
      const User& u = kv.second;
      Json o = Json::object();
      o.set("op", "user"); o.set("id", u.id); o.set("handle", u.handle); o.set("salt", u.salt_hex);
      o.set("hash", u.hash_hex); o.set("iters", int64_t(u.iters)); o.set("ts", u.created);
      emit(o);
    }
    for (auto& ukv : recs_)
      for (auto& ckv : ukv.second)
        for (auto& rkv : ckv.second) {
          const Record& r = rkv.second;
          Json o = Json::object();
          o.set("op", "rec"); o.set("uid", ukv.first); o.set("c", r.coll); o.set("i", r.id); o.set("d", r.data);
          o.set("del", r.deleted); o.set("rev", int64_t(r.rev)); o.set("ts", r.updated);
          emit(o);
        }
    for (auto& kv : refresh_) {
      Json o = Json::object();
      o.set("op", "refresh"); o.set("h", kv.first); o.set("uid", kv.second.uid); o.set("dev", kv.second.device); o.set("exp", kv.second.exp);
      emit(o);
    }
    for (auto& p : study_) {
      Json o = Json::object();
      o.set("op", "study"); o.set("tool", p.tool); o.set("tier", p.tier); o.set("site", p.site);
      o.set("app", p.app); o.set("ref", p.ref); o.set("q", p.q); o.set("skin", p.skin); o.set("day", p.day);
      emit(o);
    }
    if (::fsync(fd) != 0) { ::close(fd); throw std::runtime_error("compact: fsync"); }
    ::close(fd);
    if (::rename(tmp.c_str(), path_.c_str()) != 0) throw std::runtime_error("compact: rename");
    int dfd = ::open(opt_.dir.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (dfd >= 0) { ::fsync(dfd); ::close(dfd); }
    ::close(fd_);
    fd_ = ::open(path_.c_str(), O_WRONLY | O_APPEND | O_CLOEXEC);
    if (fd_ < 0) throw std::runtime_error("compact: reopen");
    jbytes_ = total;
    garbage_ = 0;
  }

  void maybe_compact() {
    bool need;
    {
      std::shared_lock l(mu_);
      need = jbytes_ > opt_.compact_bytes && garbage_ > 1000;
    }
    if (need) compact();
  }

 private:
  Options opt_;
  std::string path_;
  int fd_ = -1;
  mutable std::shared_mutex mu_;
  size_t jbytes_ = 0, garbage_ = 0;

  std::unordered_map<std::string, User> users_;
  std::unordered_map<std::string, std::string> by_handle_;
  std::unordered_map<std::string, std::unordered_map<std::string, std::unordered_map<std::string, Record>>> recs_;
  std::unordered_map<std::string, std::map<uint64_t, std::pair<std::string, std::string>>> by_rev_;
  std::unordered_map<std::string, Refresh> refresh_;
  std::vector<StudyPair> study_;

  static size_t write_all(int fd, const uint8_t* p, size_t n) {
    size_t done = 0;
    while (done < n) {
      ssize_t w = ::write(fd, p + done, n - done);
      if (w < 0) { if (errno == EINTR) continue; throw std::runtime_error("journal write failed"); }
      done += size_t(w);
    }
    return n;
  }
  static size_t write_rec(int fd, const std::string& payload) {
    uint8_t hdr[8];
    uint32_t len = uint32_t(payload.size()), crc = crc32(reinterpret_cast<const uint8_t*>(payload.data()), payload.size());
    for (int i = 0; i < 4; i++) { hdr[i] = uint8_t(len >> (8 * i)); hdr[4 + i] = uint8_t(crc >> (8 * i)); }
    std::string buf(reinterpret_cast<char*>(hdr), 8);
    buf += payload;
    write_all(fd, reinterpret_cast<const uint8_t*>(buf.data()), buf.size());
    return buf.size();
  }
  void append(const Json& o) {
    size_t n = write_rec(fd_, o.dump());
    if (opt_.fsync_each && ::fdatasync(fd_) != 0) throw std::runtime_error("journal fsync failed");
    jbytes_ += n;
  }

  void apply_user(const User& u) {
    users_[u.id] = u;
    by_handle_[u.handle] = u.id;
  }
  void apply_deluser(const std::string& id) {
    auto it = users_.find(id);
    if (it == users_.end()) return;
    by_handle_.erase(it->second.handle);
    users_.erase(it);
    recs_.erase(id);
    by_rev_.erase(id);
    for (auto r = refresh_.begin(); r != refresh_.end();) r = (r->second.uid == id) ? refresh_.erase(r) : std::next(r);
  }
  void apply_rec(const std::string& uid, const Record& rec) {
    auto uit = users_.find(uid);
    if (uit == users_.end()) return;
    User& u = uit->second;
    auto& cm = recs_[uid][rec.coll];
    auto it = cm.find(rec.id);
    if (it != cm.end()) {
      by_rev_[uid].erase(it->second.rev);
      u.bytes -= it->second.data.size();
    } else {
      u.count++;
    }
    u.bytes += rec.data.size();
    cm[rec.id] = rec;
    by_rev_[uid][rec.rev] = {rec.coll, rec.id};
    if (rec.rev > u.rev) u.rev = rec.rev;
  }

  // Replay rules:
  //  * A partial header, a record that runs past end-of-file, or a bad checksum on the very last record is a torn write
  //    from a crash: the tail is cut off and the rest is kept.
  //  * Anything else wrong (bad checksum with more data after it, absurd length, valid checksum but unreadable payload)
  //    is real corruption. The server refuses to start rather than silently discard later records. With repair=true the
  //    file is copied to journal.log.corrupt-<time> first and the good prefix is kept.
  void replay() {
    int fd = ::open(path_.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;
    struct stat st;
    ::fstat(fd, &st);
    const size_t size = size_t(st.st_size);
    size_t good = 0;
    std::string pl, corrupt;
    while (good < size) {
      uint8_t hdr[8];
      if (size - good < 8) break;  // partial header: torn tail
      if (::pread(fd, hdr, 8, off_t(good)) != 8) { corrupt = "read error"; break; }
      uint32_t len = 0, crc = 0;
      for (int i = 0; i < 4; i++) { len |= uint32_t(hdr[i]) << (8 * i); crc |= uint32_t(hdr[4 + i]) << (8 * i); }
      if (len > (16u << 20)) { corrupt = "implausible record length"; break; }
      if (good + 8 + len > size) break;  // runs past EOF: torn tail
      pl.resize(len);
      if (len && ::pread(fd, &pl[0], len, off_t(good + 8)) != ssize_t(len)) { corrupt = "read error"; break; }
      if (crc32(reinterpret_cast<const uint8_t*>(pl.data()), len) != crc) {
        if (good + 8 + len == size) break;  // last record, bad checksum: torn tail
        corrupt = "checksum mismatch before the end of the journal";
        break;
      }
      try { apply_op(Json::parse(pl)); } catch (const std::exception& e) { corrupt = std::string("unreadable record: ") + e.what(); break; }
      good += 8 + len;
    }
    ::close(fd);
    if (!corrupt.empty()) {
      std::string msg = "journal corrupted at byte " + std::to_string(good) + " of " + std::to_string(size) + " (" + corrupt + ")";
      if (!opt_.repair) throw std::runtime_error(msg + ". Refusing to start. Restore from backup, or start with --repair-journal to keep the good prefix");
      std::string bak = path_ + ".corrupt-" + std::to_string(now_ms());
      std::string cmd = "cp -p '" + path_ + "' '" + bak + "'";
      if (std::system(cmd.c_str()) != 0) throw std::runtime_error("repair: cannot back up the journal");
      std::fprintf(stderr, "journal: %s. Backed up to %s and keeping the first %zu bytes\n", msg.c_str(), bak.c_str(), good);
    }
    if (good != size) {
      std::fprintf(stderr, "journal: truncating %zu -> %zu bytes\n", size, good);
      if (::truncate(path_.c_str(), off_t(good)) != 0) throw std::runtime_error("cannot truncate journal");
    }
    jbytes_ = good;
  }

  void apply_op(const Json& o) {
    std::string op = o.str("op");
    if (op == "user") {
      User u;
      u.id = o.str("id"); u.handle = o.str("handle"); u.salt_hex = o.str("salt"); u.hash_hex = o.str("hash");
      u.iters = uint32_t(o.integer("iters")); u.created = o.integer("ts");
      apply_user(u);
    } else if (op == "deluser") {
      apply_deluser(o.str("id"));
    } else if (op == "rec") {
      Record r;
      r.coll = o.str("c"); r.id = o.str("i"); r.data = o.str("d"); r.deleted = o.boolean("del");
      r.rev = uint64_t(o.integer("rev")); r.updated = o.integer("ts");
      apply_rec(o.str("uid"), r);
    } else if (op == "refresh") {
      Refresh r; r.uid = o.str("uid"); r.device = o.str("dev"); r.exp = o.integer("exp");
      refresh_[o.str("h")] = r;
    } else if (op == "revoke") {
      refresh_.erase(o.str("h"));
    } else if (op == "study") {
      StudyPair p;
      p.tool = o.str("tool"); p.tier = o.str("tier"); p.site = o.str("site");
      p.app = o.num("app"); p.ref = o.num("ref"); p.q = o.num("q"); p.skin = int(o.integer("skin")); p.day = o.integer("day");
      study_.push_back(p);
    } else {
      throw std::runtime_error("unknown op");
    }
  }
};

}  // namespace kp
