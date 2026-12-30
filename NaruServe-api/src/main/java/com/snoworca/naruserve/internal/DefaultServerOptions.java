package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.Logger;
import com.snoworca.naruserve.ServerOptions;
import com.snoworca.naruserve.spi.ErrorRenderer;
import com.snoworca.naruserve.spi.ServerSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** The app's one {@link ServerOptions}: range checks on every setter, the defaults until set. Guarded by this. */
// @req IR-ENGINE-001
final class DefaultServerOptions implements ServerOptions {

    private static final long MAX_TIMEOUT_MILLIS = TimeUnit.HOURS.toMillis(1);

    private int maxWorkers = 64;
    private int maxSseStreams = 128;
    private final ServerSettings.Builder values = ServerSettings.builder().maxWorkers(maxWorkers)
            .maxSseStreams(maxSseStreams);
    private long bodyReadTimeoutMillis = BufferedBodyDeadline.DEFAULT_READ_TIMEOUT_MILLIS;
    private long responseTimeoutMillis = UnansweredRequests.DEFAULT_TIMEOUT_MILLIS;
    private int maxUpgradedConnections = ServerSettings.DEFAULT_MAX_UPGRADED_CONNECTIONS;

    // @req IR-ENGINE-001
    static int range(String name, int value, int max) {
        if (value < 1 || value > max) {
            throw new IllegalArgumentException(name + " must be in 1.." + max + ": " + value);
        }
        return value;
    }

    /** toMillis saturates, so an overflowing timeout lands above the maximum instead of wrapping. */
    // @req IR-ENGINE-001
    private static long millis(String name, long timeout, TimeUnit unit) {
        return millis(name, timeout, unit, 1);
    }

    private static long millis(String name, long timeout, TimeUnit unit, int maxHours) {
        Objects.requireNonNull(unit, "unit");
        long ms = unit.toMillis(timeout);
        // toMillis truncates: the nanos check keeps the maximum plus a fraction from passing as the maximum
        if (timeout < 1 || ms < 1 || unit.toNanos(timeout) > TimeUnit.HOURS.toNanos(maxHours)) {
            throw new IllegalArgumentException(name + " must be in 1 ms.." + maxHours + " h: " + timeout + " " + unit);
        }
        return ms;
    }

    // @req IR-ENGINE-001
    private static String name(String what, String value) {
        Objects.requireNonNull(value, what);
        if (value.isEmpty()) {
            throw new IllegalArgumentException(what + " must not be empty");
        }
        return value;
    }

    @Override
    public synchronized ServerOptions bindAddress(String address) {
        values.bindAddress(name("bindAddress", address));
        return this;
    }

    @Override
    public synchronized ServerOptions allowedHosts(String... names) {
        Objects.requireNonNull(names, "names");
        List<String> checked = new ArrayList<>(names.length);
        for (String n : names) {
            checked.add(name("allowedHosts name", n));
        }
        values.allowedHosts(checked);
        return this;
    }

    @Override
    public synchronized ServerOptions maxHeaderSize(int bytes) {
        values.maxHeaderSize(range("maxHeaderSize", bytes, 1048576));
        return this;
    }

    @Override
    public synchronized ServerOptions maxHeaderCount(int count) {
        values.maxHeaderCount(range("maxHeaderCount", count, 10000));
        return this;
    }

    @Override
    public synchronized ServerOptions maxRequestLineLength(int bytes) {
        values.maxRequestLineLength(range("maxRequestLineLength", bytes, 65534));
        return this;
    }

    @Override
    public synchronized ServerOptions headerTimeout(long timeout, TimeUnit unit) {
        values.headerTimeoutMillis(millis("headerTimeout", timeout, unit));
        return this;
    }

    @Override
    public synchronized ServerOptions bodyReadTimeout(long timeout, TimeUnit unit) {
        bodyReadTimeoutMillis = millis("bodyReadTimeout", timeout, unit);
        values.bodyReadTimeoutMillis(bodyReadTimeoutMillis);
        return this;
    }

    /** Read at the app's freeze for the time of a JSON or form body; the builder keeps its values private. */
    // @req SEC-ENGINE-011
    synchronized long bodyReadTimeoutMillis() {
        return bodyReadTimeoutMillis;
    }

    // @req SEC-ENGINE-012
    @Override
    public synchronized ServerOptions responseTimeout(long timeout, TimeUnit unit) {
        responseTimeoutMillis = millis("responseTimeout", timeout, unit, 24);
        return this;
    }

    /** Read at the app's freeze: the core, not the adapter, watches for the answer. */
    // @req SEC-ENGINE-012
    synchronized long responseTimeoutMillis() {
        return responseTimeoutMillis;
    }

    /** The most handlers the engine runs at once; a container may run more. */
    // @req SEC-ENGINE-012 AC-9
    synchronized int maxHandlerThreads() {
        return maxWorkers + maxSseStreams;
    }

    @Override
    public synchronized ServerOptions writeTimeout(long timeout, TimeUnit unit) {
        values.writeTimeoutMillis(millis("writeTimeout", timeout, unit));
        return this;
    }

    @Override
    public synchronized ServerOptions minBodyRate(int bytesPerSecond) {
        values.minBodyRate(range("minBodyRate", bytesPerSecond, 104857600));
        return this;
    }

    // @req SEC-ENGINE-013 AC-1
    @Override
    public synchronized ServerOptions minResponseRate(int bytesPerSecond) {
        values.minResponseRate(range("minResponseRate", bytesPerSecond, 104857600));
        return this;
    }

    @Override
    public synchronized ServerOptions maxWorkers(int workers) {
        maxWorkers = range("maxWorkers", workers, 1024);
        values.maxWorkers(maxWorkers);
        return this;
    }

    @Override
    public synchronized ServerOptions maxSseStreams(int streams) {
        maxSseStreams = range("maxSseStreams", streams, 1024);
        values.maxSseStreams(maxSseStreams);
        return this;
    }

    @Override
    public synchronized ServerOptions maxConnections(int connections) {
        values.maxConnections(range("maxConnections", connections, 65536));
        return this;
    }

    @Override
    public synchronized ServerOptions maxUpgradedConnections(int connections) {
        maxUpgradedConnections = range("maxUpgradedConnections", connections, 65536);
        values.maxUpgradedConnections(maxUpgradedConnections);
        return this;
    }

    /** Read at the app's freeze to size the WebSocket sender; the builder keeps its values private. */
    // @req FR-WS-007
    synchronized int maxUpgradedConnections() {
        return maxUpgradedConnections;
    }

    @Override
    public synchronized ServerOptions maxConnectionsPerAddress(int connections) {
        values.maxConnectionsPerAddress(range("maxConnectionsPerAddress", connections, 65536));
        return this;
    }

    /**
     * The immutable snapshot for {@code port}, with {@code log} wrapped in a {@link SafeLogger}. Throws
     * {@link IllegalStateException} when maxConnections is below maxWorkers + maxSseStreams.
     */
    // @req IR-ENGINE-001
    // @req IR-ENGINE-002
    // @req FR-ENGINE-004
    synchronized ServerSettings freeze(int port, Logger log, ErrorRenderer r) {
        ServerSettings s = values.port(port).logger(new SafeLogger(log)).errorRenderer(r).build();
        if (s.maxConnections() < s.maxWorkers() + s.maxSseStreams()) {
            throw new IllegalStateException("maxConnections (" + s.maxConnections() + ") must be at least maxWorkers ("
                    + s.maxWorkers() + ") + maxSseStreams (" + s.maxSseStreams() + ")");
        }
        return s;
    }

    /** True for 127.0.0.0/8, ::1 and localhost, the binds that need no LAN warning. */
    // @req FR-ENGINE-002
    static boolean isLoopback(String address) {
        String a = address.startsWith("[") && address.endsWith("]") ? address.substring(1, address.length() - 1)
                : address;
        return a.equalsIgnoreCase("localhost") || a.equals("::1") || a.equals("0:0:0:0:0:0:0:1")
                || a.matches("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}");
    }
}
