package com.snoworca.naruserve.internal;

/** The {@code Content-Disposition} value of a download. */
// @req FR-STATIC-011
public final class ContentDisposition {

    private ContentDisposition() {
    }

    /**
     * {@code attachment; filename="..."} with CR, LF, '"', '\\' and other controls dropped and non-ASCII replaced by
     * '_', plus {@code filename*=UTF-8''} percent-encoding when the name holds non-ASCII.
     */
    // @req FR-STATIC-011
    public static String attachment(String filename) {
        StringBuilder clean = new StringBuilder();
        StringBuilder ascii = new StringBuilder();
        boolean nonAscii = false;
        for (int i = 0; i < filename.length(); i++) {
            char c = filename.charAt(i);
            if (Character.isISOControl(c) || c == '"' || c == '\\') {
                continue;
            }
            clean.append(c);
            if (c > 0x7E) {
                nonAscii = true;
                if (Character.isHighSurrogate(c)) {
                    continue; // one '_' for the pair, written at its low surrogate
                }
                ascii.append('_');
            } else {
                ascii.append(c);
            }
        }
        String v = "attachment; filename=\"" + ascii + "\"";
        if (!nonAscii) {
            return v;
        }
        return v + "; filename*=UTF-8''" + PercentDecoder.percentEncode(clean.toString(), "!#$&+-.^_`|~");
    }
}
