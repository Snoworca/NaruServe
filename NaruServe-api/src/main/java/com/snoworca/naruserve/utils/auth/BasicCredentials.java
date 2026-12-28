package com.snoworca.naruserve.utils.auth;

import com.snoworca.naruserve.utils.auth.internal.Base64Url;
import com.snoworca.naruserve.utils.auth.internal.Usernames;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;

/**
 * The user name and password of one {@code Authorization: Basic} value (RFC 7617 with UTF-8). The decoder is strict and
 * says nothing about why a value is malformed, so neither an answer nor a log can carry a part of it.
 */
// @req SEC-APIKEY-013
final class BasicCredentials {

    /** The scheme name. */
    static final String SCHEME = "Basic";

    private final String userName;
    private final String password;

    private BasicCredentials(String userName, String password) {
        this.userName = userName;
        this.password = password;
    }

    /** The parts of a header value of the Basic scheme, or null when it is malformed or its user name is blank. */
    // @req SEC-APIKEY-013
    static @Nullable BasicCredentials parse(String header) {
        try {
            String userAndPassword = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(base64(header.trim().substring(SCHEME.length()).trim()))).toString();
            int colon = userAndPassword.indexOf(':');
            return colon < 0 ? null : new BasicCredentials(Usernames.normalize(userAndPassword.substring(0, colon)),
                    userAndPassword.substring(colon + 1));
        } catch (CharacterCodingException | IllegalArgumentException malformed) {
            return null;
        }
    }

    /** The bytes of a padded RFC 4648 section 4 text; {@code java.util.Base64} is absent on API 21. */
    private static byte[] base64(String text) {
        if (text.length() % 4 != 0 || text.indexOf('-') >= 0 || text.indexOf('_') >= 0) {
            throw new IllegalArgumentException("not a base64 text");
        }
        int end = text.length();
        while (end > 0 && text.length() - end < 2 && text.charAt(end - 1) == '=') {
            end--;
        }
        return Base64Url.decode(text.substring(0, end).replace('+', '-').replace('/', '_'));
    }

    /** The user name, normalised as at login. */
    String userName() {
        return userName;
    }

    /** Everything after the first colon, unchanged. */
    String password() {
        return password;
    }

    /** Shows neither part. */
    @Override
    public String toString() {
        return "BasicCredentials";
    }
}
