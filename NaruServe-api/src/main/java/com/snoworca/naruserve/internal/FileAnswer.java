package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.CachePolicy;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** What an answer says about the file it carries, besides the validators: its type and what the mount decided. */
// @req FR-STATIC-008
// @req SEC-STATIC-002
final class FileAnswer {

    private final String type;
    private final @Nullable CachePolicy policy;
    private final boolean untrusted;
    private final @Nullable String attachment;

    private FileAnswer(String type, @Nullable CachePolicy policy, boolean untrusted, @Nullable String attachment) {
        this.type = type;
        this.policy = policy;
        this.untrusted = untrusted;
        this.attachment = attachment;
    }

    /** A file or other content of the app with nothing but its {@code type}. */
    static FileAnswer of(String type) {
        return new FileAnswer(type, null, false, null);
    }

    /** The file {@code name} of a mount; {@code policy}, when given, is its Cache-Control. */
    static FileAnswer ofMount(String name, String type, @Nullable CachePolicy policy, boolean untrusted) {
        return new FileAnswer(type, policy, untrusted,
                untrusted && !passive(type) ? ContentDisposition.attachment(name) : null);
    }

    /** Whether a browser shows {@code type} without treating it as a document that can hold scripts. */
    // @req SEC-STATIC-002
    private static boolean passive(String type) {
        int end = type.indexOf(';');
        String media = (end < 0 ? type : type.substring(0, end)).trim().toLowerCase(Locale.ROOT);
        return media.equals("text/plain") || media.startsWith("audio/") || media.startsWith("video/")
                || media.startsWith("image/") && !media.contains("xml");
    }

    /** The headers of every answer, a 304 and a 416 included. */
    void describe(DefaultResponse res) {
        res.header("X-Content-Type-Options", "nosniff");
        if (untrusted) {
            res.append("Content-Security-Policy", "sandbox"); // browsers enforce it next to a policy of the app
        }
        if (policy != null) {
            res.cache(policy);
        }
    }

    /** The headers of an answer with content. */
    void describeContent(DefaultResponse res) {
        res.header("Content-Type", type);
        if (attachment != null) {
            res.header("Content-Disposition", attachment);
        }
    }

    /** Takes back what would misdescribe the error answer that follows a failed file answer. */
    void withdraw(DefaultResponse res) {
        res.dropFileHeaders(policy != null, attachment != null);
    }
}
