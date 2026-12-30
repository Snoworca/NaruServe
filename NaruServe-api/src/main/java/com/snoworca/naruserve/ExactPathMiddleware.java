package com.snoworca.naruserve;

/**
 * Middleware that answers for the path it is mounted on instead of guarding it, such as a reverse proxy. Ordinary
 * middleware mounted with {@code use(path, mw)} also runs for other spellings of that path ({@code /%61pi} for
 * {@code /api}), so that a check cannot be missed; this one runs only when the path matches as the client wrote it,
 * like a route.
 */
// @req SEC-ROUTE-001 AC-6
@FunctionalInterface
public interface ExactPathMiddleware extends Middleware {
}
