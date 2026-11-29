package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.http.conn.ConnectionPoolTimeoutException;
import org.apache.http.impl.client.DefaultHttpClient;
import org.apache.http.impl.conn.PoolingClientConnectionManager;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;
import org.junit.jupiter.api.Test;

class HttpClientLifecycleTest {
    @Test
    void failedCancellationCleanupClosesTransportAndCannotRepeatTokenDeletion() throws Exception {
        for(String api : new String[] {"/api/v2", "/api/controller/v2"}) {
            try(Fixture f = new Fixture()) {
                AtomicInteger cancels = new AtomicInteger(), deletes = new AtomicInteger();
                f.server.createContext("/api/o/", e -> { e.sendResponseHeaders(200, -1); e.close(); });
                if(api.contains("controller")) {
                    f.server.createContext(api + "/ping/", e -> respond(e, 200, "{\"version\":\"4.8.12\"}"));
                }
                String tokenEndpoint = api.contains("controller") ? "/api/gateway/v1/tokens/" : api + "/tokens/";
                f.server.createContext(tokenEndpoint, e -> {
                    if(e.getRequestMethod().equals("POST")) { respond(e, 201, "{\"id\":44,\"token\":\"fixture-token\"}"); }
                    else { deletes.incrementAndGet(); respond(e, 503, "{}"); }
                });
                f.server.createContext(api + "/jobs/", e -> respond(e, 200, "{}"));
                f.server.createContext(api + "/jobs/99/cancel/", e -> {
                    if(e.getRequestMethod().equals("POST")) { cancels.incrementAndGet(); respond(e, 202, "{}"); }
                    else { respond(e, 200, "{\"can_cancel\":" + (cancels.get() == 0) + "}"); }
                });
                try(TowerConnector c = new TowerConnector("http://127.0.0.1:" + f.server.getAddress().getPort(),
                        "fixture-user", "fixture-password", null, false, false, api, TowerHttpTimeouts.DEFAULTS)) {
                    c.makeRequest(TowerConnector.GET, "jobs/", null, false);
                    PoolingClientConnectionManager pool = (PoolingClientConnectionManager) client(c).getConnectionManager();
                    c.cancelJob(99, "job");
                    assertEquals(1, cancels.get());
                    assertEquals(1, deletes.get());
                    assertEquals(0, pool.getTotalStats().getAvailable());
                    assertEquals(0, pool.getTotalStats().getLeased());
                    c.releaseToken();
                    assertEquals(1, deletes.get(), "Closing again cannot restart failed cleanup: " + api);
                }
                assertEquals(1, deletes.get());
            }
        }
    }

    @Test
    void launchAndSyncPostsCannotBeRetriedEvenBeforeTheLibraryMarksThemSent() throws Exception {
        try(Fixture f = new Fixture(); TowerConnector c = f.connector(TowerHttpTimeouts.DEFAULTS)) {
            var retry = client(c).getHttpRequestRetryHandler();
            var context = new org.apache.http.protocol.BasicHttpContext();
            context.setAttribute(org.apache.http.protocol.HttpCoreContext.HTTP_REQ_SENT, false);
            for(String endpoint : new String[] {"/api/v2/job_templates/12/launch/",
                    "/api/controller/v2/workflow_job_templates/12/launch/", "/api/v2/projects/12/update/"}) {
                context.setAttribute(org.apache.http.protocol.HttpCoreContext.HTTP_REQUEST,
                    new org.apache.http.client.methods.HttpPost(endpoint));
                assertFalse(retry.retryRequest(new org.apache.http.NoHttpResponseException("connection closed"), 1, context));
            }
            context.setAttribute(org.apache.http.protocol.HttpCoreContext.HTTP_REQUEST,
                new org.apache.http.client.methods.HttpGet("/api/v2/jobs/42/"));
            assertFalse(retry.retryRequest(new org.apache.http.NoHttpResponseException("connection closed"), 1, context), "Managed reads must have only one retry owner");
        }
    }

    @Test
    void constructorFailureClosesTheClientBeforeItCanBeReturnedToACaller() throws Exception {
        java.util.concurrent.atomic.AtomicReference<PoolingClientConnectionManager> opened =
            new java.util.concurrent.atomic.AtomicReference<>();
        try(Fixture f = new Fixture()) {
            class InvalidVersionConnector extends TowerConnector {
                InvalidVersionConnector() {
                    super("http://127.0.0.1:" + f.server.getAddress().getPort(), null, null, "token", false, false);
                }
                @Override public void getVersion() throws AnsibleTowerException {
                    super.getVersion();
                    try { opened.set((PoolingClientConnectionManager) client(this).getConnectionManager()); }
                    catch(Exception failure) { throw new IllegalStateException(failure); }
                    throw new IllegalStateException("Invalid version response");
                }
            }
            assertThrows(IllegalStateException.class, InvalidVersionConnector::new);
            assertNotNull(opened.get());
            assertEquals(0, opened.get().getTotalStats().getAvailable());
            assertEquals(0, opened.get().getTotalStats().getLeased());
        }
    }

    @Test
    void reusesConnectionsReleasesErrorResponsesAndCanReopenAfterClose() throws Exception {
        try(Fixture f = new Fixture()) {
            f.server.createContext("/api/v2/jobs/", e -> respond(e, 200, "{}"));
            try(TowerConnector c = f.connector(TowerHttpTimeouts.DEFAULTS)) {
                DefaultHttpClient first = client(c);
                PoolingClientConnectionManager pool = (PoolingClientConnectionManager) first.getConnectionManager();
                for(int i = 0; i < 20; i++) { c.makeRequest(TowerConnector.GET, "jobs/", null, false); }
                assertSame(first, client(c));
                assertEquals(0, pool.getTotalStats().getLeased());
                assertEquals(1, pool.getTotalStats().getAvailable());
                assertThrows(AnsibleTowerException.class,
                    () -> c.makeRequest(TowerConnector.GET, "missing/", null, false));
                assertEquals(0, pool.getTotalStats().getLeased());
                c.releaseToken();
                assertEquals(0, pool.getTotalStats().getAvailable());
                assertNotSame(first, client(c));
                assertEquals(200, c.makeRequest(TowerConnector.GET, "jobs/", null, false).getStatusLine().getStatusCode());
            }
        }
    }

    @Test
    void configuredPoolTimeoutBoundsARealConnectionLeaseWait() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        try(Fixture f = new Fixture()) {
            f.server.createContext("/api/v2/jobs/", e -> {
                entered.countDown();
                try { release.await(10, TimeUnit.SECONDS); respond(e, 200, "{}"); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            try(TowerConnector c = f.connector(new TowerHttpTimeouts(5, 1, 5))) {
                PoolingClientConnectionManager pool = (PoolingClientConnectionManager) client(c).getConnectionManager();
                pool.setDefaultMaxPerRoute(1);
                CompletableFuture<?> first = CompletableFuture.runAsync(() -> {
                    try { c.makeRequest(TowerConnector.GET, "jobs/", null, false); }
                    catch(AnsibleTowerException failure) { throw new CompletionException(failure); }
                });
                try {
                    assertTrue(entered.await(3, TimeUnit.SECONDS));
                    assertThrows(ConnectionPoolTimeoutException.class,
                        () -> client(c).execute(new org.apache.http.client.methods.HttpGet(
                            "http://127.0.0.1:" + f.server.getAddress().getPort() + "/api/v2/jobs/")));
                } finally { release.countDown(); first.get(5, TimeUnit.SECONDS); }
                assertEquals(0, pool.getTotalStats().getLeased());
            }
        } finally { release.countDown(); }
    }

    @Test
    void launchBodyTimeoutReleasesConnectionWarnsAndNeverRetriesPost() throws Exception {
        AtomicInteger launches = new AtomicInteger();
        try(Fixture f = new Fixture()) {
            f.server.createContext("/api/v2/job_templates/12/launch/", e -> {
                launches.incrementAndGet();
                byte[] body = "{\"id\":99}".getBytes(StandardCharsets.UTF_8);
                e.sendResponseHeaders(201, body.length);
                try(var output = e.getResponseBody()) {
                    output.write(body, 0, 1); output.flush();
                    Thread.sleep(1500); output.write(body, 1, body.length - 1);
                } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* The client is expected to time out. */ }
            });
            try(TowerConnector c = f.connector(new TowerHttpTimeouts(null, null, 1))) {
                ByteArrayOutputStream console = new ByteArrayOutputStream(); c.setConsole(new PrintStream(console));
                assertThrows(AnsibleTowerException.class,
                    () -> c.submitTemplate(12, null, null, null, null, null, null, null, null, "job"));
                assertEquals(1, launches.get());
                assertTrue(console.toString(StandardCharsets.UTF_8).contains("outcome is unknown"));
                assertEquals(0, ((PoolingClientConnectionManager) client(c).getConnectionManager()).getTotalStats().getLeased());
            }
        }
    }

    private static DefaultHttpClient client(TowerConnector connector) throws Exception {
        var method = TowerConnector.class.getDeclaredMethod("getHttpClient"); method.setAccessible(true);
        return (DefaultHttpClient) method.invoke(connector);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(status, bytes.length);
        try(var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private static final class Fixture implements AutoCloseable {
        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final ExecutorService executor = Executors.newCachedThreadPool();
        Fixture() throws IOException {
            server.setExecutor(executor);
            server.createContext("/api/v2/ping/", e -> respond(e, 200, "{\"version\":\"3.8.0\"}"));
            server.start();
        }
        TowerConnector connector(TowerHttpTimeouts timeouts) {
            return new TowerConnector("http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "token", false, false, "/api/v2", timeouts);
        }
        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
