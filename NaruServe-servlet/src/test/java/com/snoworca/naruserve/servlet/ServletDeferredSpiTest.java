package com.snoworca.naruserve.servlet;

import com.snoworca.naruserve.spi.ExchangeHandler;
import com.snoworca.naruserve.spi.HttpExchange;
import com.snoworca.naruserve.spi.StreamDrain;
import com.snoworca.naruserve.testing.TestSupport;
import java.io.*;
import java.lang.reflect.Field;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.servlet.*;
import javax.servlet.http.*;
import org.eclipse.jetty.servlet.ServletContextHandler;
import org.junit.*;
import static org.junit.Assert.*;

/** Existing SPI callbacks over real Jetty: no new core routing API is needed to establish adapter ownership. */
public class ServletDeferredSpiTest {
    @Rule public final ContainerRule container = new ContainerRule();
    private ServletAdapter adapter;
    private final ExecutorService clients = Executors.newFixedThreadPool(8);
    private final ExecutorService callbacks = Executors.newFixedThreadPool(4);
    private final BlockingQueue<HttpExchange> exchanges = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> returned = new LinkedBlockingQueue<>();
    private final AtomicInteger starts = new AtomicInteger(), completes = new AtomicInteger();
    private volatile long ordinaryTimeout;
    private final AtomicReference<Runnable> asyncStartHook = new AtomicReference<>();
    private final AtomicReference<Runnable> afterFlush = new AtomicReference<>();
    private final AtomicReference<String> setupIoFailure = new AtomicReference<>();
    private final AtomicReference<IOException> streamWriteFailure = new AtomicReference<>();
    private final List<CountDownLatch> releases = new ArrayList<>();

    @After public void cleanup() throws Exception {
        for(CountDownLatch release:releases) release.countDown();
        if(adapter!=null) {adapter.stop(0,TimeUnit.MILLISECONDS);adapter.release();}
        callbacks.shutdownNow();clients.shutdownNow();
        assertTrue("callback threads leaked",callbacks.awaitTermination(5,TimeUnit.SECONDS));
        assertTrue("client threads leaked",clients.awaitTermination(12,TimeUnit.SECONDS));
    }
    private void start(ExchangeHandler handler) throws Exception { start(handler,true); }
    private void start(ExchangeHandler handler,boolean asyncSupported) throws Exception {
        adapter=new ServletAdapter();adapter.bind(TestSupport.settings().maxSseStreams(1)
                .errorRenderer(status -> "{\"error\":{\"status\":"+status+"}}") .build(),handler);
        container.filter((request,response,chain)->{
            HttpServletRequestWrapper wrapper=new HttpServletRequestWrapper((HttpServletRequest)request) {
                @Override public AsyncContext startAsync() {
                    AsyncContext real=super.startAsync();starts.incrementAndGet();
                    if(ordinaryTimeout>0) real.setTimeout(ordinaryTimeout);
                    AsyncContext tracked=RecordingRequest.delegating(AsyncContext.class,real,name->{if(name.equals("complete"))completes.incrementAndGet();});
                    Runnable hook=asyncStartHook.getAndSet(null);if(hook!=null)hook.run();
                    return tracked;
                }
            };
            HttpServletResponseWrapper responseWrapper=new HttpServletResponseWrapper((HttpServletResponse)response) {
                @Override public void flushBuffer() throws IOException {
                    if(setupIoFailure.compareAndSet("flush",null))throw new IOException("injected SSE setup flush failure");
                    super.flushBuffer();
                    Runnable hook=afterFlush.getAndSet(null);if(hook!=null)hook.run();
                }
                @Override public ServletOutputStream getOutputStream() throws IOException {
                    if(setupIoFailure.compareAndSet("output",null))throw new IOException("injected SSE setup output acquisition failure");
                    ServletOutputStream delegate=super.getOutputStream();
                    return new ServletOutputStream(){
                        private void checkWrite()throws IOException{IOException failure=streamWriteFailure.getAndSet(null);if(failure!=null)throw failure;}
                        @Override public boolean isReady(){return delegate.isReady();}
                        @Override public void setWriteListener(WriteListener listener){delegate.setWriteListener(listener);}
                        @Override public void write(int value)throws IOException{checkWrite();delegate.write(value);}
                        @Override public void write(byte[] bytes,int offset,int length)throws IOException{checkWrite();delegate.write(bytes,offset,length);}
                        @Override public void flush()throws IOException{delegate.flush();}
                    };
                }
            };
            try {chain.doFilter(wrapper,responseWrapper);} finally {returned.offer(wrapper.getRequestURI());}
        });
        container.servlet(new NaruServeServlet(adapter,""),"/*","/",holder -> holder.setAsyncSupported(asyncSupported));
    }
    private Future<SharedApp.Reply> request(String path) { return clients.submit(()->SharedApp.http(container.port(),"GET",path,null)); }
    private HttpExchange next() throws Exception {HttpExchange ex=exchanges.poll(5,TimeUnit.SECONDS);assertNotNull("handler did not receive exchange",ex);return ex;}
    private void returned() throws Exception {assertNotNull("initial service callback did not return",returned.poll(5,TimeUnit.SECONDS));}
    private static void pending(Future<?> reply) throws Exception {
        try {reply.get(150,TimeUnit.MILLISECONDS);fail("request ended before its SPI completion");}
        catch(TimeoutException expected) { }
    }
    private static void send(HttpExchange ex,String contentType,String body) throws IOException {
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        List<Map.Entry<String,String>> headers=Collections.singletonList(new AbstractMap.SimpleImmutableEntry<>("Content-Type",contentType));
        ex.commit(200,headers,bytes.length).write(bytes);ex.finish();
    }
    private int inFlight() throws Exception {Field field=ServletAdapter.class.getDeclaredField("inFlight");field.setAccessible(true);return field.getInt(adapter);}
    private void idle() throws Exception {assertTrue("in-flight exchange not released",SharedApp.until(()->{try{return inFlight()==0 && adapter.pool().open()==0;}catch(Exception e){throw new AssertionError(e);}},5,TimeUnit.SECONDS));assertEquals(0,inFlight());assertEquals(0,adapter.pool().open());}
    private void completeOnce(int expected) throws Exception {assertTrue("async completion not observed",SharedApp.until(()->completes.get()==expected,5,TimeUnit.SECONDS));assertEquals(expected,completes.get());}
    private static void closed(HttpExchange ex) throws Exception {
        try {ex.commit(200,Collections.emptyList(),0);fail("closed exchange resurrected");}
        catch(IOException|IllegalStateException expected) { }
    }

    // FR-SVL-009 AC-1 AC-2 AC-5
    @Test(timeout=20000) public void ordinaryRequestStaysPendingUntilLaterTextAndCompletesOnce() throws Exception {
        start(exchanges::add);Future<SharedApp.Reply> reply=request("/pending");HttpExchange ex=next();returned();
        pending(reply);assertEquals(1,inFlight());assertEquals(0,adapter.pool().open());
        send(ex,"text/plain; charset=utf-8","later");ex.finish();
        SharedApp.Reply result=reply.get(5,TimeUnit.SECONDS);assertEquals(200,result.status);assertEquals("later",result.text());
        completeOnce(1);idle();closed(ex);
    }
    // FR-SVL-009 AC-1 AC-2
    @Test(timeout=20000) public void lateJsonAndOrdinaryStreamDoNotUseSseSlots() throws Exception {
        start(exchanges::add);
        for(String body:new String[]{"{\"answer\":42}",new String(SharedApp.pattern(90000),StandardCharsets.ISO_8859_1)}) {
            Future<SharedApp.Reply> reply=request("/later");HttpExchange ex=next();returned();pending(reply);
            byte[] bytes=body.getBytes(StandardCharsets.UTF_8);OutputStream out=ex.commit(200,Collections.emptyList(),bytes.length);
            try(InputStream in=new ByteArrayInputStream(bytes)){byte[] b=new byte[1024];for(int n;(n=in.read(b))>=0;)out.write(b,0,n);}
            ex.finish();assertArrayEquals(bytes,reply.get(5,TimeUnit.SECONDS).body);assertEquals(0,adapter.pool().open());idle();
        }
        completeOnce(2);
    }
    // FR-SVL-009 AC-1 AC-2: synchronous completion remains valid even if async is unsupported.
    @Test(timeout=20000) public void synchronousCompletedRequestNeedsNoAsyncContext() throws Exception {
        start(ex->{try{send(ex,"text/plain","sync");}catch(IOException e){throw new UncheckedIOException(e);}},false);
        SharedApp.Reply result=request("/sync").get(5,TimeUnit.SECONDS);assertEquals("sync",result.text());assertEquals(200,result.status);
        assertEquals(0,starts.get());assertEquals(0,completes.get());idle();
    }
    // FR-SVL-009 AC-2 AC-4: callback completion may race with the end of the initial service invocation.
    @Test(timeout=30000) public void completionRacingInitialReturnNeverLosesOrDuplicatesOwnership() throws Exception {
        AtomicReference<Throwable> failure=new AtomicReference<>();
        start(ex->callbacks.submit(()->{try{send(ex,"text/plain","race");}catch(Throwable e){failure.compareAndSet(null,e);ex.abort();}}));
        for(int i=0;i<30;i++)assertEquals("race",request("/race").get(5,TimeUnit.SECONDS).text());
        assertNull(failure.get());idle();
        assertTrue(SharedApp.until(()->completes.get()==starts.get(),5,TimeUnit.SECONDS));assertEquals(starts.get(),completes.get());
    }
    // FR-SVL-009 AC-3 AC-5
    @Test(timeout=20000) public void eventStreamRegisteredAfterInitialReturnDrainsAndReleasesSlot() throws Exception {
        start(exchanges::add);Future<SharedApp.Reply> reply=request("/events");HttpExchange ex=next();returned();pending(reply);
        AtomicInteger drainCalls=new AtomicInteger(),abortCalls=new AtomicInteger(),notifications=new AtomicInteger();AtomicReference<String> thread=new AtomicReference<>();
        ex.onAbort(notifications::incrementAndGet);
        ex.eventStream(200,Collections.singletonList(new AbstractMap.SimpleImmutableEntry<>("Content-Type","text/event-stream")),new StreamDrain(){
            @Override public void drain(OutputStream out)throws IOException{drainCalls.incrementAndGet();thread.set(Thread.currentThread().getName());out.write("data: later\n\n".getBytes(StandardCharsets.UTF_8));}
            @Override public void abort(){abortCalls.incrementAndGet();}
        });
        assertEquals("data: later\n\n",reply.get(5,TimeUnit.SECONDS).text());assertEquals(1,drainCalls.get());assertEquals(0,abortCalls.get());
        assertTrue(thread.get(),thread.get().startsWith("naruserve-servlet-sse-"));completeOnce(1);idle();assertEquals(0,notifications.get());
    }
    // FR-SVL-009 AC-1 AC-3 AC-4: ordinary pending requests do not consume the single configured SSE slot.
    @Test(timeout=20000) public void ordinaryPendingAndLateStreamHaveSeparateCapacityOwnership() throws Exception {
        start(exchanges::add);List<Future<SharedApp.Reply>> replies=new ArrayList<>();List<HttpExchange> pending=new ArrayList<>();
        for(int i=0;i<3;i++){replies.add(request("/ordinary"+i));pending.add(next());returned();}
        Future<SharedApp.Reply> events=request("/events");HttpExchange stream=next();returned();CountDownLatch release=new CountDownLatch(1);releases.add(release);
        stream.eventStream(200,Collections.emptyList(),out->{out.write('x');try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        assertEquals(4,inFlight());assertEquals(1,adapter.pool().open());
        for(int i=0;i<pending.size();i++){send(pending.get(i),"text/plain","ok");assertEquals("ok",replies.get(i).get(5,TimeUnit.SECONDS).text());}
        assertEquals(1,inFlight());assertEquals(1,adapter.pool().open());release.countDown();assertEquals("x",events.get(5,TimeUnit.SECONDS).text());completeOnce(4);idle();
    }
    // FR-SVL-009 AC-4 AC-5: use the actual container async timeout, not a manually invoked fake listener.
    @Test(timeout=20000) public void containerTimeoutClosesOrdinaryPendingAndRejectsLateCallback() throws Exception {
        ordinaryTimeout=150;start(exchanges::add);Future<SharedApp.Reply> reply=request("/timeout");HttpExchange ex=next();returned();
        reply.get(5,TimeUnit.SECONDS);completeOnce(1);idle();closed(ex);
    }
    // FR-SVL-009 AC-4 AC-5: a failed ordinary response write must release adapter ownership too.
    @Test(timeout=20000) public void clientResetDuringLaterWriteAbortsAndReleasesPendingExchange() throws Exception {
        start(exchanges::add);Socket client=new Socket("127.0.0.1",container.port());client.setSoLinger(true,0);
        client.getOutputStream().write("GET /reset HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
        HttpExchange ex=next();returned();AtomicInteger abortNotifications=new AtomicInteger();AtomicReference<Throwable> callbackFailure=new AtomicReference<>();
        ex.onAbort(()->{try{assertCallbackUnlocked(ex);}catch(Throwable e){callbackFailure.set(e);}abortNotifications.incrementAndGet();});client.close();
        Future<Boolean> failed=callbacks.submit(()->{try{OutputStream out=ex.commit(200,Collections.emptyList(),-1);byte[] b=new byte[8192];for(int i=0;i<4096;i++){out.write(b);out.flush();}return false;}catch(IOException expected){return true;}});
        assertTrue("reset client never failed write",failed.get(5,TimeUnit.SECONDS));completeOnce(1);idle();closed(ex);assertEquals(1,abortNotifications.get());assertNull(callbackFailure.get());
    }
    // FR-SVL-009 AC-4: a pending ordinary request stays in-flight until explicit completion, not initial return.
    @Test(timeout=20000) public void stopWaitsForOrdinaryPendingUntilItFinishes() throws Exception {
        start(exchanges::add);Future<SharedApp.Reply> reply=request("/pending");HttpExchange ex=next();returned();pending(reply);
        Future<?> stop=callbacks.submit(()->adapter.stop(8,TimeUnit.SECONDS));assertTrue(SharedApp.until(adapter::stopping,5,TimeUnit.SECONDS));pending(stop);
        send(ex,"text/plain","finished");assertEquals("finished",reply.get(5,TimeUnit.SECONDS).text());stop.get(5,TimeUnit.SECONDS);completeOnce(1);idle();
    }
    // FR-SVL-009 AC-4 AC-5
    @Test(timeout=20000) public void shutdownDeadlineAbortsPendingOnceAndCannotResurrect() throws Exception {
        start(exchanges::add);Future<SharedApp.Reply> reply=request("/pending");HttpExchange ex=next();returned();pending(reply);
        long at=System.nanoTime();adapter.stop(100,TimeUnit.MILLISECONDS);assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-at)<1500);
        reply.get(5,TimeUnit.SECONDS);ex.abort();ex.abort();completeOnce(1);idle();closed(ex);
        assertEquals(503,request("/refused").get(5,TimeUnit.SECONDS).status);
    }
    // FR-SVL-009 AC-2 AC-4: unsupported registration has an explicit error instead of an early empty200.
    @Test(timeout=20000) public void unsupportedAsyncConfigurationAnswers500AndReleasesAdmission() throws Exception {
        start(exchanges::add,false);SharedApp.Reply result=request("/pending").get(5,TimeUnit.SECONDS);
        assertEquals(500,result.status);assertTrue(result.text(),result.text().startsWith("{\"error\""));assertEquals(0,starts.get());idle();
    }
    // FR-SVL-009 AC-2 AC-4: concurrent explicit failure/completion must not double-complete or decrement belowzero.
    @Test(timeout=20000) public void abortAndFinishRaceCompletesEachContextOnce() throws Exception {
        start(exchanges::add);
        for(int i=0;i<12;i++){
            Future<SharedApp.Reply> reply=request("/race");HttpExchange ex=next();returned();CountDownLatch go=new CountDownLatch(1);
            Future<?> finish=callbacks.submit(()->{try{go.await();ex.finish();}catch(IOException expected){}catch(InterruptedException e){Thread.currentThread().interrupt();}});
            Future<?> abort=callbacks.submit(()->{try{go.await();ex.abort();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
            go.countDown();finish.get(5,TimeUnit.SECONDS);abort.get(5,TimeUnit.SECONDS);reply.get(5,TimeUnit.SECONDS);closed(ex);idle();
        }
        completeOnce(12);
    }
    // FR-SVL-009 AC-2 AC-4: an abort that meets the flush of finish() finds an answer, neither a refusal nor a cut body.
    @Test(timeout=20000) public void abortDuringTheFlushOfFinishKeepsTheEmptyAnswer() throws Exception {
        start(exchanges::add);Future<SharedApp.Reply> reply=request("/flush");HttpExchange ex=next();returned();
        afterFlush.set(ex::abort);
        try {ex.finish();} catch(IOException aborted) { }
        assertEquals(200,reply.get(5,TimeUnit.SECONDS).status);completeOnce(1);idle();closed(ex);
    }
    // FR-SVL-009 AC-3 AC-4: both late drain failure classes abort ownership, rather than only normal completion.
    @Test(timeout=20000) public void lateDrainFailuresAbortAndReleaseContextInflightAndSlotOnce() throws Exception {
        start(exchanges::add);
        for(boolean ioFailure:new boolean[]{true,false}) {
            Future<SharedApp.Reply> reply=request("/failed-stream");HttpExchange ex=next();returned();pending(reply);
            AtomicInteger calls=new AtomicInteger();CountDownLatch drained=new CountDownLatch(1);
            ex.eventStream(200,Collections.emptyList(),out->{
                calls.incrementAndGet();drained.countDown();
                if(ioFailure)throw new IOException("late drain io");
                throw new IllegalStateException("late drain runtime");
            });
            assertTrue(drained.await(5,TimeUnit.SECONDS));
            try {reply.get(5,TimeUnit.SECONDS);}catch(ExecutionException ended){assertTrue(ended.getCause() instanceof IOException);}
            completeOnce(ioFailure?1:2);idle();assertEquals(1,calls.get());
            try {((ServletExchange)ex).checkNotAborted();fail("drain failure did not abort exchange");}catch(IOException expected){}
            ex.abort();ex.abort();assertEquals(ioFailure?1:2,completes.get());closed(ex);
        }
    }
    // FR-SVL-009 AC-3 AC-4: late promotion still honors the existing single-slot limit and leaves rejection writable.
    @Test(timeout=20000) public void secondLateSseIsRejectedWithoutTakingOrLeakingTheOccupiedSlot() throws Exception {
        start(exchanges::add);Future<SharedApp.Reply> first=request("/stream-one");HttpExchange open=next();returned();
        CountDownLatch release=new CountDownLatch(1),draining=new CountDownLatch(1);releases.add(release);
        open.eventStream(200,Collections.emptyList(),out->{draining.countDown();out.write("done".getBytes(StandardCharsets.UTF_8));try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        assertTrue(draining.await(5,TimeUnit.SECONDS));assertEquals(1,adapter.pool().open());
        Future<SharedApp.Reply> second=request("/stream-two");HttpExchange rejected=next();returned();AtomicInteger rejectedDrains=new AtomicInteger(),rejectedNotifications=new AtomicInteger();
        rejected.onAbort(rejectedNotifications::incrementAndGet);
        try {rejected.eventStream(200,Collections.emptyList(),out->rejectedDrains.incrementAndGet());fail("second late stream exceeded capacity");}
        catch(com.snoworca.naruserve.HttpException expected){assertEquals(503,expected.status());}
        byte[] body="full".getBytes(StandardCharsets.UTF_8);rejected.commit(503,Collections.emptyList(),body.length).write(body);rejected.finish();
        SharedApp.Reply rejection=second.get(5,TimeUnit.SECONDS);assertEquals(503,rejection.status);assertEquals("full",rejection.text());
        assertEquals(0,rejectedDrains.get());assertEquals(0,rejectedNotifications.get());assertEquals(1,adapter.pool().open());assertEquals(1,inFlight());
        release.countDown();assertEquals("done",first.get(5,TimeUnit.SECONDS).text());completeOnce(2);idle();closed(rejected);assertEquals(0,rejectedNotifications.get());
    }

    // FR-SVL-009 AC-2 AC-3 AC-4: abort between container context creation and exchange publication cannot resurrect it.
    @Test(timeout=20000) public void abortDuringAsyncCreationCancelsAcceptedDrainBeforeAttach() throws Exception {
        AtomicInteger attached=new AtomicInteger(),drained=new AtomicInteger(),cancelled=new AtomicInteger(),rejected=new AtomicInteger();
        AtomicReference<HttpExchange> captured=new AtomicReference<>();
        start(ex->{
            captured.set(ex);asyncStartHook.set(ex::abort);
            try {
                ex.eventStream(200,Collections.emptyList(),new StreamDrain(){
                    @Override public void attach(OutputStream out){attached.incrementAndGet();}
                    @Override public void drain(OutputStream out){drained.incrementAndGet();}
                    @Override public void abort(){cancelled.incrementAndGet();}
                });
            } catch(IOException|IllegalStateException expected){rejected.incrementAndGet();}
        });
        request("/creation-race").get(5,TimeUnit.SECONDS);returned();
        assertEquals(1,rejected.get());assertEquals(0,attached.get());assertEquals(0,drained.get());assertEquals(1,cancelled.get());
        completeOnce(1);idle();closed(captured.get());
    }

    private static void assertCallbackUnlocked(HttpExchange ex) {
        assertFalse("listener ran under exchange monitor",Thread.holdsLock(ex));
        try {
            Field field=ServletExchange.class.getDeclaredField("writeLock");field.setAccessible(true);
            assertFalse("listener ran under response write lock",((java.util.concurrent.locks.ReentrantLock)field.get(ex)).isHeldByCurrentThread());
        } catch(ReflectiveOperationException failure){throw new AssertionError(failure);}
    }
    // IR-HTTP-009 AC-1 AC-2 AC-3 AC-6; FR-SVL-009 AC-4: real container timeout and fail-soft late registration.
    @Test(timeout=20000) public void detectedTimeoutNotifiesEarlyAndLateListenersOnceOutsideLocks() throws Exception {
        ordinaryTimeout=400;start(exchanges::add);Future<SharedApp.Reply> reply=request("/notify-timeout");HttpExchange ex=next();returned();
        AtomicInteger throwing=new AtomicInteger(),notified=new AtomicInteger();AtomicReference<Throwable> failure=new AtomicReference<>();
        ex.onAbort(()->{throwing.incrementAndGet();throw new AssertionError("listener failure");});
        ex.onAbort(()->{try{assertCallbackUnlocked(ex);}catch(Throwable e){failure.set(e);}notified.incrementAndGet();});
        reply.get(5,TimeUnit.SECONDS);completeOnce(1);idle();
        assertEquals(1,throwing.get());assertEquals(1,notified.get());assertNull(failure.get());
        ex.onAbort(()->{try{assertCallbackUnlocked(ex);}catch(Throwable e){failure.set(e);}notified.incrementAndGet();});
        assertNull("late listener ran under an adapter lock",failure.get());ex.abort();ex.abort();assertEquals(2,notified.get());closed(ex);
    }
    // IR-HTTP-009 AC-1 AC-5; FR-SVL-009 AC-1: both successful response lifetimes preserve normal completion.
    @Test(timeout=20000) public void successfulSyncAndDeferredFinishNeverNotifyAbort() throws Exception {
        AtomicInteger notifications=new AtomicInteger();
        start(ex->{ex.onAbort(notifications::incrementAndGet);if(ex.rawPath().equals("/sync")){try{send(ex,"text/plain","sync");}catch(IOException e){throw new UncheckedIOException(e);}}else exchanges.add(ex);});
        assertEquals("sync",request("/sync").get(5,TimeUnit.SECONDS).text());returned();
        Future<SharedApp.Reply> reply=request("/deferred");HttpExchange ex=next();returned();send(ex,"text/plain","later");
        assertEquals("later",reply.get(5,TimeUnit.SECONDS).text());completeOnce(1);idle();
        ex.onAbort(notifications::incrementAndGet);ex.abort();assertEquals(0,notifications.get());
    }
    // IR-HTTP-009 AC-2 AC-3 AC-6; FR-SVL-009 AC-4: forced stop detects pending transport cancellation.
    @Test(timeout=20000) public void forcedStopNotifiesAndListenerFailureCannotRetainInflight() throws Exception {
        start(exchanges::add);Future<SharedApp.Reply> reply=request("/stop-notify");HttpExchange ex=next();returned();
        AtomicInteger calls=new AtomicInteger();ex.onAbort(()->{throw new IllegalStateException("failure");});ex.onAbort(calls::incrementAndGet);
        adapter.stop(0,TimeUnit.MILLISECONDS);reply.get(5,TimeUnit.SECONDS);completeOnce(1);idle();
        assertEquals(1,calls.get());ex.onAbort(calls::incrementAndGet);ex.abort();assertEquals(2,calls.get());
    }
    // IR-HTTP-009 AC-2 AC-3 AC-6; FR-SVL-009 AC-3 AC-4: both actual late-drain failure classes notify.
    @Test(timeout=20000) public void lateSseFailureNotifiesAbortAndKeepsCleanupFailSoft() throws Exception {
        start(exchanges::add);
        for(boolean io:new boolean[]{true,false}) {
            Future<SharedApp.Reply> reply=request("/sse-notify");HttpExchange ex=next();returned();AtomicInteger calls=new AtomicInteger();
            ex.onAbort(()->{throw new AssertionError("failure");});ex.onAbort(calls::incrementAndGet);
            ex.eventStream(200,Collections.emptyList(),out->{if(io)throw new IOException("io");throw new IllegalStateException("runtime");});
            try{reply.get(5,TimeUnit.SECONDS);}catch(ExecutionException ended){assertTrue(ended.getCause() instanceof IOException);}
            completeOnce(io?1:2);idle();assertEquals(1,calls.get());ex.abort();assertEquals(1,calls.get());
        }
    }

    // IR-HTTP-009 AC-2 AC-3 AC-6; FR-SVL-009 AC-4: truncated actual request input is detected without caller abort.
    @Test(timeout=20000) public void truncatedRequestReadNotifiesAbortAndRetiresAdmission() throws Exception {
        AtomicInteger calls=new AtomicInteger();AtomicReference<Throwable> callbackFailure=new AtomicReference<>();CountDownLatch readFailed=new CountDownLatch(1);
        start(ex->{exchanges.add(ex);ex.onAbort(()->{try{assertCallbackUnlocked(ex);}catch(Throwable e){callbackFailure.set(e);}calls.incrementAndGet();});
            try{InputStream in=ex.requestBody();while(in.read()!=-1){};}catch(IOException expected){readFailed.countDown();}});
        try(Socket client=new Socket("127.0.0.1",container.port())) {
            client.getOutputStream().write("POST /truncated HTTP/1.1\r\nHost: localhost\r\nContent-Length: 20\r\nConnection: close\r\n\r\nx".getBytes(StandardCharsets.ISO_8859_1));client.shutdownOutput();
            HttpExchange ex=next();assertTrue("container did not detect truncated input",readFailed.await(5,TimeUnit.SECONDS));returned();
            assertEquals(1,calls.get());assertNull(callbackFailure.get());idle();closed(ex);
        }
    }

    private void acceptedSetupFailure(String point) throws Exception { acceptedSetupFailure(point,null); }
    private void acceptedSetupFailure(String point,Throwable cancellationFailure) throws Exception {
        start(exchanges::add);Future<SharedApp.Reply> reply=request("/setup-failure");HttpExchange ex=next();returned();
        AtomicInteger notifications=new AtomicInteger(),attached=new AtomicInteger(),drained=new AtomicInteger(),cancelled=new AtomicInteger();
        AtomicReference<Throwable> callbackFailure=new AtomicReference<>();
        ex.onAbort(()->{throw new AssertionError("listener must not block setup cleanup");});
        ex.onAbort(()->{try{assertCallbackUnlocked(ex);}catch(Throwable e){callbackFailure.set(e);}notifications.incrementAndGet();});
        if(!point.equals("attach"))setupIoFailure.set(point);
        try {
            ex.eventStream(200,Collections.emptyList(),new StreamDrain(){
                @Override public void attach(OutputStream out){attached.incrementAndGet();if(point.equals("attach"))throw new IllegalStateException("injected attach failure");}
                @Override public void drain(OutputStream out){drained.incrementAndGet();}
                @Override public void abort(){
                    cancelled.incrementAndGet();try{assertCallbackUnlocked(ex);}catch(Throwable e){callbackFailure.set(e);}
                    if(cancellationFailure instanceof Error)throw (Error)cancellationFailure;
                    if(cancellationFailure instanceof RuntimeException)throw (RuntimeException)cancellationFailure;
                }
            });
            fail("setup failure did not propagate");
        } catch(IOException failure){assertFalse(point.equals("attach"));assertTrue(failure.getMessage(),failure.getMessage().contains("injected SSE setup"));}
        catch(IllegalStateException failure){assertEquals("attach",point);assertEquals("injected attach failure",failure.getMessage());}
        try{reply.get(5,TimeUnit.SECONDS);}catch(ExecutionException ended){assertTrue(ended.getCause() instanceof IOException);}
        completeOnce(1);idle();assertEquals(point.equals("attach")?1:0,attached.get());assertEquals(0,drained.get());assertEquals(1,cancelled.get());
        assertEquals("accepted failed setup must report detected abort",1,notifications.get());assertNull(callbackFailure.get());
        ex.onAbort(()->{try{assertCallbackUnlocked(ex);}catch(Throwable e){callbackFailure.set(e);}notifications.incrementAndGet();});
        assertNull("late setup-failure listener held a lock",callbackFailure.get());assertEquals(2,notifications.get());
        ex.abort();ex.abort();assertEquals(2,notifications.get());assertEquals(1,cancelled.get());completeOnce(1);idle();closed(ex);
    }
    // IR-HTTP-009 AC-2 AC-3 AC-6; FR-SVL-009 AC-3 AC-4: admitted late SSE cannot turn setup IO into success.
    @Test(timeout=20000) public void acceptedSseFlushFailureNotifiesAbortAndCancelsDrainOnce() throws Exception {acceptedSetupFailure("flush");}
    // IR-HTTP-009 AC-2 AC-3 AC-6; FR-SVL-009 AC-3 AC-4: output acquisition fails before attach/drain.
    @Test(timeout=20000) public void acceptedSseOutputAcquisitionFailureNotifiesAbortAndCancelsDrainOnce() throws Exception {acceptedSetupFailure("output");}
    // IR-HTTP-009 AC-2 AC-3 AC-6; FR-SVL-009 AC-3 AC-4: accepted user attach RuntimeException remains abnormal.
    @Test(timeout=20000) public void acceptedSseAttachFailureNotifiesAbortAndCancelsDrainOnce() throws Exception {acceptedSetupFailure("attach");}

    // IR-HTTP-009 AC-3; FR-SVL-009 AC-4: cancellation cannot mask the original setup failure or skip cleanup.
    @Test(timeout=20000) public void flushFailureKeepsOriginalIoWhenCancellationThrowsRuntime()throws Exception{acceptedSetupFailure("flush",new IllegalStateException("cancel runtime"));}
    @Test(timeout=20000) public void flushFailureKeepsOriginalIoWhenCancellationThrowsError()throws Exception{acceptedSetupFailure("flush",new AssertionError("cancel error"));}
    @Test(timeout=20000) public void attachFailureKeepsOriginalFailureWhenCancellationThrowsRuntime()throws Exception{acceptedSetupFailure("attach",new IllegalStateException("cancel runtime"));}
    @Test(timeout=20000) public void attachFailureKeepsOriginalFailureWhenCancellationThrowsError()throws Exception{acceptedSetupFailure("attach",new AssertionError("cancel error"));}

    private void queuedCancellationFailure(Throwable failure)throws Exception{
        AtomicInteger cancelled=new AtomicInteger(),drained=new AtomicInteger(),notifications=new AtomicInteger();AtomicReference<Throwable> unexpected=new AtomicReference<>(),callbackFailure=new AtomicReference<>();
        start(ex->{exchanges.add(ex);ex.onAbort(notifications::incrementAndGet);
            try{
                ex.eventStream(200,Collections.emptyList(),new StreamDrain(){
                    @Override public void drain(OutputStream out){drained.incrementAndGet();}
                    @Override public void abort(){cancelled.incrementAndGet();try{assertCallbackUnlocked(ex);}catch(Throwable e){callbackFailure.set(e);}
                        if(failure instanceof Error)throw (Error)failure;throw (RuntimeException)failure;}
                });
                ex.abort();
            }catch(Throwable escaped){unexpected.set(escaped);}
        });
        Future<SharedApp.Reply> reply=request("/cancel-before-drain");HttpExchange ex=next();returned();assertEquals(200,reply.get(5,TimeUnit.SECONDS).status);completeOnce(1);idle();
        assertEquals(1,cancelled.get());assertEquals(0,drained.get());assertEquals(1,notifications.get());assertNull(callbackFailure.get());
        assertNull("untrusted drain cancellation escaped the adapter",unexpected.get());ex.abort();ex.abort();assertEquals(1,cancelled.get());assertEquals(1,notifications.get());completeOnce(1);closed(ex);
    }
    // IR-HTTP-009 AC-3; FR-SVL-009 AC-4: queued cancellation isolates both unchecked exception families.
    @Test(timeout=20000) public void queuedDrainCancellationRuntimeCannotEscapeOrSkipObservers()throws Exception{queuedCancellationFailure(new IllegalStateException("cancel runtime"));}
    @Test(timeout=20000) public void queuedDrainCancellationErrorCannotEscapeOrSkipObservers()throws Exception{queuedCancellationFailure(new AssertionError("cancel error"));}

    private void swallowedSseWriteFailure(boolean explicitFinish)throws Exception{
        start(exchanges::add);Future<SharedApp.Reply> reply=request("/swallowed-stream-failure");HttpExchange ex=next();returned();
        IOException original=new IOException("injected stream body failure");streamWriteFailure.set(original);AtomicInteger notifications=new AtomicInteger();
        AtomicReference<Throwable> observed=new AtomicReference<>(),finishFailure=new AtomicReference<>();CountDownLatch drained=new CountDownLatch(1);ex.onAbort(notifications::incrementAndGet);
        ex.eventStream(200,Collections.emptyList(),out->{
            try{out.write('x');}catch(IOException failure){observed.set(failure);}
            if(explicitFinish){try{ex.finish();}catch(Throwable failure){finishFailure.set(failure);}}
            drained.countDown();
        });
        assertTrue("drain did not return",drained.await(5,TimeUnit.SECONDS));try{reply.get(5,TimeUnit.SECONDS);}catch(ExecutionException ended){assertTrue(ended.getCause() instanceof IOException);}
        completeOnce(1);idle();assertSame("adapter changed the originating IO failure",original,observed.get());
        if(explicitFinish)assertSame("finish converted swallowed IO into normal completion",original,finishFailure.get());
        assertEquals("swallowed stream IO lost terminal notification",1,notifications.get());
        try{((ServletExchange)ex).checkNotAborted();fail("failed stream completed normally");}catch(IOException expected){}
        ex.abort();assertEquals(1,notifications.get());completeOnce(1);closed(ex);
    }
    // IR-HTTP-009 AC-2 AC-3; FR-SVL-009 AC-4: custom drains cannot hide a detected terminal write failure.
    @Test(timeout=20000) public void swallowedSseIoStillAbortsAtDrainOwnershipExit()throws Exception{swallowedSseWriteFailure(false);}
    @Test(timeout=20000) public void explicitFinishRethrowsOriginalSwallowedSseIoBeforeNormalCompletion()throws Exception{swallowedSseWriteFailure(true);}

}
