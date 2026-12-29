package com.snoworca.naruserve.internal;

import java.io.File;
import java.io.IOException;

/** What the file resolver asks the file system about names; a test replaces it to count or to change the answers. */
// @req FR-STATIC-015
class FileNames {

    /** The canonical path of {@code f}, which must exist. */
    String canonical(File f) throws IOException {
        return f.getCanonicalPath();
    }
}
