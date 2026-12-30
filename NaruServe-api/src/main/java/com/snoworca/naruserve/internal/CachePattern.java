package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.CachePolicy;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code options.cache} pattern matching against the mount-relative path, which begins with '/'. A pattern without a
 * leading '/' matches as {@code "**}{@code /" + pattern}; {@code *} stays within one segment, {@code **}{@code /}
 * spans zero or more segments and a trailing {@code **} anything; the whole path must match.
 */
// @req FR-STATIC-008
final class CachePattern {

    private CachePattern() {
    }

    /** The policy of the first registered pattern matching {@code relative}, or null. */
    // @req FR-STATIC-008
    static @Nullable CachePolicy select(List<Map.Entry<String, CachePolicy>> patterns, String relative) {
        for (Map.Entry<String, CachePolicy> e : patterns) {
            if (matches(anchored(e.getKey()), relative)) {
                return e.getValue();
            }
        }
        return null;
    }

    // @req FR-STATIC-008
    private static String anchored(String pattern) {
        return pattern.startsWith("/") ? pattern : pattern.startsWith("**/") ? "/" + pattern : "/**/" + pattern;
    }

    /**
     * Whether {@code pattern} matches the whole {@code path}. One pass over the path keeps the set of pattern
     * positions reached so far, so neither the stack nor the work per character depends on the path.
     */
    // @req FR-STATIC-015
    private static boolean matches(String pattern, String path) {
        boolean[] at = new boolean[pattern.length() + 1];
        reach(pattern, 0, at);
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            boolean[] next = new boolean[at.length];
            for (int p = 0; p < pattern.length(); p++) {
                if (at[p]) {
                    step(pattern, p, c, next);
                }
            }
            at = next;
        }
        return at[pattern.length()];
    }

    /** Marks position {@code p} and, as every wildcard also matches nothing, the position after a wildcard there. */
    private static void reach(String pattern, int p, boolean[] at) {
        int i = p;
        at[i] = true;
        while (i < pattern.length() && pattern.charAt(i) == '*') {
            i += wildcard(pattern, i);
            at[i] = true;
        }
    }

    /** Marks in {@code next} what {@code c} leads to from position {@code p}. */
    private static void step(String pattern, int p, char c, boolean[] next) {
        if (pattern.charAt(p) != '*') {
            if (pattern.charAt(p) == c) {
                reach(pattern, p + 1, next);
            }
            return;
        }
        int length = wildcard(pattern, p);
        if (length == 3) { // whole segments: stays inside one, and is past them after its '/'
            next[p] = true;
            if (c == '/') {
                reach(pattern, p + 3, next);
            }
        } else if (length == 2 || c != '/') {
            reach(pattern, p, next);
        }
    }

    /** The length of the wildcard at {@code p}: 3 for <code>**</code>{@code /}, 2 for {@code **}, 1 for {@code *}. */
    private static int wildcard(String pattern, int p) {
        return pattern.startsWith("**/", p) ? 3 : pattern.startsWith("**", p) ? 2 : 1;
    }
}
