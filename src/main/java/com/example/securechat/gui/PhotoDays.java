package com.example.securechat.gui;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Groups album photos into the day sections of the profile timeline; no UI dependency. */
public final class PhotoDays {
    /** How every date is shown on the profile page. */
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public record Day(String label, List<ChatState.SharedFile> files) {
        public Day { files = List.copyOf(files); }
    }

    private PhotoDays() { }

    /** Newest day first and newest photo first within a day, with days taken in {@code zone}. */
    public static List<Day> group(List<ChatState.SharedFile> files, LocalDate today, ZoneId zone) {
        Map<LocalDate, List<ChatState.SharedFile>> byDate = new LinkedHashMap<>();
        files.stream()
                .sorted(Comparator.comparingLong(ChatState.SharedFile::timestamp).reversed())
                .forEach(file -> byDate.computeIfAbsent(
                        LocalDate.ofInstant(Instant.ofEpochMilli(file.timestamp()), zone),
                        unused -> new ArrayList<>()).add(file));
        return byDate.entrySet().stream()
                .map(day -> new Day(label(day.getKey(), today), day.getValue()))
                .toList();
    }

    private static String label(LocalDate date, LocalDate today) {
        if (date.equals(today)) return "Hôm nay";
        if (date.equals(today.minusDays(1))) return "Hôm qua";
        return DATE.format(date);
    }
}
