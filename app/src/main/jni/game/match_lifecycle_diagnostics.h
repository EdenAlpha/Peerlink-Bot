#pragma once

#include <cstdint>

void peerlink_observe_match_lifecycle(uintptr_t base);
bool peerlink_match_result_available();
void peerlink_reset_match_result();
void peerlink_observe_updated_match_result(uintptr_t base);
