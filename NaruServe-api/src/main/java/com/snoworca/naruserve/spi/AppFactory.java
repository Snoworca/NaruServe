package com.snoworca.naruserve.spi;

import com.snoworca.naruserve.RestApp;

/** Bootstrap SPI behind {@link RestApp#create()}; the NaruServe module provides the one implementation. */
// @req FR-APP-001
// @req IR-HTTP-015
public interface AppFactory {

    RestApp create();

    /**
     * An app like that of {@link #create()} but on {@code adapter}, for example one that serves TLS.
     *
     * @throws UnsupportedOperationException when the provider does not override this method
     */
    // @req IR-HTTP-015
    default RestApp create(HttpAdapter adapter) {
        throw new UnsupportedOperationException(getClass().getName()
                + " cannot create an app for a given adapter; use RestApp.builder().httpAdapter(...)");
    }
}
