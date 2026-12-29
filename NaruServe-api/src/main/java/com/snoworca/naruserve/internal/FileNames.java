package com.snoworca.naruserve.internal;

import java.io.File;
import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the file resolver asks the file system about names, and the test whether a requested name is the one the
 * directory holds. A test replaces the questions to count them or to answer as another file system.
 */
// @req FR-STATIC-015
// @req SEC-STATIC-001
class FileNames {

    /** The canonical path of {@code f}, which must exist. */
    String canonical(File f) throws IOException {
        return f.getCanonicalPath();
    }

    boolean exists(File f) {
        return f.exists();
    }

    String @Nullable [] list(File directory) {
        return directory.list();
    }

    /**
     * Whether the existing entry {@code name} of {@code directory}, whose canonical path is {@code canonical}, is
     * spelled as the directory holds it. A canonical path that differs is a symbolic link or another spelling, and
     * only the entries tell. One that is the same settles it where the file system refuses other spellings of the name
     * or the platform corrects them; Android's shared storage does neither.
     */
    // @req SEC-STATIC-001
    final boolean exact(String directory, String name, String canonical) throws IOException {
        if (canonical.equals(new File(directory, name).getPath()) && !ambiguous(directory, name, canonical)) {
            return true;
        }
        String[] entries = list(new File(directory));
        return entries != null && Arrays.asList(entries).contains(name);
    }

    private boolean ambiguous(String directory, String name, String canonical) throws IOException {
        List<String> others = otherSpellings(name);
        boolean found = others.isEmpty() && !ascii(name);
        for (String other : others) {
            File f = new File(directory, other);
            if (exists(f)) {
                if (canonical(f).equals(canonical)) {
                    return false; // corrected to the requested name, which is therefore the real one
                }
                found = true;
            }
        }
        return found;
    }

    /** One name of the other letter case and one of the other Unicode form, each only when it differs. */
    private static List<String> otherSpellings(String name) {
        List<String> others = new ArrayList<>(2);
        StringBuilder swapped = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i += Character.charCount(name.codePointAt(i))) {
            int c = name.codePointAt(i);
            int upper = Character.toUpperCase(c);
            swapped.appendCodePoint(upper != c ? upper : Character.toLowerCase(c));
        }
        String composed = Normalizer.normalize(name, Normalizer.Form.NFC);
        String form = composed.equals(name) ? Normalizer.normalize(name, Normalizer.Form.NFD) : composed;
        for (String other : new String[] {swapped.toString(), form}) {
            if (!other.equals(name)) {
                others.add(other);
            }
        }
        return others;
    }

    private static boolean ascii(String name) {
        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) > 0x7F) {
                return false;
            }
        }
        return true;
    }
}
