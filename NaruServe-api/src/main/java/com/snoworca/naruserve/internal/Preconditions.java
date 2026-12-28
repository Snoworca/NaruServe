package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.common.HttpHeaderValues;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Engine-free evaluation of the RFC 9110 §13 preconditions against the current validators of a resource, and the one
 * reader of entity-tag lists. A comma inside a quoted tag belongs to the tag. A list member that is neither an entity
 * tag nor {@code *} matches nothing, and reading resumes after the next comma.
 */
// @req FR-HTTP-039 AC-1 AC-2 AC-3 AC-4 AC-5 AC-6 AC-7 AC-8 AC-9
// @req IR-HTTP-017 AC-2 AC-3 AC-4 AC-5 AC-6 AC-7 AC-8 AC-10 AC-12
final class Preconditions {

    /** The modification time of a resource whose time is not known. */
    static final long UNKNOWN_TIME = -1;

    private static final String ANY = "*";
    private static final String WEAK_PREFIX = "W/";

    private Preconditions() {
    }

    /** {@link Request#checkPreconditions(String, long)}; the arguments are checked before any header is read. */
    // @req IR-HTTP-017 AC-2 AC-3 AC-4 AC-12
    static void check(Request req, @Nullable String etag, long lastModified) {
        if (etag != null && tagEnd(etag, 0) != etag.length()) {
            throw new IllegalArgumentException("etag is not a quoted entity tag: " + etag);
        }
        if (lastModified < UNKNOWN_TIME) {
            throw new IllegalArgumentException("lastModified " + lastModified + " is below " + UNKNOWN_TIME);
        }
        require(req, etag != null || lastModified != UNKNOWN_TIME, etag, lastModified);
    }

    /**
     * {@link Request#checkPreconditions(File)}: the stat and tag of {@code res.file}. What exists but {@code res.file}
     * refuses has no known tag. A name that the file system cannot hold is a missing file.
     */
    // @req IR-HTTP-017 AC-7 AC-8
    static void check(Request req, File file) {
        long[] stat;
        try {
            stat = FileResourceResolver.forFile(file).stat(file.getName());
        } catch (IOException e) {
            boolean exists = file.exists();
            if (exists && !(e instanceof FileNotFoundException)) {
                throw new HttpException(500, null, e);
            }
            require(req, exists, null, FileResponder.wholeSeconds(file.lastModified()));
            return;
        }
        require(req, true, FileResponder.etag(stat[0], stat[1]), FileResponder.wholeSeconds(stat[1]));
    }

    // @req IR-HTTP-017 AC-2 AC-3 AC-5 AC-6 AC-10
    private static void require(Request req, boolean exists, @Nullable String etag, long modified) {
        List<String> ifMatch = req.headers("If-Match");
        boolean holds = exists ? hold(ifMatch, req.headers("If-Unmodified-Since"), etag, modified) : ifMatch.isEmpty();
        if (holds && exists && !isGetOrHead(req.methodToken())) {
            holds = !matchesWeakly(req.headers("If-None-Match"), etag);
        }
        if (!holds) {
            throw new HttpException(412);
        }
    }

    /** Whether {@code methodToken} is a method whose {@code If-None-Match} answers 304 instead of 412. */
    // @req IR-HTTP-017 AC-6 AC-10
    static boolean isGetOrHead(String methodToken) {
        return "GET".equals(methodToken) || "HEAD".equals(methodToken);
    }

    /**
     * Whether {@code If-Match}, or without it {@code If-Unmodified-Since}, holds for an existing resource with the
     * tag {@code etag} (null when unknown) and the epoch milliseconds {@code modified} ({@link #UNKNOWN_TIME} when
     * unknown). Both lists have the header lines in arrival order and are empty when the header is absent. More than one
     * date line is a list, which is no HTTP date, so it is ignored.
     */
    // @req FR-HTTP-039 AC-1 AC-2 AC-4 AC-5 AC-6 AC-7 AC-8
    static boolean hold(List<String> ifMatch, List<String> ifUnmodifiedSince, @Nullable String etag,
            long modified) {
        if (!ifMatch.isEmpty()) {
            return matches(ifMatch, etag, false);
        }
        long date = FileResponder.parseHttpDate(ifUnmodifiedSince.size() == 1 ? ifUnmodifiedSince.get(0) : null);
        return date == Long.MIN_VALUE || modified == UNKNOWN_TIME || date / 1000 >= modified / 1000;
    }

    /** Whether the {@code If-None-Match} lines name {@code etag} under weak comparison, or are {@code *}. */
    // @req FR-HTTP-039 AC-9
    static boolean matchesWeakly(List<String> ifNoneMatch, @Nullable String etag) {
        return matches(ifNoneMatch, etag, true);
    }

    // @req FR-HTTP-039 AC-2 AC-3 AC-4 AC-9
    private static boolean matches(List<String> lines, @Nullable String etag, boolean weak) {
        String list = HttpHeaderValues.commaSeparated(lines);
        int at = 0;
        while (at < list.length()) {
            int start = skipSpace(list, at);
            int end = memberEnd(list, start);
            int next = end < 0 ? start : skipSpace(list, end);
            boolean complete = end >= 0 && (next == list.length() || list.charAt(next) == ',');
            if (complete && matches(list.substring(start, end), etag, weak)) {
                return true;
            }
            int comma = list.indexOf(',', complete ? next : start);
            at = comma < 0 ? list.length() : comma + 1;
        }
        return false;
    }

    // @req FR-HTTP-039 AC-1 AC-5 AC-9
    private static boolean matches(String member, @Nullable String etag, boolean weak) {
        if (member.equals(ANY)) {
            return true;
        }
        if (etag == null) {
            return false;
        }
        return weak ? opaque(member).equals(opaque(etag)) : member.equals(etag) && !member.startsWith(WEAK_PREFIX);
    }

    private static String opaque(String tag) {
        return tag.startsWith(WEAK_PREFIX) ? tag.substring(WEAK_PREFIX.length()) : tag;
    }

    private static int skipSpace(String s, int from) {
        int i = from;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        return i;
    }

    /** The index after the {@code *} or entity tag starting at {@code start}, or -1 when neither starts there. */
    private static int memberEnd(String list, int start) {
        return list.startsWith(ANY, start) ? start + ANY.length() : tagEnd(list, start);
    }

    /** The index after the RFC 9110 entity tag starting at {@code start}, or -1 when none starts there. */
    // @req FR-HTTP-039 AC-3
    private static int tagEnd(String s, int start) {
        int quote = s.startsWith(WEAK_PREFIX, start) ? start + WEAK_PREFIX.length() : start;
        if (!s.startsWith("\"", quote)) {
            return -1;
        }
        int i = quote + 1;
        while (i < s.length() && isTagChar(s.charAt(i))) {
            i++;
        }
        return s.startsWith("\"", i) ? i + 1 : -1;
    }

    /** RFC 9110 etagc: visible ASCII except the double quote, or obs-text. */
    private static boolean isTagChar(char c) {
        return c > 0x20 && c < 0x7F && c != '"' || c >= 0x80 && c <= 0xFF;
    }
}
