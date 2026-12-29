package com.snoworca.naruserve.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * The lines of {@link Throwable#printStackTrace} with the control characters of every exception text escaped,
 * causes and suppressed exceptions included, so that a message cannot write a log line of its own.
 */
// @req SEC-APP-011
public final class StackTraceText {

    private final List<String> lines = new ArrayList<>();
    private final Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());

    private StackTraceText() {
    }

    /** One element per line, without line ends. */
    // @req SEC-APP-011
    public static List<String> lines(Throwable error) {
        StackTraceText text = new StackTraceText();
        text.add(error, "", "", new StackTraceElement[0]);
        return text.lines;
    }

    private void add(Throwable t, String caption, String indent, StackTraceElement[] enclosing) {
        String description = ControlCharacters.escape(String.valueOf(t), false);
        if (!seen.add(t)) {
            lines.add(indent + caption + "[CIRCULAR REFERENCE: " + description + "]");
            return;
        }
        lines.add(indent + caption + description);
        StackTraceElement[] frames = t.getStackTrace();
        int common = commonFrames(frames, enclosing);
        for (int i = 0; i < frames.length - common; i++) {
            lines.add(indent + "\tat " + ControlCharacters.escape(String.valueOf(frames[i]), false));
        }
        if (common > 0) {
            lines.add(indent + "\t... " + common + " more");
        }
        for (Throwable suppressed : t.getSuppressed()) {
            add(suppressed, "Suppressed: ", indent + "\t", frames);
        }
        Throwable cause = t.getCause();
        if (cause != null) {
            add(cause, "Caused by: ", indent, frames);
        }
    }

    /** The number of outermost frames both traces share. */
    private static int commonFrames(StackTraceElement[] a, StackTraceElement[] b) {
        int n = 0;
        while (n < a.length && n < b.length && a[a.length - 1 - n].equals(b[b.length - 1 - n])) {
            n++;
        }
        return n;
    }
}
