package com.snoworca.naruserve.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Parses {@code application/x-www-form-urlencoded} text, a query string or a form body, up to a number of pairs. */
// @req FR-HTTP-025
// @req SEC-HTTP-011
final class UrlencodedParameters {

    /** The default number of pairs, as {@code parameterLimit} of Express {@code express.urlencoded}. */
    static final int DEFAULT_LIMIT = 1000;
    /** The largest {@code app.parameterLimit}. */
    static final int MAX_LIMIT = 1000000;

    private UrlencodedParameters() {
    }

    /** {@code count} when it is a valid {@code app.parameterLimit}, else IllegalArgumentException. */
    // @req SEC-HTTP-011
    static int checkLimit(int count) {
        if (count < 1 || count > MAX_LIMIT) {
            throw new IllegalArgumentException("parameterLimit must be in 1.." + MAX_LIMIT + ": " + count);
        }
        return count;
    }

    /**
     * Pairs split on '&', name and value split on the first '='; a pair without '=' has an empty value, empty names
     * are kept and empty pairs skipped. '+' is a space. The pair after {@code limit} throws
     * {@link TooManyParametersException} before it is decoded.
     */
    // @req FR-HTTP-025
    // @req SEC-HTTP-011
    static Map<String, List<String>> parse(@Nullable String text, int limit) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> map = new LinkedHashMap<>();
        int pairs = 0;
        for (int start = 0; start <= text.length();) {
            int amp = text.indexOf('&', start);
            int end = amp < 0 ? text.length() : amp;
            if (end > start) {
                if (++pairs > limit) {
                    throw new TooManyParametersException(limit);
                }
                add(map, text.substring(start, end));
            }
            start = end + 1;
        }
        for (Map.Entry<String, List<String>> e : map.entrySet()) {
            e.setValue(Collections.unmodifiableList(e.getValue()));
        }
        return Collections.unmodifiableMap(map);
    }

    private static void add(Map<String, List<String>> map, String pair) {
        int eq = pair.indexOf('=');
        String name = decode(eq < 0 ? pair : pair.substring(0, eq));
        String value = eq < 0 ? "" : decode(pair.substring(eq + 1));
        List<String> values = map.get(name);
        if (values == null) {
            values = new ArrayList<>(1);
            map.put(name, values);
        }
        values.add(value);
    }

    private static String decode(String s) {
        return PercentDecoder.require(s, true);
    }

    /** More pairs than the limit; the caller picks the status. */
    // @req SEC-HTTP-011
    static final class TooManyParametersException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TooManyParametersException(int limit) {
            super("more than " + limit + " parameters");
        }
    }
}
