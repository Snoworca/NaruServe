package com.snoworca.naruserve.internal;

/** Escapes control characters in text written to a log, so a value cannot start a line of its own. */
// @req SEC-APP-001
// @req SEC-APP-011
final class ControlCharacters {

    private ControlCharacters() {
    }

    /**
     * CR, LF, TAB as two-char escapes; other C0, DEL and C1 controls as {@code \\u} plus 4 hex; with
     * {@code backslash} also {@code \} as {@code \\}.
     */
    static String escape(String value, boolean backslash) {
        StringBuilder sb = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            String esc;
            if (c == '\\' && backslash) {
                esc = "\\\\";
            } else if (c == '\r') {
                esc = "\\r";
            } else if (c == '\n') {
                esc = "\\n";
            } else if (c == '\t') {
                esc = "\\t";
            } else if (c < 0x20 || c >= 0x7F && c <= 0x9F) {
                String hex = Integer.toHexString(c);
                esc = "\\u" + "0000".substring(hex.length()) + hex;
            } else {
                if (sb != null) {
                    sb.append(c);
                }
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(value.length() + 8).append(value, 0, i);
            }
            sb.append(esc);
        }
        return sb == null ? value : sb.toString();
    }
}
