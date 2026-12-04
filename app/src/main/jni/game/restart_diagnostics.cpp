#include "restart_diagnostics.h"
#include "match_diagnostic_layout.h"
#include "diagnostic_journal.h"
#include "restart_layout.h"

#include <array>
#include <atomic>
#include <cstring>
#include <mutex>
#include <string>

namespace {
constexpr size_t kHistoryFrames = 384; // Just over 14 seconds at 27 synchronized frames/s.
constexpr unsigned kPlayerCount = 22, kSeatCount = 24, kCommandsPerSeat = 11;
constexpr unsigned kSeatBytes = 0xb4, kCommandBytes = 0x10;
constexpr uint32_t kUnknown = 255;

struct Frame {
    uint32_t number = 0, missing = 0, ahead = 0, present = 0;
    uint32_t outer = 0, simulationFrame = UINT32_MAX, phase = kUnknown, restartKind = kUnknown;
    uint32_t firstKicker = kUnknown, secondKicker = kUnknown;
    uint32_t restartSide = kUnknown;
    uint32_t firstKickerFlag = kUnknown, secondKickerFlag = kUnknown;
    bool worldAuxKnown = false;
    bool worldPresent = false, ballPresent = false;
    std::array<uint32_t, 6> ballBits{}; // Raw native position and velocity.
    std::array<uint32_t, kPlayerCount * 3> positionBits{};
    std::array<uint8_t, kSeatCount * kCommandsPerSeat> commands{};
};
static_assert(sizeof(Frame) * kHistoryFrames <= 256 * 1024);

std::mutex historyLock;
std::array<Frame, kHistoryFrames> history;
size_t nextFrame = 0, frameCount = 0;
uint32_t lastAgreement = 0, mismatchFrame = 0;
uint16_t localCheck = 0, peerCheck = 0;
// The first mismatch freezes the history. The host snapshot thread writes it.
std::atomic<bool> frozen{false};
std::atomic<bool> pending{false};

struct CurrentFrame {
    uintptr_t controller = 0;
    uint32_t number = 0;
    bool worldPresent = false;
    PeerlinkRestartFrame value{kUnknown, kUnknown, kUnknown, kUnknown};
};
std::mutex currentLock;
CurrentFrame currentFrame;
uint32_t currentCount = 0;

uintptr_t pointer(uintptr_t address) { return *reinterpret_cast<const uintptr_t *>(address); }
uint32_t word(uintptr_t address) { return *reinterpret_cast<const uint32_t *>(address); }
uint8_t byte(uintptr_t address) { return *reinterpret_cast<const uint8_t *>(address); }

uint32_t kicker(uintptr_t field) {
    const auto player = word(field);
    return player < kPlayerCount ? player : kUnknown;
}

template <size_t N>
void append_words(std::string &line, const std::array<uint32_t, N> &words) {
    line += '[';
    for (size_t i = 0; i < N; ++i) {
        if (i) line += ',';
        line += std::to_string(words[i]);
    }
    line += ']';
}

void append_commands(std::string &line, const Frame &frame) {
    line += '[';
    bool first = true;
    for (unsigned seat = 0; seat < kSeatCount; ++seat) {
        for (unsigned part = 0; part < kCommandsPerSeat; ++part) {
            const unsigned type = frame.commands[seat * kCommandsPerSeat + part];
            if (!type) continue;
            if (!first) line += ',';
            first = false;
            line += std::to_string(seat) + '/' + std::to_string(part) + '/' + std::to_string(type);
        }
    }
    line += ']';
}
} // namespace

void peerlink_record_restart_frame(uintptr_t base, uintptr_t controller, uintptr_t decoded_slots) {
    if (!base || !controller || !decoded_slots || !peerlink_restart_journal_active() ||
        frozen.load(std::memory_order_acquire)) return;
    const auto *layout = peerlink::match_diagnostic_layout(peerlink_engine_version());
    if (!layout || pointer(controller) != base + layout->controller_vtable) return;
    const uintptr_t match = pointer(base + layout->match);
    const uint32_t outer = match ? byte(match + 0x138) : 0;
    if (outer != 17 && outer != 20) return;
    const uintptr_t core = match ? pointer(match + 0x2f8) : 0;
    if (!core || pointer(core) != base + layout->core_vtable || word(core + 8) != 54) return;

    Frame frame;
    frame.number = word(controller + 0x30);
    if (!frame.number) return;
    frame.missing = word(controller + 0x28);
    frame.ahead = word(controller + 0x2c);
    frame.outer = outer;
    // The controller-mode selector (6fa40f8) reads this world through
    // 72c3e80. Log the two native kicker gates separately from ball ownership.
    const auto *restart = peerlink::restart_layout(peerlink_engine_version());
    const uintptr_t root = pointer(base + layout->simulation);
    const uintptr_t world = root && restart ? pointer(root + restart->world) : 0;
    if (world && restart) {
        frame.worldPresent = true;
        frame.phase = word(world + restart->phase);
        frame.restartKind = word(world + restart->kind);
        frame.restartSide = word(world + restart->side);
        // These extra fields are pinned only for 11.1.1. They moved in 11.2;
        // recording the old offsets as if they were real would mislead a trace.
        if (peerlink_engine_version() == PEERLINK_ENGINE_1111) {
            frame.worldAuxKnown = true;
            frame.simulationFrame = word(world + 0x3324);
            frame.firstKicker = kicker(world + 0x41e4);
            frame.secondKicker = kicker(world + 0x41e8);
            frame.firstKickerFlag = byte(world + 0x3350);
            frame.secondKickerFlag = byte(world + 0x3351);
        }
    }
    const uintptr_t balls = pointer(core + 0x3c98);
    if (balls && pointer(balls) == base + layout->ball_vtable) {
        const uintptr_t ball = pointer(balls + 0x30);
        const uint32_t slot = word(balls + 0xc);
        if (ball && slot < 8 && pointer(balls + 0x38 + slot * 8) == ball) {
            frame.ballPresent = true;
            std::memcpy(frame.ballBits.data(), reinterpret_cast<const void *>(ball + 0x30), sizeof(frame.ballBits));
        }
    }
    for (unsigned i = 0; i < kPlayerCount; ++i) {
        const uintptr_t player = pointer(base + layout->player_bank + 0x170 + i * 8);
        if (!player) continue;
        frame.present |= 1U << i;
        std::memcpy(frame.positionBits.data() + i * 3, reinterpret_cast<const void *>(player + 0x5dc), 12);
    }
    for (unsigned seat = 0; seat < kSeatCount; ++seat) {
        for (unsigned part = 0; part < kCommandsPerSeat; ++part) {
            const auto header = byte(decoded_slots + seat * kSeatBytes + part * kCommandBytes);
            // Same type decoding as 6b02fe0. Record only command kinds,
            // with seat and record indices, including the 0x4f check (79).
            frame.commands[seat * kCommandsPerSeat + part] = header < 0xf8 ? header & 0x7f : 0;
        }
    }

    std::lock_guard<std::mutex> lock(historyLock);
    if (frozen.load(std::memory_order_relaxed)) return;
    history[nextFrame] = frame;
    nextFrame = (nextFrame + 1) % kHistoryFrames;
    if (frameCount < kHistoryFrames) ++frameCount;
}

void peerlink_clear_current_restart() {
    std::lock_guard<std::mutex> lock(currentLock);
    currentFrame = {};
}

void peerlink_record_current_restart(uintptr_t base, uintptr_t controller, uint32_t localPad) {
    CurrentFrame sample;
    if (base && controller && peerlink_engine_version() == PEERLINK_ENGINE_1120) {
        const auto &layout = peerlink::kMatchDiagnostic1120;
        const auto &restart = peerlink::kRestart1120;
        const uintptr_t match = pointer(base + layout.match);
        const auto outer = match ? byte(match + 0x138) : 0;
        const uintptr_t core = match ? pointer(match + 0x2f8) : 0;
        if ((outer == 17 || outer == 20) && pointer(controller) == base + layout.controller_vtable &&
            core && pointer(core) == base + layout.core_vtable && word(core + 8) == 54) {
            sample.controller = controller;
            sample.number = word(controller + 0x30);
            const uintptr_t root = pointer(base + layout.simulation);
            const uintptr_t world = root ? pointer(root + restart.world) : 0;
            if (world && sample.number) {
                sample.worldPresent = true;
                sample.value.phase = word(world + restart.phase);
                sample.value.kind = word(world + restart.kind);
                sample.value.side = word(world + restart.side);
            }
            if (root && localPad < 4) {
                const uintptr_t cursors = pointer(root + 0x340);
                if (cursors) for (unsigned i = 0; i < 24; ++i) {
                    const uintptr_t cursor = cursors + i * 0xd0;
                    if (word(cursor + 8) != localPad) continue;
                    const auto player = word(cursor + 0x10);
                    if (player < kPlayerCount) sample.value.selectedPlayer = player;
                    break;
                }
            }
        }
    }
    std::lock_guard<std::mutex> lock(currentLock);
    currentFrame = sample;
    ++currentCount;
}

bool peerlink_restart_state_for_frame(uintptr_t controller, uint32_t frame, PeerlinkRestartFrame *out) {
    if (!controller || !frame || !out) return false;
    std::lock_guard<std::mutex> lock(currentLock);
    if (currentFrame.controller != controller || currentFrame.number != frame || !currentFrame.worldPresent) return false;
    *out = currentFrame.value;
    return true;
}

#ifdef PEERLINK_ENGINE_LAB
PeerlinkRestartCacheInfo peerlink_restart_cache_info(uintptr_t controller) {
    std::lock_guard<std::mutex> lock(currentLock);
    PeerlinkRestartCacheInfo info{currentCount, currentFrame.number, currentFrame.worldPresent,
                                  controller && currentFrame.controller == controller,
                                  frozen.load(std::memory_order_relaxed)};
    return info;
}
#endif

void peerlink_record_restart_comparison(uint32_t frame, uint16_t local, uint16_t peer) {
    if (!peerlink_restart_journal_active() || frozen.load(std::memory_order_acquire)) return;
    std::lock_guard<std::mutex> lock(historyLock);
    if (frozen.load(std::memory_order_relaxed)) return;
    if (local == peer) {
        if (frame > lastAgreement) lastAgreement = frame;
        return;
    }
    mismatchFrame = frame;
    localCheck = local;
    peerCheck = peer;
    frozen.store(true, std::memory_order_release);
    pending.store(true, std::memory_order_release);
}

void peerlink_flush_restart_trace() {
    if (!pending.exchange(false, std::memory_order_acquire)) return;
    // No producer writes after the first mismatch has frozen this buffer.
    const size_t oldest = (nextFrame + kHistoryFrames - frameCount) % kHistoryFrames;
    peerlink_restart_journal("RESTART_TRACE_FIRST_MISMATCH frame=%u lastAgreement=%u localValue=%u peerValue=%u "
        "capturedFrames=%zu firstCommandFrame=%u lastCommandFrame=%u stage=before_command_dispatch commandEncoding=seat/record/type",
        mismatchFrame, lastAgreement, unsigned(localCheck), unsigned(peerCheck), frameCount,
        frameCount ? history[oldest].number : 0, frameCount ? history[(nextFrame + kHistoryFrames - 1) % kHistoryFrames].number : 0);
    std::string details;
    details.reserve(2048);
    for (size_t i = 0; i < frameCount; ++i) {
        const Frame &frame = history[(oldest + i) % kHistoryFrames];
        details = "commands=";
        append_commands(details, frame);
        details += " ballBits=";
        append_words(details, frame.ballBits);
        details += " positionBits=";
        append_words(details, frame.positionBits);
        peerlink_restart_journal("RESTART_TRACE_FRAME commandFrame=%u outer=%u worldPresent=%u simFrame=%u "
            "phase=%u restartKind=%u kickers=%u,%u kickerFlags=%u,%u worldAuxKnown=%u restartSide=%u missingMask=%u aheadMask=%u "
            "ballPresent=%u presentMask=%u %s", frame.number, frame.outer, unsigned(frame.worldPresent),
            frame.simulationFrame, frame.phase, frame.restartKind, frame.firstKicker, frame.secondKicker,
            frame.firstKickerFlag, frame.secondKickerFlag, unsigned(frame.worldAuxKnown), frame.restartSide,
            frame.missing, frame.ahead, unsigned(frame.ballPresent),
            frame.present, details.c_str());
    }
    peerlink_restart_journal("RESTART_TRACE_COMPLETE frames=%zu", frameCount);
}
