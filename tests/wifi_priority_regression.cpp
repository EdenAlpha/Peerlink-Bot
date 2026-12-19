// Host test with fake priority responses and then all four production loops
// on local sockets. No root, Android device or network connection required.
#include "../app/src/main/jni/peerlink_backend.cpp"
#include <iostream>
#include <set>

static int checks = 0, failures = 0;
static void check(bool ok, const char *what) {
    ++checks;
    if (!ok) ++failures;
    std::cout << (ok ? "PASS " : "FAIL ") << what << '\n';
}

int main() {
    using packet_priority::Reading;
    std::vector<int> writes;
    auto attempt = [&](Reading first, Reading second, int e1 = 0, int e2 = 0) {
        writes.clear();
        return packet_priority::apply([&](int value) {
            writes.push_back(value);
            return writes.size() == 1 ? e1 : e2;
        }, [&] { return writes.size() == 1 ? first : second; });
    };
    auto r = attempt({-16, 0}, {0, 0});
    check(writes == std::vector<int>{-16} && !r.tried_fallback &&
          r.report("test", 1).find("actualNice=-16 result=target") != std::string::npos,
          "verified target stops immediately");
    r = attempt({0, 0}, {-8, 0}, EACCES);
    check(writes == std::vector<int>{-16,-8} && r.actual.is(-8) &&
          r.report("test", 2).find("actualNice=-8 result=fallback") != std::string::npos,
          "target denied, fallback verified");
    r = attempt({-10, 0}, {-8, 0});
    check(r.tried_fallback && r.primary.is(-10) && r.actual.is(-8),
          "success with wrong readback still tries fallback");
    r = attempt({-1, EPERM}, {-8, 0});
    check(r.tried_fallback && r.actual.is(-8), "unreadable target triggers fallback");
    r = attempt({0, 0}, {0, 0}, EACCES, EPERM);
    check(r.report("test", 3).find("actualNice=0 result=other") != std::string::npos &&
          r.report("test", 3).find("fallbackSetErrno=") != std::string::npos,
          "both requests denied, no false success");
    r = attempt({0, 0}, {-1, ESRCH});
    check(r.report("test", 4).find("actualNice=unknown result=unverified") != std::string::npos,
          "failed final read is explicit");
    r = attempt({-16, 0}, {-8, 0}, EPERM);
    check(!r.tried_fallback && r.actual.is(-16), "already at target avoids demotion");
    r = attempt({-1, 0}, {-1, 0}, EPERM, EPERM);
    check(r.actual.text() == "-1", "valid negative one is a priority");
    auto s = std::make_unique<BackendState>();
    JavaVM vm; vm.enable_host_thread = true; s->jvm = &vm;
    int peer[2], tun[2];
    if (socketpair(AF_UNIX, SOCK_DGRAM | SOCK_NONBLOCK, 0, peer) ||
        socketpair(AF_UNIX, SOCK_DGRAM | SOCK_NONBLOCK, 0, tun)) return 2;
    s->peer_fd = peer[0]; s->tun_fd = tun[0];
    s->stop_fd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    if (s->stop_fd < 0) return 2;
    s->running = true;
    const auto caller = packet_priority::read(0);
    std::thread threads[]{std::thread(peer_tx_loop, s.get()), std::thread(peer_rx_loop, s.get()),
                          std::thread(tun_reader_loop, s.get()), std::thread(tun_inject_loop, s.get())};
    for (int i = 0; i < 2000; ++i) {
        { std::lock_guard<std::mutex> hold(s->hot_tids_mutex);
          if (s->packet_workers.size() == 4) break; }
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    const auto inspect = [&] {
        std::lock_guard<std::mutex> hold(s->hot_tids_mutex);
        std::set<int> tids;
        std::set<std::string> names;
        for (auto &w : s->packet_workers) {
            tids.insert(w.tid);
            names.insert(w.name);
            check(w.last.is(getpriority(PRIO_PROCESS, w.tid)) && w.tid != gettid(),
                  "worker readback matches independent OS query");
        }
        check(tids.size() == 4 && names == std::set<std::string>{
                "peer_tx_loop","peer_rx_loop","tun_inject_loop","tun_reader_loop"},
              "all four workers registered with unique IDs");
        return tids.size() == 4;
    };
    if (inspect()) {
        const auto reports = [&] {
            std::lock_guard<std::mutex> l(s->file_log_mutex);
            std::string lines;
            for (auto &entry : s->deferred_file_logs)
                if (!entry.file_only) lines += entry.message + "\n";
            return lines;
        };
        auto lines = reports();
        for (auto &w : s->packet_workers) {
            const auto key = std::string("[WIFI-PRIORITY] start thread=") + w.name +
                " tid=" + std::to_string(w.tid) + " requestedNice=-16 actualNice=" + w.last.text();
            check(lines.find(key) != std::string::npos && lines.find(key) == lines.rfind(key),
                  "exactly one visible startup report with actual priority");
        }
        check_packet_priorities(s.get(), 0);
        const auto summary = reports();
        std::cout << summary;
        check(summary.find("[WIFI-PRIORITY] check") != std::string::npos, "live snapshot recorded");
        s->packet_workers[0].last = {-1, ESRCH}; // simulate previous read failure
        check_packet_priorities(s.get(), 4'999'999'999ULL);
        check(reports() == summary, "no poll before five seconds");
        check_packet_priorities(s.get(), 5'000'000'000ULL);
        check(reports().find("previousNice=unknown") != std::string::npos, "change logged at next poll");
        check_packet_priorities(s.get(), 60'000'000'000ULL);
        const auto all = reports();
        check(all.find("[WIFI-PRIORITY] check") != all.rfind("[WIFI-PRIORITY] check"),
              "minute readback logged even without changes");
    }
    request_backend_stop(s.get());
    for (auto &t : threads) t.join();
    for (int fd : {peer[0],peer[1],tun[0],tun[1]}) close(fd);
    check(packet_priority::read(0).is(caller.nice), "caller priority unchanged");
    std::cout << "SUMMARY checks=" << checks << " failures=" << failures << '\n';
    return failures ? 1 : 0;
}
