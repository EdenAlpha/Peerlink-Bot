#pragma once

#include <stdint.h>
#include "engine_version.h"

struct PeerlinkPreviewProfile {
    uintptr_t flow, scene_task, flow_command_map, match, input_model;
    uintptr_t menu_actor_slot, menu_tick, close_menu, open_menu;
    uintptr_t visual, event_slots, task_manager, task_lock, task_unlock, enqueue_event;
    uintptr_t visual_stop, visual_stop2, rhi, null_vtable;
    uintptr_t route_scene, match_idle_name, map_flow_command, release_string;
    uintptr_t test_pending, dispatch_command, get_context_root, get_context;
    uintptr_t finish_leaf, finish_transition;
    uintptr_t match_hud;
};

static inline const struct PeerlinkPreviewProfile *peerlink_preview_engine_profile(void) {
    static const struct PeerlinkPreviewProfile v1111 = {
        0xa53b6e8, 0xa53b780, 0x99ed5a0, 0xa533ec0, 0xa5bb188,
        0x99e6830, 0x3ac97c8, 0x3ad094c, 0x3ad089c,
        0xa59e1b0, 0xa5fb038, 0x822933c, 0x82298c8, 0x82298d0, 0x8229738,
        0x389d078, 0x389d0f8, 0xa0111f8, 0x93b6e98,
        0x6aa70a8, 0xad3954, 0x6aad540, 0x2f376d4,
        0x6ab0120, 0x8102620, 0x7a87db8, 0x7a58998,
        0x6aa9184, 0x6aa6ec0, 0x16478,
    };
    static const struct PeerlinkPreviewProfile v1120 = {
        0xa7f6438, 0xa7f64d0, 0x9c8b190, 0xa7eec10, 0xa877750,
        0x9c84308, 0x3bcad34, 0x3bd1f1c, 0x3bd1e6c,
        0xa8591c0, 0xa8b8a28, 0x846163c, 0x8461bc8, 0x8461bd0, 0x8461a38,
        0x3997cf4, 0x3997d74, 0xa2cbf38, 0x964db78,
        0x6bf9944, 0xad7831, 0x6bffddc, 0x2f826e4,
        0x6c029bc, 0x8336004, 0x7c46718, 0x7c17290,
        0x6bfba20, 0x6bf975c, 0x16978,
    };
    switch (peerlink_engine_version()) {
        case PEERLINK_ENGINE_1111: return &v1111;
        case PEERLINK_ENGINE_1120: return &v1120;
        default: return 0;
    }
}
