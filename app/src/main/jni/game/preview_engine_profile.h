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
        0xa7f8838, 0xa7f88d0, 0x9c8d5b0, 0xa7f1010, 0xa879b50,
        0x9c86728, 0x3bc9734, 0x3bd091c, 0x3bd086c,
        0xa85b5c0, 0xa8bae28, 0x846385c, 0x8463de8, 0x8463df0, 0x8463c58,
        0x39966f0, 0x3996770, 0xa2ce338, 0x964ff98,
        0x6bfbaf4, 0xad7c09, 0x6c01f8c, 0x2f8367c,
        0x6c04b6c, 0x8338224, 0x7c488d4, 0x7c1944c,
        0x6bfdbd0, 0x6bfb90c, 0x16978,
    };
    switch (peerlink_engine_version()) {
        case PEERLINK_ENGINE_1111: return &v1111;
        case PEERLINK_ENGINE_1121: return &v1120;
        default: return 0;
    }
}
