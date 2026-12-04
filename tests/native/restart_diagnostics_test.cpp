#include "diagnostic_journal.h"
#include "engine_version.h"
#include "restart_diagnostics.h"

#include <array>
#include <cassert>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <sys/mman.h>
#include <unistd.h>

namespace {
int engine_version = PEERLINK_ENGINE_1111;

template <typename T>
void write_field(uintptr_t where, T value) {
    std::memcpy(reinterpret_cast<void *>(where), &value, sizeof(value));
}

std::string read_log(const char *name) {
    std::ifstream log(name);
    return {std::istreambuf_iterator<char>(log), std::istreambuf_iterator<char>()};
}
}

int peerlink_engine_version() { return engine_version; }

int main(int argc, char **argv) {
    if (argc == 2) engine_version = std::atoi(argv[1]);
    assert(engine_version == PEERLINK_ENGINE_1111 || engine_version == PEERLINK_ENGINE_1120);
    const bool current = engine_version == PEERLINK_ENGINE_1120;
    constexpr size_t size = 0xa900000;
    void *image = mmap(nullptr, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    assert(image != MAP_FAILED);
    const auto base = reinterpret_cast<uintptr_t>(image);
    const uintptr_t controller = base + 0x1000, core = base + 0x2000;
    const uintptr_t match = base + 0x7000, root = base + 0x8000, world = base + 0x9000;
    const uintptr_t balls = base + 0x10000, ball = base + 0x11000, player = base + 0x12000;
    const uintptr_t cursors = base + 0x20000;
    write_field(base + (current ? 0xa7eec10 : 0xa533ec0), match);
    write_field(base + (current ? 0xa848b98 : 0xa58de28), root);
    write_field(base + (current ? 0xa84b710 : 0xa5909a0) + 0x170, player);
    write_field(controller, base + (current ? 0x9b45b90 : 0x98aedd0));
    write_field(core, base + (current ? 0x9b30aa0 : 0x9899d50));
    write_field(core + 8, 54U);
    write_field(core + 0x3c98, balls);
    write_field(match + 0x138, uint8_t(17));
    write_field(match + 0x2f8, core);
    write_field(root + 0x4d0, world);
    write_field(world + 0x3314, 3U);
    write_field(world + 0x34ac, 5U);
    write_field(world + 0x34b0, 1U);
    write_field(world + 0x41e4, 19U);
    write_field(world + 0x41e8, 255U);
    write_field(world + 0x3350, uint8_t(1));
    if (current) {
        // Decoys catch accidental reuse of the old offsets in the update.
        write_field(world + 0x3314, 99U);
        write_field(world + 0x34ac, 99U);
        write_field(world + 0x36b4, 3U);
        write_field(world + 0x384c, 5U);
        write_field(world + 0x3850, 1U);
        write_field(root + 0x340, cursors);
        for (unsigned slot = 0; slot < 24; ++slot) {
            write_field(cursors + slot * 0xd0 + 8, UINT32_MAX);
            write_field(cursors + slot * 0xd0 + 0x10, UINT32_MAX);
        }
        write_field(cursors + 3 * 0xd0 + 8, 0U);
        write_field(cursors + 3 * 0xd0 + 0x10, 9U);
    }
    write_field(balls, base + (current ? 0x9b30f10 : 0x989a160));
    write_field(balls + 0x30, ball);
    write_field(balls + 0x38, ball);
    write_field(ball + 0x30, 123U);
    write_field(player + 0x5dc, 456U);
    std::array<uint8_t, 24 * 0xb4> slots{};
    slots[8 * 16] = 0xcf;
    slots[12 * 0xb4 + 3 * 16] = 2;
    slots[23 * 0xb4 + 8 * 16] = 0xf8;
    const auto decoded = reinterpret_cast<uintptr_t>(slots.data());

    char directory[] = "/tmp/peerlink-restart-XXXXXX";
    assert(mkdtemp(directory));
    const std::string log = std::string(directory) + "/state.log";
    assert(peerlink_open_restart_journal(log.c_str()));
    assert(peerlink_restart_journal_active());
    for (unsigned frame = 681; frame <= 1081; ++frame) {
        write_field(controller + 0x30, frame);
        write_field(world + 0x3324, frame - 1);
        peerlink_record_restart_frame(base, controller, decoded);
        if (frame == 681) {
            PeerlinkRestartFrame sample{};
            // A pre-dispatch diagnostic frame is not a current-frame sample.
            assert(!peerlink_restart_state_for_frame(controller, frame, &sample));
            peerlink_record_current_restart(base, controller, 0);
            assert(peerlink_restart_state_for_frame(controller, frame, &sample) == current);
            if (current) {
                assert(sample.phase == 3 && sample.kind == 5 && sample.side == 1);
                assert(sample.selectedPlayer == 9U);
            }
            assert(!peerlink_restart_state_for_frame(controller + 8, frame, &sample));
            assert(!peerlink_restart_state_for_frame(controller, frame + 1, &sample));
        }
    }
    peerlink_record_restart_comparison(1053, 23468, 23468);
    peerlink_flush_restart_trace();
    assert(read_log(log.c_str()).find("RESTART_TRACE_FRAME") == std::string::npos);
    peerlink_record_restart_comparison(1080, 26861, 27220);
    PeerlinkRestartFrame frozenSample{};
    assert(!peerlink_restart_state_for_frame(controller, 1081, &frozenSample));
    // A frozen mismatch trace must not recycle an older frame as current.
    peerlink_record_current_restart(base, controller, 0);
    assert(peerlink_restart_state_for_frame(controller, 1081, &frozenSample) == current);
    if (current) {
        write_field(root + 0x4d0, uintptr_t(0));
        peerlink_record_current_restart(base, controller, 0);
        assert(!peerlink_restart_state_for_frame(controller, 1081, &frozenSample));
        write_field(root + 0x4d0, world);
        peerlink_record_current_restart(base, controller, 0);
        assert(peerlink_restart_state_for_frame(controller, 1081, &frozenSample));
        peerlink_clear_current_restart();
        assert(!peerlink_restart_state_for_frame(controller, 1081, &frozenSample));
    }
    write_field(controller + 0x30, 1082U);
    peerlink_record_restart_frame(base, controller, decoded);
    peerlink_record_restart_comparison(1107, 23603, 23284);
    peerlink_flush_restart_trace();
    const std::string output = read_log(log.c_str());
    assert(output.find("frame=1080 lastAgreement=1053 localValue=26861 peerValue=27220 capturedFrames=384 firstCommandFrame=698 lastCommandFrame=1081") != std::string::npos);
    const std::string expected = current ?
        "commandFrame=698 outer=17 worldPresent=1 simFrame=4294967295 phase=3 restartKind=5 kickers=255,255 kickerFlags=255,255 worldAuxKnown=0" :
        "commandFrame=698 outer=17 worldPresent=1 simFrame=697 phase=3 restartKind=5 kickers=19,255 kickerFlags=1,0 worldAuxKnown=1";
    assert(output.find(expected) != std::string::npos);
    assert(output.find("ballPresent=1 presentMask=1 commands=[0/8/79,12/3/2] ballBits=[123,0,0,0,0,0] positionBits=[456,0,0,") != std::string::npos);
    assert(output.find("commandFrame=1082") == std::string::npos);
    assert(output.find("RESTART_TRACE_COMPLETE frames=384") != std::string::npos);
    peerlink_flush_restart_trace();
    assert(output == read_log(log.c_str()));
    assert(unlink(log.c_str()) == 0 && rmdir(directory) == 0);
    assert(munmap(image, size) == 0);
}
