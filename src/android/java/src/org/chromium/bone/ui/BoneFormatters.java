// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ui;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;

/** Pure-Java formatting helpers shared by History, Downloads, and URL displays. */
@NullMarked
public final class BoneFormatters {
    private BoneFormatters() {}

    public static String stripWww(@Nullable String host) {
        if (host == null) return "";
        String t = host.trim();
        return t.length() > 4 && t.regionMatches(true, 0, "www.", 0, 4) ? t.substring(4) : t;
    }

    public static String cleanHost(@Nullable String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.isEmpty()) return "";
        int s = u.indexOf("://");
        int start = s >= 0 ? s + 3 : 0;
        int end = u.length();
        for (int i = start; i < end; i++) {
            char c = u.charAt(i);
            if (c == '/' || c == '?' || c == '#' || c == ':') { end = i; break; }
        }
        return stripWww(u.substring(start, end));
    }

    public static String dateBucket(long timeMs, long nowMs) {
        if (timeMs <= 0L) return "Earlier";
        ZoneId zone = ZoneId.systemDefault();
        LocalDate d = Instant.ofEpochMilli(timeMs).atZone(zone).toLocalDate();
        LocalDate today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
        if (d.equals(today)) return "Today";
        if (d.equals(today.minusDays(1))) return "Yesterday";
        return !d.isBefore(today.minusDays(6)) ? "This week" : "Earlier";
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    public static String formatRemaining(long ms) {
        if (ms <= 0L) return "";
        long s = Math.max(1L, ms / 1000L);
        if (s < 60L) return s + "s left";
        long m = s / 60L;
        if (m < 60L) return m + "m " + (s % 60L) + "s left";
        return (m / 60L) + "h " + (m % 60L) + "m left";
    }
}
