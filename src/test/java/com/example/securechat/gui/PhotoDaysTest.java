package com.example.securechat.gui;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhotoDaysTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);

    private static ChatState.SharedFile photo(String id, String localTime) {
        long timestamp = LocalDateTime.parse(localTime).atZone(ZONE).toInstant().toEpochMilli();
        return new ChatState.SharedFile(id, id + ".png", "image/png", 1, "image", "an", timestamp, null);
    }

    private static List<String> labels(List<PhotoDays.Day> days) {
        return days.stream().map(PhotoDays.Day::label).toList();
    }

    private static List<String> ids(PhotoDays.Day day) {
        return day.files().stream().map(ChatState.SharedFile::fileId).toList();
    }

    @Test void labelsTodayYesterdayAndDates() {
        var days = PhotoDays.group(List.of(photo("a", "2026-12-07T09:00:00"), photo("b", "2026-12-06T09:00:00"),
                photo("c", "2026-12-05T09:00:00")), TODAY, ZONE);
        assertEquals(List.of("Hôm nay", "Hôm qua", "05/12/2026"), labels(days));
    }

    @Test void newestFirstAcrossAndWithinDays() {
        var days = PhotoDays.group(List.of(photo("old", "2026-12-01T08:00:00"), photo("early", "2026-12-07T07:00:00"),
                photo("late", "2026-12-07T21:00:00")), TODAY, ZONE);
        assertEquals(List.of("Hôm nay", "01/12/2026"), labels(days));
        assertEquals(List.of("late", "early"), ids(days.get(0)));
        assertEquals(List.of("old"), ids(days.get(1)));
    }

    @Test void midnightBoundary() {
        var days = PhotoDays.group(List.of(photo("before", "2026-12-06T23:59:00"),
                photo("after", "2026-12-07T00:01:00")), TODAY, ZONE);
        assertEquals(List.of("Hôm nay", "Hôm qua"), labels(days));
        assertEquals(List.of("after"), ids(days.get(0)));
        assertEquals(List.of("before"), ids(days.get(1)));
    }

    @Test void emptyGivesNoDays() {
        assertTrue(PhotoDays.group(List.of(), TODAY, ZONE).isEmpty());
    }
}
