package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.CachePolicy;
import com.snoworca.naruserve.ContentSource;
import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.ResourceResolver;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Engine-free file and {@link ContentSource} answers for static mounts, {@code res.file} and {@code res.download}:
 * validators, the 412 of a failed If-Match or else If-Unmodified-Since, the conditional 304 (If-None-Match before
 * If-Modified-Since), one byte range (206 or 416) and If-Range, following RFC 9110 §13 and §14. Several or malformed
 * ranges get the full 200. Only GET and HEAD evaluate conditionals; Range is GET only.
 */
// @req FR-STATIC-009
// @req FR-STATIC-010
// @req FR-STATIC-011
// @req FR-STATIC-012
// @req FR-STATIC-013
// @req FR-STATIC-014
// @req REL-STATIC-001
final class FileResponder {

    private static final String IMF = "EEE, dd MMM yyyy HH:mm:ss zzz";
    private static final String[] DATE_FORMATS = {IMF, "EEEE, dd-MMM-yy HH:mm:ss zzz", "EEE MMM d HH:mm:ss yyyy"};

    private static final String MONTH = "(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)";
    private static final String DAY = "(Mon|Tue|Wed|Thu|Fri|Sat|Sun)";
    private static final String LONG_DAY = "(Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday)";
    private static final String TIME = "[0-9]{2}:[0-9]{2}:[0-9]{2}";
    /** The RFC 9110 HTTP-date grammar: IMF-fixdate, RFC 850 or asctime, case-sensitive and in GMT only. */
    private static final Pattern HTTP_DATE = Pattern.compile(
            DAY + ", [0-9]{2} " + MONTH + " [0-9]{4} " + TIME + " GMT"
            + "|" + LONG_DAY + ", [0-9]{2}-" + MONTH + "-[0-9]{2} " + TIME + " GMT"
            + "|" + DAY + " " + MONTH + " ([0-9]{2}| [0-9]) " + TIME + " [0-9]{4}");

    /** The length of content whose size is not known. */
    private static final long UNKNOWN_LENGTH = -1;
    /** The time of content without one. Not -1, the value of a source, because a file may carry that time. */
    private static final long NO_TIME = Long.MIN_VALUE;

    private FileResponder() {
    }

    /** Test hook wrapping the resolver a file answer reads through (no java.util.function type: absent from API 21). */
    // @req FR-STATIC-011
    interface ResolverTap {
        ResourceResolver wrap(ResourceResolver r);
    }

    static ResourceResolver tapped(ResourceResolver r, @Nullable ResolverTap tap) {
        return tap == null ? r : tap.wrap(r);
    }

    /**
     * Answers {@code path} of {@code r} with {@code type}; {@code policy}, when given, sets Cache-Control on every
     * answer. A missing or refused file throws {@link java.io.FileNotFoundException}, and a failed precondition an
     * {@link HttpException} 412, before the response changes.
     */
    // @req FR-STATIC-003
    // @req FR-STATIC-009
    // @req FR-STATIC-010
    // @req FR-STATIC-011
    static void respond(DefaultRequest req, DefaultResponse res, ResourceResolver r, String path, String type,
            @Nullable CachePolicy policy) throws IOException {
        respond(req, res, r, path, type, policy, true);
    }

    private static void respond(DefaultRequest req, DefaultResponse res, ResourceResolver r, String path, String type,
            @Nullable CachePolicy policy, boolean retry) throws IOException {
        long[] stat = null;
        long length;
        long modified;
        String tag;
        if (r instanceof FileResourceResolver) {
            stat = ((FileResourceResolver) r).stat(path); // one check, one File: the ETag matches the rest
            length = stat[0];
            modified = stat[1];
            tag = etag(length, modified);
        } else { // a ResolverTap test wrapper
            length = r.length(path);
            tag = r.etag(path);
            modified = r.modified(path);
        }
        Evaluation e = new Evaluation(req, length, modified, tag);
        InputStream in = e.hasContent() ? r.open(path) : null;
        boolean changed = false;
        if (in != null && stat != null) {
            try {
                changed = !Arrays.equals(stat, ((FileResourceResolver) r).statAgain(path));
            } catch (IOException | RuntimeException failure) {
                in.close(); // vanished after the open: the stream must not outlive the failed request
                throw failure;
            }
        }
        if (changed) {
            in.close(); // replaced between the stat and the open: the length and validators no longer fit the body
            if (retry) {
                respond(req, res, r, path, type, policy, false);
                return;
            }
            throw new IOException("file changed while it was answered: " + path);
        }
        send(req, res, e, in, e.first(), type, policy);
    }

    /**
     * The one owner of a source given to a response. {@link #close} closes a source that was never opened; the stream
     * from {@link #open} closes itself and then the source, once, whichever thread closes it first. A failing close is
     * logged only: the answer is decided by then.
     */
    // @req REL-STATIC-001
    static final class OwnedSource implements Closeable {
        final ContentSource source;
        private final SafeLogger log;
        private boolean opened;

        OwnedSource(ContentSource source, SafeLogger log) {
            this.source = source;
            this.log = log;
        }

        InputStream open(long offset) throws IOException {
            InputStream in = Objects.requireNonNull(source.open(offset), "ContentSource.open returned null");
            opened = true;
            return new OwnedStream(in);
        }

        @Override
        public void close() {
            if (!opened) {
                closeLogged(source::close, "ContentSource close failed");
            }
        }

        private void closeLogged(Closeable resource, String message) {
            try {
                resource.close();
            } catch (Throwable failure) {
                log.error(message, failure);
            }
        }

        private final class OwnedStream extends FilterInputStream {
            private final AtomicBoolean closed = new AtomicBoolean();

            OwnedStream(InputStream in) {
                super(in);
            }

            @Override
            public void close() {
                if (!closed.compareAndSet(false, true)) {
                    return;
                }
                try {
                    closeLogged(in, "ContentSource stream close failed");
                } finally {
                    closeLogged(source::close, "ContentSource close failed");
                }
            }
        }
    }

    /**
     * Answers {@code owned} as {@code type}. The body is opened at the first byte of the answer and not at all for an
     * answer without one. Each metadata value is read once, and an invalid one throws
     * {@link IllegalArgumentException} before the response changes. A failed open leaves no file header behind.
     */
    // @req IR-HTTP-016
    // @req FR-STATIC-013
    // @req FR-STATIC-014
    // @req REL-STATIC-001
    static void respond(DefaultRequest req, DefaultResponse res, OwnedSource owned, String type) throws IOException {
        ContentSource source = owned.source;
        long length = source.length();
        long modified = source.lastModified();
        String tag = source.etag();
        checkMetadata(length, modified, tag);
        Evaluation e = new Evaluation(req, length, modified == Preconditions.UNKNOWN_TIME ? NO_TIME : modified, tag);
        InputStream in = null;
        if (e.hasContent()) {
            try {
                in = "HEAD".equals(req.methodToken()) ? new ByteArrayInputStream(new byte[0]) : owned.open(e.first());
            } catch (Throwable failure) {
                res.dropFileHeaders(false);
                throw failure;
            }
        }
        send(req, res, e, in, 0, type, null);
    }

    // @req FR-STATIC-014
    private static void checkMetadata(long length, long modified, @Nullable String tag) {
        if (length < UNKNOWN_LENGTH) {
            throw new IllegalArgumentException("ContentSource.length " + length + " is below " + UNKNOWN_LENGTH);
        }
        if (modified < Preconditions.UNKNOWN_TIME) {
            throw new IllegalArgumentException(
                    "ContentSource.lastModified " + modified + " is below " + Preconditions.UNKNOWN_TIME);
        }
        if (tag != null && !isEntityTag(tag)) {
            throw new IllegalArgumentException("ContentSource.etag is not a quoted US-ASCII entity tag: " + tag);
        }
    }

    /**
     * Whether the one reader of entity-tag lists finds {@code tag} as itself and finds no {@code *}, the only member
     * that matches content without a tag. A character outside US-ASCII is refused: an adapter may send it as other
     * bytes, and a client that returns the tag would never match it.
     */
    // @req FR-STATIC-014
    private static boolean isEntityTag(String tag) {
        List<String> list = Collections.singletonList(tag);
        return StandardCharsets.US_ASCII.newEncoder().canEncode(tag) && Preconditions.matchesWeakly(list, tag)
                && !Preconditions.matchesWeakly(list, null);
    }

    /**
     * What the conditional and range headers of one request ask of content with the given validators. A failed
     * {@code If-Match} or {@code If-Unmodified-Since} throws the {@link HttpException} 412, before anything is opened.
     */
    // @req FR-STATIC-009
    // @req FR-STATIC-010
    // @req FR-STATIC-012
    // @req FR-STATIC-013
    private static final class Evaluation {
        final long length;
        final long modified;
        final @Nullable String tag;
        final int status;
        /** The answered {@code {first, last}}, {@code {-1}} for a 416, or null for the whole content. */
        final long @Nullable [] range;

        Evaluation(DefaultRequest req, long length, long modified, @Nullable String tag) {
            this.length = length;
            this.modified = modified;
            this.tag = tag;
            boolean conditional = Preconditions.isGetOrHead(req.methodToken());
            if (conditional && !preconditionsHold(req)) {
                throw preconditionFailed();
            }
            boolean fresh = conditional && notModified(req);
            this.range = fresh || !"GET".equals(req.methodToken()) ? null : requestedRange(req);
            this.status = fresh ? 304 : range == null ? 200 : range[0] < 0 ? 416 : 206;
        }

        // @req FR-STATIC-012
        private boolean preconditionsHold(DefaultRequest req) {
            long seconds = modified == NO_TIME ? Preconditions.UNKNOWN_TIME : wholeSeconds(modified);
            return Preconditions.hold(req.headers("If-Match"), req.headers("If-Unmodified-Since"), tag, seconds);
        }

        /** The 412 for the error path, with the validators of the 200. */
        // @req FR-STATIC-012
        private HttpException preconditionFailed() {
            HttpException failure = new HttpException(412);
            if (tag != null) {
                failure.withHeader("ETag", tag);
            }
            if (modified != NO_TIME) {
                failure.withHeader("Last-Modified", lastModified());
            }
            return failure;
        }

        String lastModified() {
            return format(wholeSeconds(modified));
        }

        private boolean notModified(DefaultRequest req) {
            List<String> inm = req.headers("If-None-Match");
            if (!inm.isEmpty()) {
                return Preconditions.matchesWeakly(inm, tag);
            }
            long ims = parseDate(req.header("If-Modified-Since"));
            return ims != Long.MIN_VALUE && modified != NO_TIME && ims / 1000 >= modified / 1000;
        }

        private long @Nullable [] requestedRange(DefaultRequest req) {
            if (length == UNKNOWN_LENGTH || !ifRangeHolds(req.header("If-Range"), tag, modified)) {
                return null;
            }
            List<String> ranges = req.headers("Range");
            // Repeated fields represent several ranges, whose documented fallback is the full response.
            return ranges.size() == 1 ? range(ranges.get(0), length) : null;
        }

        boolean hasContent() {
            return status == 200 || status == 206;
        }

        long first() {
            return range == null ? 0 : range[0];
        }

        long count() {
            return range == null ? length : range[1] - range[0] + 1;
        }
    }

    /**
     * Sends the answer {@code e}; {@code in} is null without content, else {@code skip} bytes before the first one.
     * Closes {@code in} and drops the file headers when the response refuses the answer.
     */
    private static void send(DefaultRequest req, DefaultResponse res, Evaluation e, @Nullable InputStream in,
            long skip, String type, @Nullable CachePolicy policy) throws IOException {
        boolean sent = false;
        try {
            answer(req, res, e, in, skip, type, policy);
            sent = true;
        } finally {
            if (!sent) {
                res.dropFileHeaders(policy != null);
                if (in != null) {
                    in.close(); // a refused header (response already committed) must not leak the descriptor
                }
            }
        }
    }

    private static void answer(DefaultRequest req, DefaultResponse res, Evaluation e, @Nullable InputStream in,
            long skip, String type, @Nullable CachePolicy policy) throws IOException {
        if (e.tag != null) {
            res.header("ETag", e.tag);
        }
        if (e.modified != NO_TIME) {
            res.header("Last-Modified", e.lastModified());
        }
        if (e.length != UNKNOWN_LENGTH) {
            res.header("Accept-Ranges", "bytes");
        }
        res.header("X-Content-Type-Options", "nosniff");
        if (policy != null) {
            res.cache(policy);
        }
        if (e.status == 304) {
            res.status(304).end();
        } else if (e.status == 416) {
            res.header("Content-Range", "bytes */" + e.length);
            Dispatcher.error(res, 416, req.requestId());
        } else if (in != null) {
            res.header("Content-Type", type);
            if (e.range != null) {
                res.header("Content-Range", "bytes " + e.range[0] + "-" + e.range[1] + "/" + e.length);
            }
            res.sendBody(e.status, in, skip, e.count());
        }
    }

    /**
     * The epoch milliseconds {@code millis} in whole seconds, as {@code Last-Modified} has them. No real time is then
     * {@link Preconditions#UNKNOWN_TIME}.
     */
    // @req FR-STATIC-012
    // @req IR-HTTP-017 AC-7
    static long wholeSeconds(long millis) {
        return millis / 1000 * 1000;
    }

    /** Strong, {@code "<hex length>-<hex modified millis>"}. */
    // @req FR-STATIC-009
    static String etag(long length, long modified) {
        return "\"" + Long.toHexString(length) + "-" + Long.toHexString(modified) + "\"";
    }

    /**
     * The one range {@code {first, last}} of a {@code bytes=} header, the end clipped to the length; {@code {-1}}
     * when unsatisfiable (416); null for no header, several ranges or a malformed one (full 200).
     */
    // @req FR-STATIC-010
    static long @Nullable [] range(@Nullable String header, long length) {
        if (header == null) {
            return null;
        }
        String h = header.trim();
        if (!h.regionMatches(true, 0, "bytes=", 0, 6) || h.indexOf(',') >= 0) {
            return null;
        }
        String spec = h.substring(6).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        String a = spec.substring(0, dash).trim();
        String b = spec.substring(dash + 1).trim();
        if (a.isEmpty()) {
            long suffix = digits(b);
            if (suffix < 0) {
                return null;
            }
            return suffix == 0 || length == 0 ? new long[] {-1} : new long[] {Math.max(0, length - suffix), length - 1};
        }
        long first = digits(a);
        long last = b.isEmpty() ? Long.MAX_VALUE : digits(b);
        if (first < 0 || last < 0 || last < first) {
            return null;
        }
        if (first >= length) {
            return new long[] {-1};
        }
        return new long[] {first, Math.min(last, length - 1)};
    }

    /** The value of an all-digit string, or -1 (also on overflow). */
    static long digits(String s) {
        if (s.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') {
                return -1;
            }
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * True for no If-Range, the current strong ETag, or a date in the same whole second as {@code modified}; a
     * weak tag, another tag, another date or a validator the content does not have is false.
     */
    // @req FR-STATIC-010
    static boolean ifRangeHolds(@Nullable String ifRange, @Nullable String etag, long modified) {
        if (ifRange == null) {
            return true;
        }
        String v = ifRange.trim();
        if (v.startsWith("W/")) {
            return false;
        }
        if (v.startsWith("\"")) {
            return v.equals(etag);
        }
        long d = parseDate(v);
        return d != Long.MIN_VALUE && modified != NO_TIME && d / 1000 == modified / 1000;
    }

    /** IMF-fixdate, RFC 850 or asctime in epoch millis; {@link Long#MIN_VALUE} when absent or unparsable. */
    static long parseDate(@Nullable String value) {
        if (value == null) {
            return Long.MIN_VALUE;
        }
        String v = value.trim().replaceAll("\\s+", " ");
        for (String f : DATE_FORMATS) {
            ParsePosition pos = new ParsePosition(0);
            Date d = gmt(f).parse(v, pos);
            if (d != null && pos.getIndex() == v.length()) {
                return d.getTime();
            }
        }
        return Long.MIN_VALUE;
    }

    /**
     * {@link #parseDate} for a value in the HTTP-date grammar, else {@link Long#MIN_VALUE}: that parser alone also
     * reads other zones, letter cases and name lengths.
     */
    // @req FR-HTTP-039 AC-8
    static long parseHttpDate(@Nullable String value) {
        boolean valid = value != null && HTTP_DATE.matcher(value.trim()).matches();
        return valid ? parseDate(value) : Long.MIN_VALUE;
    }

    static String format(long millis) {
        return gmt("EEE, dd MMM yyyy HH:mm:ss 'GMT'").format(new Date(millis));
    }

    // SimpleDateFormat is not thread-safe, so each call gets its own.
    private static SimpleDateFormat gmt(String pattern) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        f.setLenient(false);
        return f;
    }
}
