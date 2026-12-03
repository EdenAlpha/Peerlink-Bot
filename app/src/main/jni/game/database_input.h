#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

uint32_t peerlink_game_database_stage(uintptr_t base);
bool peerlink_game_database_has_stadiums(uintptr_t base);
long peerlink_game_database_input(uintptr_t base, const char *directory);

#ifdef __cplusplus
}
#endif
