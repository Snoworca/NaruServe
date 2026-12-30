package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.ResourceResolver;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import org.jspecify.annotations.Nullable;

/**
 * The built-in {@code java.io.File} resolver, rooted at a canonical directory. A path is served only when its
 * canonical path lies under the root and, unless symbolic links are allowed, no component below the root is a
 * symbolic link; both checks run again after the open. The metadata methods also require the exact spelling of every
 * name. Residual limit: {@code java.io} cannot bind the check to the
 * opened descriptor, so a component swapped between the re-check and the read is not seen.
 */
// @req IR-STATIC-001
// @req FR-STATIC-006
final class FileResourceResolver implements ResourceResolver {

    private final File root;
    private final String rootPath;
    private final boolean allowSymlinks;
    private final FileNames names;
    private volatile @Nullable Runnable afterCheck;
    private volatile @Nullable Runnable afterOpen;

    FileResourceResolver(File canonicalRoot, boolean allowSymlinks) {
        this(canonicalRoot, allowSymlinks, new FileNames());
    }

    FileResourceResolver(File canonicalRoot, boolean allowSymlinks, FileNames names) {
        this.root = canonicalRoot;
        this.rootPath = canonicalRoot.getPath();
        this.allowSymlinks = allowSymlinks;
        this.names = names;
    }

    /**
     * The resolver for {@code res.file} and {@code res.download}: rooted at the canonical absolute parent of
     * {@code file}, read by the file's name, symbolic links refused. Ancestors above that parent are not checked.
     */
    // @req FR-STATIC-006
    static FileResourceResolver forFile(File file) throws IOException {
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent == null || !file.isFile()) { // a parent too long for the platform has no canonical form
            throw new FileNotFoundException(file.getPath());
        }
        return new FileResourceResolver(parent.getCanonicalFile(), false);
    }

    /**
     * The resolver for {@code res.fileFrom} and {@code res.downloadFrom}, rooted at the canonical {@code root},
     * symbolic links refused; a decoded {@code path} that a static mount would refuse names no file.
     */
    // @req IR-STATIC-003
    static FileResourceResolver below(File root, String path) throws IOException {
        if (!StaticPath.namesFile(path)) {
            throw new FileNotFoundException(path);
        }
        return new FileResourceResolver(root.getCanonicalFile(), false);
    }

    /** Test hook run between the first check and the open. */
    void afterCheck(@Nullable Runnable hook) {
        this.afterCheck = hook;
    }

    /** Test hook run once the stream is open and verified, just before {@link #open} returns it. */
    void afterOpen(@Nullable Runnable hook) {
        this.afterOpen = hook;
    }

    /** The canonical path of {@code root/path} after the containment, link and regular-file checks. */
    // @req FR-STATIC-006
    // @req FR-STATIC-015
    private String check(File f, String path) throws IOException {
        if (!f.isFile()) { // before any canonical form, whose cost grows with the path
            throw new FileNotFoundException(path);
        }
        String canonical = names.canonical(f);
        if (!under(canonical) || (!allowSymlinks && !linkFree(f)) || !new File(canonical).isFile()) {
            throw new FileNotFoundException(path);
        }
        return canonical;
    }

    /**
     * Whether file or directory {@code f} exists, is the root or lies under it and, unless symbolic links are allowed, is
     * reached through no symbolic link below it.
     */
    // @req FR-STATIC-003
    // @req FR-STATIC-006
    // @req FR-STATIC-015
    boolean reachable(File f) throws IOException {
        if (!f.exists()) {
            return false;
        }
        String canonical = names.canonical(f);
        return (canonical.equals(rootPath) || under(canonical)) && (allowSymlinks || linkFree(f)) && spelled(f);
    }

    /** Root itself, or below it on a separator boundary: {@code /root2} is not under {@code /root}. */
    private boolean under(String canonical) {
        String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
        return canonical.startsWith(prefix);
    }

    /** The names of {@code f} below the root, or null when it does not lie there. */
    private @Nullable Deque<String> namesOf(File f) {
        Deque<String> segments = new ArrayDeque<>();
        File cur = f;
        while (cur != null && !cur.getPath().equals(rootPath)) {
            segments.push(cur.getName());
            cur = cur.getParentFile();
        }
        return cur == null ? null : segments;
    }

    /**
     * Whether no component of {@code f} below the root is a symbolic link: walking down from the root, each
     * component's canonical path equals its parent's canonical path plus separator plus its name.
     */
    // @req FR-STATIC-006
    private boolean linkFree(File f) throws IOException {
        Deque<String> segments = namesOf(f);
        if (segments == null) {
            return false;
        }
        String parent = rootPath;
        for (String name : segments) {
            String expected = new File(parent, name).getPath();
            if (!names.canonical(new File(expected)).equals(expected)) {
                return false;
            }
            parent = expected;
        }
        return true;
    }

    /** Whether every component of {@code f} below the root is spelled as its directory holds it. */
    // @req SEC-STATIC-001
    private boolean spelled(File f) throws IOException {
        Deque<String> segments = namesOf(f);
        if (segments == null) {
            return false;
        }
        String parent = rootPath;
        for (String name : segments) {
            String canonical = names.canonical(new File(parent, name));
            if (!names.exact(parent, name, canonical)) {
                return false;
            }
            parent = canonical;
        }
        return true;
    }

    private File file(String path) throws IOException {
        File f = new File(root, path);
        check(f, path);
        if (!spelled(f)) {
            throw new FileNotFoundException(path);
        }
        return f;
    }

    /** The path must have passed {@link #stat(String)} or another metadata method, which judge its spelling. */
    // @req IR-STATIC-001
    // @req FR-STATIC-006
    @Override
    public InputStream open(String path) throws IOException {
        File f = new File(root, path);
        String before = check(f, path);
        Runnable hook = afterCheck;
        if (hook != null) {
            hook.run();
        }
        InputStream in = new FileInputStream(f);
        boolean ok = false;
        try {
            ok = check(f, path).equals(before);
        } catch (FileNotFoundException e) {
            // the re-check refused it; answered like a missing file below
        } finally {
            if (!ok) {
                in.close();
            }
        }
        if (!ok) {
            throw new FileNotFoundException(path);
        }
        Runnable opened = afterOpen;
        if (opened != null) {
            opened.run();
        }
        return in;
    }

    /** {@code {length, lastModified}} of one {@code File} after one check, its spelling included. */
    // @req FR-STATIC-009
    long[] stat(String path) throws IOException {
        return stat(file(path));
    }

    /** As {@link #stat(String)} for a path whose spelling that already judged. */
    // @req FR-STATIC-009
    long[] statAgain(String path) throws IOException {
        File f = new File(root, path);
        check(f, path);
        return stat(f);
    }

    private static long[] stat(File f) {
        return new long[] {f.length(), f.lastModified()};
    }

    // @req IR-STATIC-001
    @Override
    public long length(String path) throws IOException {
        return file(path).length();
    }

    // @req IR-STATIC-001
    @Override
    public String etag(String path) throws IOException {
        long[] stat = stat(path);
        return FileResponder.etag(stat[0], stat[1]);
    }

    // @req IR-STATIC-001
    @Override
    public long modified(String path) throws IOException {
        return file(path).lastModified();
    }
}
