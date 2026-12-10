package com.gathin.tvhome;

import java.io.File;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * wallpaper_moods: which group of a rotating wallpaper collection fits the time of day. Morning from sunrise to noon,
 * evening until half an hour after sunset, night the rest. The sun is the one at config.xml's latitude and longitude,
 * worked out offline by {@link Sun} as the sky does, or 07:00 and 18:30 without a place. A group that is missing, or
 * has none of the collection's pictures, falls back to the whole collection.
 */
final class WallpaperMood {
    static final String MORNING = "morning", EVENING = "evening", NIGHT = "night";
    static final String[] ALL = {MORNING, EVENING, NIGHT};
    /**
     * Not a time of day: the photos added from the TV's storage (MediaImports) that no group names. They fit any
     * time, so they join whichever group is on; a group with none of its own pictures still falls back to all.
     */
    static final String ANY = "any";
    /** Sunrise and sunset in minutes of the day, without a place (or where the sun does not rise or set that day). */
    static final int DEFAULT_SUNRISE = 7 * 60, DEFAULT_SUNSET = 18 * 60 + 30;
    private static final int NOON = 12 * 60;
    /** Evening lasts this long after sunset, while the sky still glows. */
    private static final int DUSK_MINUTES = 30;

    private WallpaperMood() {
    }

    /** The mood at this minute of the day, for a sunrise and sunset in minutes of the day. */
    static String timeOfDay(int minute, int sunrise, int sunset) {
        if (minute >= sunrise && minute < NOON) return MORNING;
        if (minute >= NOON && minute < sunset + DUSK_MINUTES) return EVENING;
        return NIGHT;
    }

    /** That day's {sunrise, sunset} at config.xml's latitude and longitude; the defaults when either is unusable. */
    static int[] sun(LocalDate day, String latitude, String longitude, ZoneId zone) {
        int[] times = null;
        try {
            if (!latitude.trim().isEmpty() && !longitude.trim().isEmpty()) {
                times = Sun.riseAndSet(day, Double.parseDouble(latitude.trim()), Double.parseDouble(longitude.trim()), zone);
            }
        } catch (NumberFormatException ignored) {
            // not a number: the defaults
        }
        return times != null ? times : new int[]{DEFAULT_SUNRISE, DEFAULT_SUNSET};
    }

    /** The pictures in the mood's group, in the collection's order; all of them when the group has none. */
    static List<File> select(List<File> all, Map<String, Set<String>> groups, String mood) {
        Set<String> names = groups.get(mood);
        if (names == null) return all;
        Set<String> any = groups.get(ANY);
        List<File> group = new ArrayList<>();
        boolean own = false;
        for (File file : all) {
            if (names.contains(file.getName())) {
                group.add(file);
                own = true;
            } else if (any != null && any.contains(file.getName())) {
                group.add(file);
            }
        }
        return own ? group : all;
    }

    /** The groups with {@link #ANY} added: those of {@code names} that no group names already. */
    static Map<String, Set<String>> withAnyTime(Map<String, Set<String>> groups, Set<String> names) {
        if (groups.isEmpty() || names.isEmpty()) return groups;
        Set<String> any = new HashSet<>(names);
        for (String mood : ALL) {
            Set<String> group = groups.get(mood);
            if (group != null) any.removeAll(group);
        }
        if (any.isEmpty()) return groups;
        Map<String, Set<String>> out = new HashMap<>(groups);
        out.put(ANY, Collections.unmodifiableSet(any));
        return Collections.unmodifiableMap(out);
    }
}
