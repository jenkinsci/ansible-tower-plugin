package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;
import org.junit.jupiter.api.Test;

class AdaptiveTransportTest {
    @Test void interruptedAcceptedLaunchWithoutLocationRemainsUnknown() throws Exception {
        CountDownLatch accepted = new CountDownLatch(1), release = new CountDownLatch(1);
        var caller = new java.util.concurrent.atomic.AtomicReference<Thread>();
        try(Fixture f = new Fixture()) {
            AtomicInteger posts = new AtomicInteger();
            f.server.createContext("/api/controller/v2/job_templates/12/launch/", e -> {
                posts.incrementAndGet();
                e.sendResponseHeaders(201, 100);
                try(var out = e.getResponseBody()) {
                    out.write('{'); out.flush(); accepted.countDown(); release.await(10, TimeUnit.SECONDS);
                } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* interrupted caller */ }
            });
            try(TowerConnector c = f.connector(10, 10)) {
                CompletableFuture<?> execution = CompletableFuture.runAsync(() -> {
                    caller.set(Thread.currentThread());
                    try {
                        assertThrows(AnsibleTowerException.class,
                            () -> c.submitTemplate(12, null, null, null, null, null, null, null, null, "job"));
                        assertTrue(Thread.currentThread().isInterrupted());
                    } finally { Thread.interrupted(); }
                });
                try {
                    assertTrue(accepted.await(5, TimeUnit.SECONDS));
                    caller.get().interrupt(); execution.get(3, TimeUnit.SECONDS);
                    Properties result = new Properties(); c.getOutcome().publish(result);
                    assertEquals("UNKNOWN", result.getProperty("OPERATION_STATE"));
                    assertEquals("INTERRUPTED", result.getProperty("ERROR_TYPE"));
                    assertFalse(result.containsKey("JOB_RESULT"));
                    assertEquals(1, posts.get());
                } finally { release.countDown(); }
            }
        } finally { release.countDown(); }
    }

    @Test void interruptionBeforeDispatchDoesNotClaimThatLaunchWasSent() throws Exception {
        try(Fixture f = new Fixture()) {
            AtomicInteger posts = new AtomicInteger();
            f.server.createContext("/api/controller/v2/job_templates/12/launch/", e -> {
                posts.incrementAndGet(); respond(e, 201, "{\"id\":99}");
            });
            try(TowerConnector c = f.connector(2, 2)) {
                try {
                    Thread.currentThread().interrupt();
                    assertThrows(AnsibleTowerException.class,
                        () -> c.submitTemplate(12, null, null, null, null, null, null, null, null, "job"));
                    assertTrue(Thread.currentThread().isInterrupted());
                } finally { Thread.interrupted(); }
                Properties result = new Properties(); c.getOutcome().publish(result);
                assertEquals("NOT_LAUNCHED", result.getProperty("OPERATION_STATE"));
                assertEquals("INTERRUPTED", result.getProperty("ERROR_TYPE"));
                assertEquals(0, posts.get());
            }
        }
    }

    @Test void projectSyncRestoresRelatedMetadataAfterItsLaunchBodyDeadline() throws Exception {
        try(Fixture f=new Fixture()) {
            AtomicInteger posts=new AtomicInteger();
            f.server.createContext("/api/controller/v2/projects/12/",e -> respond(e,200,
                "{\"id\":12,\"related\":{\"update\":\"/api/controller/v2/projects/12/update/\"}}"));
            f.server.createContext("/api/controller/v2/projects/12/update/",e -> {
                posts.incrementAndGet();e.getResponseHeaders().set("Location","/api/controller/v2/project_updates/99/");
                e.sendResponseHeaders(202,100);
                try(var out=e.getResponseBody()) { out.write('{');out.flush();Thread.sleep(1500); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* deadline */ }
            });
            f.server.createContext("/api/controller/v2/project_updates/99/",e -> respond(e,200,
                "{\"id\":99,\"url\":\"/api/controller/v2/project_updates/99/\",\"finished\":\"today\",\"failed\":false,\"related\":{\"events\":\"/api/controller/v2/project_updates/99/events/\"}}"));
            f.server.createContext("/api/controller/v2/project_updates/99/events/",e -> respond(e,200,"{\"next\":null,\"results\":[]}"));
            try(TowerConnector c=f.connector(10,1)) {
                TowerProjectSync sync=new TowerProject("12",c).sync();
                assertEquals(99,sync.getID());assertTrue(sync.isComplete());
                assertTrue(sync.getLogs().isEmpty());assertEquals(1,posts.get());
            }
        }
    }
    @Test void acceptedLocationSurvivesABodyDeadlineAndMonitoringContinuesWithItsId() throws Exception {
        try(Fixture f=new Fixture()) {
            AtomicInteger posts=new AtomicInteger(), reads=new AtomicInteger();
            f.server.createContext("/api/controller/v2/job_templates/12/launch/",e -> {
                posts.incrementAndGet();
                e.getResponseHeaders().set("Location","/api/controller/v2/jobs/99/");
                e.sendResponseHeaders(201,100);
                try(var out=e.getResponseBody()) { out.write('{');out.flush();Thread.sleep(1500); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* body deadline */ }
            });
            f.server.createContext("/api/controller/v2/jobs/99/",e -> {
                reads.incrementAndGet();respond(e,200,"{\"id\":99,\"status\":\"successful\",\"finished\":\"today\",\"failed\":false}");
            });
            try(TowerConnector c=f.connector(10,1)) {
                assertEquals(99,c.submitTemplate(12,null,null,null,null,null,null,null,null,"job"));
                assertTrue(c.isJobCompleted(99,"job"));
                assertEquals(1,posts.get());assertEquals(1,reads.get());
                Properties result=new Properties();c.getOutcome().publish(result);
                assertEquals("COMPLETED",result.getProperty("OPERATION_STATE"));
                assertEquals("99",result.getProperty("JOB_ID"));
            }
        }
    }
    @Test void recoveryCanSucceedAfterMoreThanFiveFailuresWithinTheSameBudget() throws Exception {
        try(Fixture f=new Fixture()) {
            AtomicInteger calls=new AtomicInteger();
            f.server.createContext("/api/controller/v2/jobs/99/",e -> {
                if(calls.incrementAndGet()<=6) { respond(e,503,"{}"); }
                else { respond(e,200,"{\"id\":99,\"finished\":\"today\",\"failed\":false}"); }
            });
            class VirtualTimeConnector extends TowerConnector {
                private java.util.concurrent.atomic.AtomicLong clock=new java.util.concurrent.atomic.AtomicLong();
                VirtualTimeConnector() {
                    super("http://127.0.0.1:"+f.server.getAddress().getPort(),null,null,"token",false,false,
                        "/api/controller/v2",new TowerHttpTimeouts(null,null,30,120));
                }
                @Override TowerRequestBudget newRequestBudget() {
                    return clock==null ? super.newRequestBudget() : new TowerRequestBudget(120,clock::get);
                }
                @Override void waitBeforeRetry(long milliseconds) { clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(milliseconds)); }
            }
            try(TowerConnector c=new VirtualTimeConnector()) {
                assertTrue(c.isJobCompleted(99,"job"));
                assertEquals(7,calls.get());
            }
        }
    }
    @Test void userInterruptAbortsInflightIoWithoutWaitingForTheReadTimeout() throws Exception {
        CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Thread> caller=new java.util.concurrent.atomic.AtomicReference<>();
        try(Fixture f=new Fixture()) {
            f.server.createContext("/api/controller/v2/jobs/99/", e -> {
                entered.countDown();
                try { release.await(10,TimeUnit.SECONDS); respond(e,200,"{}"); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* caller aborted */ }
            });
            try(TowerConnector c=f.connector(10,10)) {
                CompletableFuture<?> request=CompletableFuture.runAsync(() -> {
                    caller.set(Thread.currentThread());
                    try { assertThrows(AnsibleTowerException.class,()->c.isJobCompleted(99,"job")); }
                    finally { Thread.interrupted(); }
                });
                assertTrue(entered.await(2,TimeUnit.SECONDS));
                caller.get().interrupt();
                request.get(2,TimeUnit.SECONDS);
                Properties result=new Properties();c.getOutcome().publish(result);
                assertEquals("INTERRUPTED",result.getProperty("ERROR_TYPE"));
            } finally { release.countDown(); }
        } finally { release.countDown(); }
    }
    @Test void explicitLaunchRejectionDiffersFromAnUncertainGatewayFailure() throws Exception {
        try(Fixture f = new Fixture()) {
            AtomicInteger code = new AtomicInteger(401), posts = new AtomicInteger();
            f.server.createContext("/api/controller/v2/job_templates/12/launch/", e -> {
                posts.incrementAndGet(); respond(e,code.get(),"{}");
            });
            try(TowerConnector c=f.connector(2,2)) {
                assertThrows(AnsibleTowerException.class, () -> c.submitTemplate(12,null,null,null,null,null,null,null,null,"job"));
                Properties result=new Properties();c.getOutcome().publish(result);
                assertEquals("NOT_LAUNCHED",result.getProperty("OPERATION_STATE"));
                code.set(502);
                assertThrows(AnsibleTowerException.class, () -> c.submitTemplate(12,null,null,null,null,null,null,null,null,"job"));
                c.getOutcome().publish(result);
                assertEquals("UNKNOWN",result.getProperty("OPERATION_STATE"));
                assertEquals(2,posts.get());
            }
        }
    }
    @Test void deadlineBoundsSlowResponseBodyEvenWhenSocketKeepsReceivingData() throws Exception {
        try(Fixture f = new Fixture()) {
            AtomicInteger calls = new AtomicInteger();
            f.server.createContext("/api/controller/v2/jobs/99/", e -> {
                calls.incrementAndGet();
                e.sendResponseHeaders(200, 100);
                try(var out = e.getResponseBody()) {
                    for(int i=0; i<100; i++) { out.write(' '); out.flush(); Thread.sleep(150); }
                } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* deadline aborts the client */ }
            });
            try(TowerConnector c = f.connector(10, 1)) {
                long start = System.nanoTime();
                assertThrows(AnsibleTowerException.class, () -> c.isJobCompleted(99, "job"));
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                assertTrue(elapsed >= 700 && elapsed < 2500, "total duration="+elapsed);
                assertEquals(1, calls.get());
                var result = new Properties(); c.getOutcome().publish(result);
                assertFalse(result.containsKey("JOB_RESULT"));
                assertEquals("TRANSPORT", result.getProperty("ERROR_TYPE"));
            }
        }
    }

    @Test void serverRetryAfterCannotExtendDeadlineAndPermanentErrorsAreNotRetried() throws Exception {
        try(Fixture f = new Fixture()) {
            AtomicInteger calls = new AtomicInteger();
            f.server.createContext("/api/controller/v2/jobs/99/", e -> {
                calls.incrementAndGet(); e.getResponseHeaders().set("Retry-After", "30"); respond(e, 503, "{}");
            });
            f.server.createContext("/api/controller/v2/jobs/88/", e -> { calls.incrementAndGet(); respond(e, 403, "{}"); });
            try(TowerConnector c = f.connector(10, 1)) {
                long start = System.nanoTime();
                assertThrows(AnsibleTowerException.class, () -> c.isJobCompleted(99, "job"));
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1000);
                assertThrows(AnsibleTowerException.class, () -> c.isJobCompleted(88, "job"));
                assertEquals(2, calls.get());
            }
        }
    }

    @Test void launchSocketTimeoutHasUnknownOutcomeAndSendsExactlyOnePost() throws Exception {
        try(Fixture f = new Fixture()) {
            AtomicInteger posts = new AtomicInteger();
            f.server.createContext("/api/controller/v2/job_templates/12/launch/", e -> {
                posts.incrementAndGet();
                try { Thread.sleep(1500); respond(e, 201, "{\"id\":99}"); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* expected socket timeout */ }
            });
            try(TowerConnector c = f.connector(1, 5)) {
                assertThrows(AnsibleTowerException.class, () -> c.submitTemplate(12,null,null,null,null,null,null,null,null,"job"));
                Properties result = new Properties(); c.getOutcome().publish(result);
                assertEquals("UNKNOWN", result.getProperty("OPERATION_STATE"));
                assertFalse(result.containsKey("JOB_RESULT"));
                assertEquals(1, posts.get());
            }
        }
    }

    @Test void readBodyTimeoutCanRecoverButDoesNotRestartItsDeadline() throws Exception {
        try(Fixture f = new Fixture()) {
            AtomicInteger calls = new AtomicInteger();
            f.server.createContext("/api/controller/v2/jobs/99/", e -> {
                int count = calls.incrementAndGet();
                if(count > 1) { respond(e, 200, "{\"id\":99,\"finished\":\"today\",\"failed\":false}"); return; }
                e.sendResponseHeaders(200, 100);
                try(var out = e.getResponseBody()) { out.write('{'); out.flush(); Thread.sleep(1500); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* expected */ }
            });
            try(TowerConnector c = f.connector(1, 5)) {
                assertTrue(c.isJobCompleted(99,"job"));
                assertEquals(2,calls.get());
            }
        }
    }

    @Test void locationOfAnotherOriginOrResourceTypeCannotBeFollowed() throws Exception {
        try(Fixture f = new Fixture()) {
            AtomicInteger posts = new AtomicInteger();
            f.server.createContext("/api/controller/v2/job_templates/12/launch/", e -> {
                int n=posts.incrementAndGet();
                e.getResponseHeaders().set("Location",n==1 ? "https://untrusted.invalid/api/controller/v2/jobs/99/"
                    : "/api/controller/v2/project_updates/99/");
                respond(e,201,"{}");
            });
            try(TowerConnector c = f.connector(2, 2)) {
                for(int i=0;i<2;i++) assertThrows(AnsibleTowerException.class,
                    ()->c.submitTemplate(12,null,null,null,null,null,null,null,null,"job"));
                assertEquals(2,posts.get());
            }
        }
    }

    private static void respond(HttpExchange exchange,int status,String body)throws IOException {
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(status,bytes.length);
        try(var output=exchange.getResponseBody()) { output.write(bytes); }
    }

    private static final class Fixture implements AutoCloseable {
        final HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        final ExecutorService executor=Executors.newCachedThreadPool();
        Fixture()throws IOException {
            server.setExecutor(executor);
            server.createContext("/api/controller/v2/ping/",e->respond(e,200,"{\"version\":\"4.8.12\"}"));
            server.start();
        }
        TowerConnector connector(int read,int budget) {
            return new TowerConnector("http://127.0.0.1:"+server.getAddress().getPort(),null,null,"token",false,false,
                "/api/controller/v2",new TowerHttpTimeouts(null,null,read,budget));
        }
        @Override public void close() { server.stop(0);executor.shutdownNow(); }
    }
}
