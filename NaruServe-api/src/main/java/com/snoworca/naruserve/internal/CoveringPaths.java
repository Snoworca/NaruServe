package com.snoworca.naruserve.internal;

import org.jspecify.annotations.Nullable;

/** The covering forms one request needs, each computed when a layer first asks for it. */
// @req SEC-ROUTE-001 AC-3 AC-7
final class CoveringPaths {

    private final String requestPath;
    private @Nullable Boolean parentSegment;
    private @Nullable String path;
    private boolean differs;
    private @Nullable CoveringPath form;

    CoveringPaths(String requestPath) {
        this.requestPath = requestPath;
    }

    /** Whether the whole request path holds a {@code ..} segment, also when the current view has cut it off. */
    boolean parentSegment() {
        Boolean known = parentSegment;
        if (known == null) {
            CoveringPath whole = of(requestPath, false);
            known = whole != null && whole.parent;
            parentSegment = known;
        }
        return known;
    }

    /**
     * The form of {@code view}, the path the current layer sees; null when it equals the path, unless {@code always}.
     * A request view keeps its path object, so the last one is recognised by identity.
     */
    @Nullable CoveringPath of(String view, boolean always) {
        if (view != path) {
            path = view;
            differs = CoveringPath.differs(view);
            form = null;
        }
        if (form == null && (differs || always)) {
            form = new CoveringPath(view);
        }
        return differs || always ? form : null;
    }
}
