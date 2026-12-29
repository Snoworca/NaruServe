package com.snoworca.naruserve.internal;

import java.util.*;

/** Immutable current-layer view on the single request object. */
// @req FR-HTTP-027 AC-1 AC-3 AC-4
final class RequestView {
    final String path,baseUrl;
    /** The path that layers are matched with: {@link #path}, or its raw form where the view shows a decoded path. */
    final String raw;
    final Map<String,Object> params;
    RequestView(String path,String baseUrl,Map<String,?> params) { this(path,path,baseUrl,params); }
    RequestView(String path,String raw,String baseUrl,Map<String,?> params) {
        this.path=path; this.raw=raw; this.baseUrl=baseUrl;
        Map<String,Object> copy=new LinkedHashMap<>();
        for(Map.Entry<String,?> e:params.entrySet()) {
            Object value=e.getValue();
            if(value instanceof List<?>) value=Collections.unmodifiableList(new ArrayList<>((List<?>)value));
            copy.put(e.getKey(),value);
        }
        this.params=Collections.unmodifiableMap(HttpParameters.ordered(copy));
    }
    RequestView withParams(Map<String,?> params) { return new RequestView(path,raw,baseUrl,params); }
}
