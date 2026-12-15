package com.yalantis.ucrop.interstitial;

import org.junit.Test;

import java.time.Instant;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class InterstitialScheduleTest {
    @Test public void blocksExactlyTheMainlandTimeZonesUsedByPureMusic() {
        String[] blocked = {"Asia/Shanghai", "Asia/Urumqi", "Asia/Chongqing", "Asia/Chungking",
                "Asia/Harbin", "Asia/Kashgar", "PRC"};
        for (String id : blocked) assertTrue(id, InterstitialSchedule.isMainlandChinaTimeZone(id));
        assertFalse(InterstitialSchedule.isMainlandChinaTimeZone("Asia/Singapore"));
        assertFalse(InterstitialSchedule.isMainlandChinaTimeZone("GMT+08:00"));
    }

    @Test public void beijingWindowCrossesMidnightAndExcludesTheEnd() {
        InterstitialSchedule schedule = InterstitialSchedule.parse("23:00-07:00");
        assertNotNull(schedule);
        assertFalse(schedule.contains(time("2026-11-30T14:59:59Z")));
        assertTrue(schedule.contains(time("2026-11-30T15:00:00Z")));
        assertTrue(schedule.contains(time("2026-11-30T16:00:00Z")));
        assertTrue(schedule.contains(time("2026-11-30T22:59:59Z")));
        assertFalse(schedule.contains(time("2026-11-30T23:00:00Z")));
        assertEquals(time("2026-11-30T23:00:00Z"), schedule.nextEnd(time("2026-11-30T15:00:00Z")));
        assertEquals(time("2026-11-30T23:00:00Z"), schedule.nextEnd(time("2026-11-30T22:59:59Z")));
    }

    @Test public void beijingWindowCanStartAndEndOnTheSameDay() {
        InterstitialSchedule schedule = InterstitialSchedule.parse("09:30-10:15");
        assertNotNull(schedule);
        assertFalse(schedule.contains(time("2026-11-30T01:29:59Z")));
        assertTrue(schedule.contains(time("2026-11-30T01:30:00Z")));
        assertTrue(schedule.contains(time("2026-11-30T02:14:59Z")));
        assertFalse(schedule.contains(time("2026-11-30T02:15:00Z")));
        assertEquals(time("2026-11-30T02:15:00Z"), schedule.nextEnd(time("2026-11-30T01:30:00Z")));
    }

    @Test public void deviceTimeZoneDoesNotShiftBeijingWindow() {
        TimeZone previous = TimeZone.getDefault();
        InterstitialSchedule schedule = InterstitialSchedule.parse("23:00-07:00");
        assertNotNull(schedule);
        try {
            for (String id : new String[]{"America/Los_Angeles", "Europe/Berlin", "Asia/Singapore"}) {
                TimeZone.setDefault(TimeZone.getTimeZone(id));
                assertFalse(id, schedule.contains(time("2026-11-30T14:59:59Z")));
                assertTrue(id, schedule.contains(time("2026-11-30T15:00:00Z")));
                assertTrue(id, schedule.contains(time("2026-11-30T22:59:59Z")));
                assertFalse(id, schedule.contains(time("2026-11-30T23:00:00Z")));
            }
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test public void rejectsInvalidOrEmptyWindows() {
        for (String value : new String[]{"", "23:00", "23:00-23:00", "24:00-07:00",
                "23:00-07:60", "23:00-7:00"}) {
            assertNull(value, InterstitialSchedule.parse(value));
        }
    }

    private static long time(String value) {
        return Instant.parse(value).toEpochMilli();
    }
}
