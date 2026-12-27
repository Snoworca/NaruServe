package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.spi.AppFactory;
import com.snoworca.naruserve.spi.HttpAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.ServiceLoader;

/**
 * {@link AppFactory} lookup for the two {@code RestApp.create} methods; public only because RestApp lives in another
 * package.
 */
// @req FR-APP-001
// @req FR-DX-016
public final class AppFactoryLoader {

    private AppFactoryLoader() {
    }

    /** The app of the single provider {@code loader} exposes; never consults the thread context class loader. */
    // @req FR-APP-001
    public static RestApp create(ClassLoader loader) {
        return find(loader).create();
    }

    /** {@link #create(ClassLoader)} on {@code adapter}; a null adapter fails before the lookup. */
    // @req FR-DX-016
    public static RestApp create(ClassLoader loader, HttpAdapter adapter) {
        Objects.requireNonNull(adapter, "adapter");
        return find(loader).create(adapter);
    }

    private static AppFactory find(ClassLoader loader) {
        List<AppFactory> found = new ArrayList<>();
        for (AppFactory f : ServiceLoader.load(AppFactory.class, loader)) {
            found.add(f);
        }
        if (found.isEmpty()) {
            throw new IllegalStateException("No " + AppFactory.class.getName() + " provider found. Add the "
                    + "com.snoworca.naruserve:naruserve module to use RestApp.create(), or assemble the app with "
                    + "RestApp.builder().httpAdapter(...).jsonCodec(...).build()");
        }
        if (found.size() > 1) {
            List<String> names = new ArrayList<>();
            for (AppFactory f : found) {
                names.add(f.getClass().getName());
            }
            throw new IllegalStateException("More than one " + AppFactory.class.getName() + " provider found: "
                    + names + "; keep exactly one on the class path");
        }
        return found.get(0);
    }
}
