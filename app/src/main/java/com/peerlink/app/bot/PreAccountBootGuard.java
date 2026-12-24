package com.peerlink.app.bot;

/** Keeps a pre-account engine boot confined to a fresh, disposable lab process. */
public final class PreAccountBootGuard {
    private boolean attempted;

    public synchronized boolean claim(boolean labEnabled, boolean processIsFresh) {
        if (!labEnabled || !processIsFresh || attempted) return false;
        attempted = true;
        return true;
    }

    /** Native state from the probe must not be reused for a normal match. */
    public synchronized boolean blocksMatchPreparation() {
        return attempted;
    }
}
