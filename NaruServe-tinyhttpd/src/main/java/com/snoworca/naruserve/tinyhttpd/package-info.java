/**
 * TinyHttpd {@code HttpAdapter}: the default HTTP engine behind {@code RestApp.create()}.
 *
 * <p>Module boundary: TinyHttpd ({@code com.snoworca.tinyhttpd}) types stay inside this module and out of every
 * public signature, except {@code TlsConfig} as the parameter of the TLS constructor; the only public class is
 * {@link com.snoworca.naruserve.tinyhttpd.TinyHttpdAdapter}.
 */
// @req FR-ENGINE-011
// @req FR-ENGINE-015
@org.jspecify.annotations.NullMarked
package com.snoworca.naruserve.tinyhttpd;
