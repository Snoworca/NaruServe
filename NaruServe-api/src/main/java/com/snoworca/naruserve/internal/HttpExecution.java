package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.*;
import java.util.*;
import org.jspecify.annotations.Nullable;

/** Per-request cursors and execution ownership. User callbacks and IO run outside the state monitor. */
// @req FR-APP-022 AC-1 AC-2 AC-3 AC-5; FR-APP-023 AC-1 AC-3 AC-4 AC-5 AC-7 AC-8
final class HttpExecution {
    private final DefaultRequest request;
    private final DefaultResponse response;
    private final AppLifecycle lifecycle;
    private final ErrorPath errors;
    private final Runnable finalHandler,terminalLog;
    private final Object state=new Object();
    private final Deque<Runnable> queued=new ArrayDeque<>();
    private @Nullable Thread owner;
    private boolean terminal,cleaned,cancelled,cleaning,registered,releasing,transportReleased;
    private Runnable releaseRequest=()->{};
    private final Set<Object> leases=Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());
    private final RouterCursor root;
    private final CoveringPaths covered;
    /** Set once path-mounted middleware was reached with a path that names more than one place; no later layer may answer. */
    private @Nullable HttpException refusal;
    /** Of a WebSocket upgrade; null for every other request. */
    private final @Nullable UpgradeChain upgrade;
    private boolean handedOver;

    HttpExecution(HttpRouter router,DefaultRequest request,DefaultResponse response,AppLifecycle lifecycle,
                  ErrorPath errors,Runnable finalHandler,Runnable terminalLog) {
        this(router,request,response,lifecycle,errors,finalHandler,terminalLog,null);
    }
    HttpExecution(HttpRouter router,DefaultRequest request,DefaultResponse response,AppLifecycle lifecycle,
                  ErrorPath errors,Runnable finalHandler,Runnable terminalLog,@Nullable UpgradeChain upgrade) {
        this.upgrade=upgrade;
        this.request=request; this.covered=new CoveringPaths(request.rawPath()); this.response=response; this.lifecycle=lifecycle; this.errors=errors;
        this.finalHandler=finalHandler; this.terminalLog=terminalLog; this.root=new RouterCursor(router,null,null,false,false,false);
        response.listenerLogger(errors.logger); // FR-HTTP-035 AC-4: a failing onAbort listener logs to the app
        request.listenerLogger(errors.logger);
        response.onDone(this::responseDone);
    }
    /** Guarded by state: the pending check of {@link #expire}, and what schedules it. */
    private java.util.concurrent.@Nullable ScheduledFuture<?> expiry;
    private @Nullable UnansweredRequests unanswered;

    // @req SEC-ENGINE-012
    HttpExecution unanswered(UnansweredRequests requests) { synchronized(state) { unanswered=requests; } return this; }
    /** Caller holds state. */
    private void stopWatching() {
        if(expiry!=null) { expiry.cancel(false);expiry=null; }
    }
    /** No callback runs any more: from here the answer must come within the response timeout. */
    private void watchUnanswered() {
        synchronized(state) {
            if(unanswered==null || terminal || cancelled || handedOver || owner!=null || response.state()!=ResponseState.NEW)return;
            stopWatching();
            expiry=unanswered.watch(this::expire);
        }
    }
    /** An open Deferred keeps its request and is only reported; any other unanswered request gets 503. */
    // @req SEC-ENGINE-012
    private void expire() {
        boolean leased;UnansweredRequests requests;
        synchronized(state) {
            expiry=null;requests=unanswered;
            if(requests==null || terminal || cancelled || handedOver || owner!=null || response.state()!=ResponseState.NEW)return;
            leased=!leases.isEmpty();
        }
        // The logger and the write of the answer may block; the clock of every other request must not wait for them.
        requests.answer(()->{
            if(response.state()!=ResponseState.NEW)return; // answered while this waited for a thread
            errors.logger.warn("request "+request.requestId()+" "+AccessLog.escape(request.methodToken())+" "+AccessLog.escape(request.rawPath())
                    +" has no answer "+requests.timeoutMillis()+" ms after its handler returned; "
                    +(leased?"its Deferred is still open and holds a worker":"answering 503"));
            if(!leased)submit(()->{
                if(response.state()==ResponseState.NEW)FinalHandler.finish(request,response,new HttpException(503),errors);
            });
        },failure->{
            // An answer of the app that came first makes this one fail and leaves nothing to report.
            if(response.state()==ResponseState.NEW)request.logFailure(failure,errors.logger);
        });
    }
    void start(com.snoworca.naruserve.spi.HttpExchange exchange) {
        // Adapter/user-provided hooks run outside our monitor. Even an already-closed lifecycle releases this hold.
        releaseRequest=Objects.requireNonNull(exchange.retainRequest(),"request retention release");
        synchronized(state) { registered=lifecycle.registerHttp(this); }
        if(!registered) { cancel();return; }
        exchange.onAbort(this::cancel);
        submit(()->root.advance(null));
    }
    /**
     * Runs the middleware of a WebSocket upgrade and waits for it on the calling adapter thread. True when all of it
     * continued and nothing answered: the exchange then belongs to the session and this execution is over. False when
     * the request was answered, failed or ended, or when no middleware is left that could still continue it.
     */
    // @req SEC-WS-001 AC-4 AC-6
    boolean runUpgrade(com.snoworca.naruserve.spi.HttpExchange exchange) {
        UpgradeChain chain=Objects.requireNonNull(upgrade,"upgrade");
        start(exchange);
        boolean stopped=false;
        synchronized(state) {
            while(!stopped && !terminal && !cancelled && (response.state()==ResponseState.NEW || owner!=null)) {
                if(owner==null && queued.isEmpty() && (chain.complete || leases.isEmpty()))break;
                // Every change below notifies; the timeout covers a response that another thread starts to write.
                try { state.wait(100); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt();stopped=true; }
            }
            handedOver=!stopped && !terminal && !cancelled && response.state()==ResponseState.NEW && owner==null;
            if(handedOver)stopWatching();
            if(handedOver && chain.complete)unregister(); // the shutdown closes sessions itself
        }
        if(stopped)cancel();
        if(!handedOver || !chain.complete)return false;
        releaseRequest.run();
        return true;
    }
    /** Terminal cancellation revokes leases and queued callbacks; active user code keeps its ownership. */
    void cancel() {
        synchronized(state) { if(cancelled)return;cancelled=true;leases.clear();queued.clear();stopWatching();state.notifyAll(); }
        try { response.abortByExchange(); } finally { cleanupIfIdle(); }
    }
    private void responseDone() {
        synchronized(state) {
            if(terminal)return;terminal=true;stopWatching();state.notifyAll();
            if(response.state()==ResponseState.ABORTED){cancelled=true;leases.clear();queued.clear();}
        }
        try { terminalLog.run(); } finally { cleanupIfIdle(); }
    }
    /** Caller holds state; adapter/user callbacks and physical resource cleanup never run there. */
    private boolean idle() { return terminal && owner==null && queued.isEmpty() && leases.isEmpty(); }
    private void cleanupIfIdle() {
        boolean releaseResources;
        synchronized(state) {
            if(!idle() || cleaning || releasing)return;
            releaseResources=!cleaned;
            if(releaseResources) { cleaned=true;cleaning=true; }
        }
        if(releaseResources) {
            try {
                try { request.releaseUploads(); }
                finally {
                    try { request.closeBody(); }
                    catch(Exception failure) { errors.logger.error("request input close failed",failure); }
                }
            } finally {
                synchronized(state) { cleaning=false; }
                releaseIfIdle();
            }
        } else releaseIfIdle();
    }
    /** Input cleanup, adapter release, and new callback admission share one app-ownership registration. */
    private void releaseIfIdle() {
        synchronized(state) {
            if(!idle() || cleaning || releasing)return;
            if(transportReleased) { unregister();return; }
            releasing=true;
        }
        try { releaseRequest.run(); }
        catch(Throwable failure) { errors.logger.error("request retention release failed",failure); }
        finally {
            synchronized(state) {
                transportReleased=true;releasing=false;
                if(idle() && !cleaning)unregister();
            }
        }
    }
    /** Caller holds state; lifecycle set bookkeeping invokes no adapter/user code and acquires no request lock. */
    private void unregister() {
        if(registered) { registered=false;lifecycle.releaseHttp(this); }
    }
    private void submit(Runnable task) {
        boolean nested;
        synchronized(state) {
            if(cancelled || handedOver || lifecycle.httpClosed() || response.state()==ResponseState.ABORTED)return;
            if(owner!=null && owner!=Thread.currentThread()) { queued.add(task);return; }
            nested=owner!=null;
            if(!nested) {
                // A valid post-response continuation owns app lifetime again, without resurrecting closed input.
                if(!registered) {
                    if(!lifecycle.registerHttp(this))return;
                    registered=true;
                }
                owner=Thread.currentThread();stopWatching();
            }
        }
        if(nested) { lifecycle.withRequest(task);return; }
        try {
            Runnable next=task;
            for(;;) {
                lifecycle.withRequest(next);
                synchronized(state) { next=queued.poll(); }
                if(next!=null)continue;
                response.callbackReturned();
                synchronized(state) {
                    next=queued.poll();
                    if(next==null) { owner=null; break; }
                }
            }
        } catch(Error fatal) {
            response.abort(fatal);
            request.logFailure(fatal,errors.logger); // SEC-APP-031 AC-5: the adapter reports only a closed connection
            synchronized(state) { queued.clear(); owner=null; }
            throw fatal;
        } finally {
            synchronized(state) { if(owner==Thread.currentThread())owner=null;state.notifyAll(); }
            watchUnanswered();
            cleanupIfIdle();
        }
    }
    private void callback(Middleware callback,Next next) {
        try {
            if(callback instanceof AsyncMiddleware) {
                Deferred result=Objects.requireNonNull(((AsyncMiddleware)callback).handler.handle(request,response,next),"async result");
                Object lease=new Object();
                synchronized(state) { if(cancelled)return;leases.add(lease); }
                result.onRejected(next::error);
                result.onSettled(()->{
                    synchronized(state) { leases.remove(lease);state.notifyAll(); }
                    cleanupIfIdle();
                });
            } else callback.handle(request,response,next);
        } catch(Exception failure) { next.error(failure); }
    }
    private void errorCallback(ErrorMiddleware callback,Throwable error,Next next) {
        try { callback.handle(error,request,response,next); }
        catch(Exception failure) { next.error(failure); }
    }
    /** Router completion is deferred like the pinned router's setImmediate(done). */
    private void defer(Runnable task) {
        synchronized(state) {
            if(owner!=null) { queued.add(task);return; }
        }
        submit(task);
    }
    private static final int NORMAL=0,ROUTE=1,ROUTER=2,ERROR=3;
    private static final class Flow {
        final int kind;final @Nullable Throwable error;
        Flow(int kind,@Nullable Throwable error) { this.kind=kind;this.error=error; }
    }
    private static final Flow RUN=new Flow(NORMAL,null),SKIP_ROUTE=new Flow(ROUTE,null),EXIT_ROUTER=new Flow(ROUTER,null);
    private static final class ParamRecord {
        final Object match;
        @Nullable Object value;
        Flow result=RUN;
        ParamRecord(Object match) { this.match=match;this.value=match; }
    }
    private final class RouterCursor {
        final HttpRouter router;
        final @Nullable RouterCursor parent;
        final @Nullable RequestView savedMount;
        final Map<String,Object> inherited;
        final Map<String,ParamRecord> paramCache=new HashMap<>();
        final Set<String> options=new TreeSet<>();
        /** Only the middleware of this Router runs: its mount matched the covering form and not the raw path. */
        final boolean guardsOnly;
        /** Whether the mount of this Router or of an enclosing one is {@link HttpPathSpec#movable} or cut in two ways. */
        // @req SEC-ROUTE-002 AC-2 AC-3 AC-4
        final boolean movable;
        /** Whether such a mount is cut in two ways, so that only a raw match in this Router reads a route's values. */
        // @req SEC-ROUTE-002 AC-9
        final boolean rawValuesOnly;
        /** Whether the mount matched in another spelling and left a view in which repeated slashes are merged. */
        // @req SEC-ROUTE-002 AC-7
        final boolean slashesMerged;
        int index,sync;
        RouterCursor(HttpRouter router,@Nullable RouterCursor parent,@Nullable RequestView savedMount,boolean guardsOnly,boolean movable,boolean rawValuesOnly) {
            this.router=router;this.parent=parent;this.savedMount=savedMount;this.guardsOnly=guardsOnly;this.movable=movable;this.rawValuesOnly=rawValuesOnly;
            slashesMerged=parent!=null && parent.slashesMerged || guardsOnly && savedMount!=null && savedMount.raw.contains("//");
            inherited=savedMount==null?Collections.emptyMap():savedMount.params;
        }
        void exit(@Nullable Throwable error) {
            defer(()->{
                if(upgrade!=null) {
                    if(error!=null) { upgrade.failure.handle(error);return; }
                    upgrade.settle(request);
                }
                if(error==null && request.methodToken().equals("OPTIONS") && !options.isEmpty() && response.state()==ResponseState.NEW) {
                    String allow=com.snoworca.naruserve.common.HttpHeaderValues.commaSeparated(options);
                    response.header("Allow",allow).header("Content-Type","text/plain").header("X-Content-Type-Options","nosniff");
                    response.send(allow.getBytes(java.nio.charset.StandardCharsets.UTF_8));return;
                }
                if(parent==null) {
                    if(error==null)finalHandler.run();else FinalHandler.finish(request,response,error,errors);
                }else{
                    RequestView saved=Objects.requireNonNull(savedMount);
                    request.applyView(upgrade==null?saved:saved.withParams(request.pathParams()));parent.advance(error);
                }
            });
        }
        /** Every layer of this Router was passed; for an upgrade the end of the app's stack is the ws route. */
        // @req SEC-WS-001 AC-5
        void end(@Nullable Throwable error) {
            if(upgrade==null || parent!=null || error!=null || upgrade.routeReached) { exit(error);return; }
            upgrade.routeReached=true;
            new Parameters(this,new ArrayList<>(request.pathParams().keySet()),null,()->upgrade.complete=true).advance(RUN);
        }
        void advance(@Nullable Throwable failed) {
            Throwable error=failed==null?refusal:failed;
            if(upgrade!=null) {
                if(error!=null) { exit(error);return; }
                upgrade.settle(request);
            }
            if(index>=router.layers.length) { end(error);return; }
            if(++sync>100) { defer(()->advance(error));return; }
            if(error!=null)request.logFailure(error,errors.logger);
            Throwable pending=error;
            for(;;) {
                HttpRouter.Layer[] layers=router.layers;
                if(index>=layers.length) { end(pending);return; }
                HttpRouter.Layer layer=layers[index++];HttpPathSpec.Match matched;
                if(guardsOnly && (layer.route!=null || layer.middleware instanceof ExactPathMiddleware))continue;
                if(upgrade!=null && (layer.route!=null || layer.middleware instanceof HttpRouter.StaticMiddleware))continue;
                String path=request.view().raw;
                try { matched=layer.route!=null?layer.path.match(path):layer.path.matchPrefix(path); }
                catch(Exception failure) { if(upgrade!=null) { exit(failure);return; }if(pending==null){pending=failure;request.logFailure(failure,errors.logger);}continue; }
                if(matched==null && layer.route!=null)continue;
                if(pending!=null && layer.error==null || pending==null && layer.error!=null)continue;
                if(layer.route==null) {
                    // Error middleware can clear an error, and a Router that guards nothing has only routes and the param
                    // callbacks of its mount: neither may see a value that no route reads. Read once, since middleware can
                    // be added to a Router while requests run.
                    // @req SEC-ROUTE-001 AC-11 AC-12
                    boolean rawOnly=layer.error!=null || layer.child!=null && !layer.child.guards();
                    CoveringPath form=rawOnly?null:covering(layer);
                    HttpPathSpec.Match other=form==null?null:layer.path.matchCovering(form);
                    HttpPathSpec.Match sent=matched!=null || form==null || rawValuesOnly?matched:layer.path.matchSent(form,movable);
                    if(pending==null && refuses(layer,form,sent,other)) {
                        refusal=new HttpException(400);
                        if(upgrade!=null) { exit(refusal);return; }
                        pending=refusal;request.logFailure(refusal,errors.logger);continue;
                    }
                    matched=sent!=null?sent:other;
                }
                if(layer.route!=null && !layer.route.handles(request.methodToken())) {
                    if(request.methodToken().equals("OPTIONS"))options.addAll(layer.route.methods());
                    if(!request.methodToken().equals("HEAD"))continue;
                }
                if(matched==null)continue;
                HttpPathSpec.Match match=matched;
                Map<String,Object> params=router.mergeParams?HttpParameters.merge(match.params,inherited):match.params;
                request.applyView(request.view().withParams(upgrade==null?params:upgrade.params(params)));
                Throwable layerError=pending;
                new Parameters(this,new ArrayList<>(match.params.keySet()),layerError,()->{
                    try { dispatch(layer,match,layerError); } finally { sync=0; }
                }).advance(RUN);
                return;
            }
        }
        /**
         * Whether the path names more than one place for this use or mount: it holds a parent segment, or the path as
         * sent and its covering form give the layer other captured values or a mounted Router another remainder, or only
         * the covering form matches although a route may read other values: the mount captures some, the raw path has
         * other segments, or other letters that are equal only after case folding, as the ws routes compare them.
         * Running the layer for one reading skips a check of the other one, and running it for both lets one grant what
         * only the other may use, so neither runs.
         */
        // @req SEC-ROUTE-001 AC-3 AC-6 AC-9 AC-10 AC-13 AC-14 AC-15; SEC-ROUTE-002 AC-3 AC-4 AC-10
        private boolean refuses(HttpRouter.Layer layer,@Nullable CoveringPath form,HttpPathSpec.@Nullable Match sent,HttpPathSpec.@Nullable Match other) {
            if(layer.path.rootPrefix || layer.middleware instanceof ExactPathMiddleware)return false;
            if(covered.parentSegment())return true;
            HttpPathSpec.Match used=sent==null?other:sent;
            if(used!=null && used.rest!=null && covered.redivided())return true; // not the raw path itself
            if(used!=null && (!used.params.isEmpty() || readsBelowMovable(layer)) && isReadApart(layer,used))return true;
            if(form!=null && layer.path.isRoutedApart(form,request.view().raw,used,layer.child!=null))return true;
            if(other==null)return false;
            if(sent==null)return !other.params.isEmpty() || other.folded && upgrade==null || readsBelowMovable(layer);
            String path=request.view().raw;
            return !(CoveringPath.sameCaptures(sent.params,other.params)
                    && (layer.child==null || CoveringPath.sameRest(other.rest(path),sent.rest(path))));
        }
        /**
         * Whether a route can cut the values of {@code used} in another way although it matched: below a mount that
         * matched in another spelling not even a raw match says how a route reads merged slashes or two spellings.
         */
        // @req SEC-ROUTE-002 AC-7 AC-8 AC-11
        private boolean isReadApart(HttpRouter.Layer layer,HttpPathSpec.Match used) {
            return slashesMerged || guardsOnly && layer.path.isCutInTwoWays(movable)
                    || movable && used.rest!=null && request.rawPath().contains("//")
                    || layer.path.isSpelledInTwoWays(request.rawPath(),movable);
        }
        /** Whether a check of this layer can read a value that depends on where a movable mount ended. */
        // @req SEC-ROUTE-002 AC-3 AC-4
        private boolean readsBelowMovable(HttpRouter.Layer layer) {
            return layer.child!=null?movable || layer.path.movable:movable && router.mergeParams && !inherited.isEmpty();
        }
        /** The covering form of the path for this use or mount; null where that form cannot differ. */
        // @req SEC-ROUTE-001 AC-4 AC-6 AC-7
        private @Nullable CoveringPath covering(HttpRouter.Layer layer) {
            return layer.middleware instanceof ExactPathMiddleware?null:covered.of(request.view().raw,layer.path.encoded);
        }
        void dispatch(HttpRouter.Layer layer,HttpPathSpec.Match matched,@Nullable Throwable layerError) {
            if(layer.route!=null) { new RouteCursor(this,layer.route).advance(null);return; }
            RequestView saved=request.view();RequestView prefix=null;
            // An upgrade keeps the whole decoded path for the middleware of the app itself (FR-WS-001).
            if(!matched.matchedPath.isEmpty() && (upgrade==null || parent!=null || layer.child!=null)) {
                String rest=matched.rest(saved.raw);
                String consumed=matched.matchedPath;
                String base=saved.baseUrl+(consumed.endsWith("/")?consumed.substring(0,consumed.length()-1):consumed);
                request.applyView(new RequestView(upgrade==null?rest:DefaultRequest.decodePath(rest),rest,base,saved.params));prefix=saved;
            }
            if(layer.child!=null) {
                boolean twoWays=layer.path.isCutInTwoWays(movable);
                new RouterCursor(layer.child,this,saved,guardsOnly || matched.rest!=null,movable || layer.path.movable || twoWays,
                        rawValuesOnly || twoWays).advance(null);return;
            }
            Next next=new Continue(this,null,prefix);
            if(layer.error!=null)errorCallback(layer.error,Objects.requireNonNull(layerError),next);
            else callback(layer.middleware,next);
        }
    }
    /** One layer's ordered preprocessing cursor. Its cache belongs to this router invocation. */
    private final class Parameters {
        final RouterCursor router;
        final List<String> keys;
        final Runnable complete;
        final @Nullable Throwable layerError;
        int keyIndex,hookIndex;
        String name="";
        @Nullable ParamHandler[] hooks;
        @Nullable ParamRecord record;
        Parameters(RouterCursor router,List<String> keys,@Nullable Throwable layerError,Runnable complete) {
            this.router=router;this.keys=keys;this.layerError=layerError;this.complete=complete;
        }
        void restore(@Nullable Object value) {
            if(value instanceof List<?>)request.paramValues(name,HttpParameters.values(value));
            else request.param(name,(String)value);
        }
        void advance(Flow flow) {
            if(record!=null) {
                record.value=request.pathParams().get(name);
                if(flow.kind!=NORMAL)record.result=flow;
            }
            if(flow.kind!=NORMAL) { finish(flow);return; }
            for(;;) {
                if(hooks!=null && hookIndex<hooks.length) {
                    ParamHandler hook=hooks[hookIndex++];ParamRecord active=Objects.requireNonNull(record);
                    Next next=new Next() {
                        public void run() { submit(()->advance(RUN)); }
                        public void route() { submit(()->advance(SKIP_ROUTE)); }
                        public void router() { submit(()->advance(EXIT_ROUTER)); }
                        public void error(Throwable failure) {
                            Objects.requireNonNull(failure,"error");submit(()->advance(new Flow(ERROR,failure)));
                        }
                    };
                    try { hook.handle(request,response,next,HttpParameters.values(active.match),name); }
                    catch(Exception failure) { next.error(failure); }
                    return;
                }
                record=null;hooks=null;
                if(keyIndex>=keys.size()) { complete.run();return; }
                name=keys.get(keyIndex++);Object value=request.pathParams().get(name);
                ParamHandler[] callbacks=router.router.paramHooks.get(name);
                if(value==null || callbacks==null)continue;
                ParamRecord prior=router.paramCache.get(name);
                boolean same=prior!=null && (value instanceof String?value.equals(prior.match):value==prior.match);
                if(prior!=null && (same || prior.result.kind!=NORMAL && prior.result.kind!=ROUTE)) {
                    restore(prior.value);
                    if(prior.result.kind!=NORMAL) { finish(prior.result);return; }
                    continue;
                }
                record=new ParamRecord(value);router.paramCache.put(name,record);
                hooks=callbacks;hookIndex=0;
            }
        }
        void finish(Flow flow) {
            if(layerError!=null)router.advance(layerError);
            else if(flow.kind==ROUTER)router.exit(null);
            else router.advance(flow.error);
        }
    }
    private final class RouteCursor {
        final RouterCursor parent;
        final HttpRouter.Route route;
        final String effectiveMethod;
        int index,sync;
        RouteCursor(RouterCursor parent,HttpRouter.Route route) {
            this.parent=parent;this.route=route;
            effectiveMethod=request.methodToken().equals("HEAD") && !route.has("HEAD")?"GET":request.methodToken();
        }
        void advance(@Nullable Throwable error) {
            if(error!=null) { parent.advance(error);return; }
            HttpRouter.Handler[] handlers=route.handlers;
            if(index>=handlers.length) { parent.advance(null);return; }
            if(++sync>100) { defer(()->advance(null));return; }
            while(index<handlers.length) {
                HttpRouter.Handler handler=handlers[index++];
                if(!handler.method.isEmpty() && !handler.method.equals("*") && !handler.method.equals(effectiveMethod))continue;
                try { request.decodeQuery(); }
                catch(Exception failure) { parent.advance(failure);return; }
                try { callback(handler.callback,new Continue(parent,this,null)); } finally { sync=0; }
                return;
            }
            parent.advance(null);
        }
    }
    private final class Continue implements Next {
        final RouterCursor router;
        final @Nullable RouteCursor route;
        final @Nullable RequestView prefix;
        Continue(RouterCursor router,@Nullable RouteCursor route,@Nullable RequestView prefix) {
            this.router=router;this.route=route;this.prefix=prefix;
        }
        void restorePrefix() {
            if(prefix!=null)request.applyView(prefix.withParams(request.pathParams()));
        }
        @Override public void run() { submit(()->{restorePrefix();if(route==null)router.advance(null);else route.advance(null);}); }
        @Override public void error(Throwable error) {
            Objects.requireNonNull(error,"error");submit(()->{restorePrefix();if(route==null)router.advance(error);else route.advance(error);});
        }
        @Override public void route() { submit(()->{restorePrefix();router.advance(null);}); }
        @Override public void router() { submit(()->{restorePrefix();router.exit(null);}); }
    }
}
