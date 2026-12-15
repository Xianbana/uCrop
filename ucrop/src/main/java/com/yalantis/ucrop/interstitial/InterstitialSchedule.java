package com.yalantis.ucrop.interstitial;

import androidx.annotation.Nullable;

import com.yalantis.ucrop.util.StringCrypt;

import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class InterstitialSchedule {
    static final String BEIJING_ZONE_ID = Objects.requireNonNull(StringCrypt.StringDec("W3u+U18cqg5P5lzgNA=="));
    private static final TimeZone BEIJING_TIME_ZONE = TimeZone.getTimeZone(BEIJING_ZONE_ID);
    // Include legacy aliases returned by older Android releases.
    private static final List<String> MAINLAND_TIME_ZONES = Arrays.asList(
            BEIJING_ZONE_ID,
            Objects.requireNonNull(StringCrypt.StringDec("W3u+U18asBpM8F0=")),
            Objects.requireNonNull(StringCrypt.StringDec("W3u+U18MqgBP5kXoM8Q=")),
            Objects.requireNonNull(StringCrypt.StringDec("W3u+U18MqhpP5l/oM8Q=")),
            Objects.requireNonNull(StringCrypt.StringDec("W3u+U18Hox1D6Fo=")),
            Objects.requireNonNull(StringCrypt.StringDec("W3u+U18EoxxJ5lXz")),
            Objects.requireNonNull(StringCrypt.StringDec("SlqU")));
    private static final String TIME_FORMAT = "([01][0-9]|2[0-3]):([0-5][0-9])";
    private static final Pattern SHOW_TIME_FORMAT = Pattern.compile(TIME_FORMAT + "-" + TIME_FORMAT);

    private final int startMinute;
    private final int endMinute;

    private InterstitialSchedule(int startMinute, int endMinute) {
        this.startMinute = startMinute;
        this.endMinute = endMinute;
    }

    static boolean isMainlandChinaTimeZone(String zoneId) {
        return MAINLAND_TIME_ZONES.contains(zoneId);
    }

    @Nullable
    static InterstitialSchedule parse(String showTime) {
        Matcher match = SHOW_TIME_FORMAT.matcher(showTime);
        if (!match.matches()) return null;

        int start = Integer.parseInt(match.group(1)) * 60 + Integer.parseInt(match.group(2));
        int end = Integer.parseInt(match.group(3)) * 60 + Integer.parseInt(match.group(4));
        return start == end ? null : new InterstitialSchedule(start, end);
    }

    static int beijingDate(long timeMillis) {
        Calendar beijing = beijingCalendar(timeMillis);
        return beijing.get(Calendar.YEAR) * 10000 + (beijing.get(Calendar.MONTH) + 1) * 100
                + beijing.get(Calendar.DAY_OF_MONTH);
    }

    private static Calendar beijingCalendar(long timeMillis) {
        Calendar beijing = Calendar.getInstance(BEIJING_TIME_ZONE, Locale.ROOT);
        beijing.setTimeInMillis(timeMillis);
        return beijing;
    }

    boolean contains(long timeMillis) {
        Calendar beijing = beijingCalendar(timeMillis);
        int minute = beijing.get(Calendar.HOUR_OF_DAY) * 60 + beijing.get(Calendar.MINUTE);
        if (startMinute < endMinute) {
            return minute >= startMinute && minute < endMinute;
        }
        return minute >= startMinute || minute < endMinute;
    }

    long nextEnd(long timeMillis) {
        Calendar end = beijingCalendar(timeMillis);
        end.set(Calendar.HOUR_OF_DAY, endMinute / 60);
        end.set(Calendar.MINUTE, endMinute % 60);
        end.set(Calendar.SECOND, 0);
        end.set(Calendar.MILLISECOND, 0);
        if (end.getTimeInMillis() <= timeMillis) end.add(Calendar.DAY_OF_MONTH, 1);
        return end.getTimeInMillis();
    }
}
