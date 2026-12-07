package com.example.securechat.gui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SessionGuardTest {
    @Test void staleCallbacksIgnoredAfterLogout() {
        SessionGuard sessions = new SessionGuard();
        List<String> delivered = new ArrayList<>();

        Consumer<Runnable> first = sessions.begin();
        first.accept(() -> delivered.add("first while current"));
        sessions.end();
        first.accept(() -> delivered.add("first after logout"));
        Consumer<Runnable> second = sessions.begin();
        first.accept(() -> delivered.add("first after the next login"));
        second.accept(() -> delivered.add("second while current"));

        assertEquals(List.of("first while current", "second while current"), delivered);
    }
}
