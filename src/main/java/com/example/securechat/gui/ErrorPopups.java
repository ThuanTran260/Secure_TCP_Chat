package com.example.securechat.gui;

import java.util.HashSet;
import java.util.Set;

/** Remembers which error texts are on screen so each is shown once at a time. FX thread only. */
final class ErrorPopups {
    private final Set<String> showing = new HashSet<>();

    /** True when no popup with this text is showing; the caller must then show one. */
    boolean tryOpen(String text) { return showing.add(text); }

    void closed(String text) { showing.remove(text); }
}
