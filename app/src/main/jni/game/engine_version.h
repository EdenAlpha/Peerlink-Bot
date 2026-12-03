#pragma once

#ifdef __cplusplus
extern "C" {
#endif

enum PeerlinkEngineVersion {
    PEERLINK_ENGINE_1111 = 1111,
    PEERLINK_ENGINE_1120 = 1120,
};

// Report the version of the pinned engine mapped in this bot process.
int peerlink_engine_version(void);

#ifdef __cplusplus
}
#endif
