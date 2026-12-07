package com.example.securechat.gui;

import java.util.function.Consumer;

/**
 * Tracks which login session is current, so late callbacks of an older connection never reach a newer view.
 * Not thread-safe: use it from the FX thread only.
 */
final class SessionGuard {
    private int current;

    /** Starts a session; the returned gate runs an action only while that session is still the current one. */
    Consumer<Runnable> begin() {
        int session = ++current;
        return action -> { if (session == current) action.run(); };
    }

    /** Ends the current session (logout or application stop). */
    void end() { current++; }
}
