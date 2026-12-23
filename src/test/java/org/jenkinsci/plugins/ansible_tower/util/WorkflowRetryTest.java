package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerTransientException;
import org.junit.jupiter.api.Test;

class WorkflowRetryTest {
    @Test
    void skipsUnavailableChildOutputOnceAndKeepsSiblingOutput() throws Exception {
        AtomicInteger unavailable = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String body;
            if(path.endsWith("ping/")) {
                body = "{\"version\":\"3.8.0\"}";
            } else if(path.contains("workflow_nodes")) {
                body = page(node(1, 8, "job") + "," + node(2, 9, "job") + "," + node(3, 10, "job"), null);
            } else if(path.contains("/jobs/9/")) {
                body = page("{\"id\":91,\"stdout\":\"VISIBLE_CHILD\"}", null);
            } else {
                unavailable.incrementAndGet();
                status = path.contains("/jobs/8/") ? 403 : 404;
                body = "{}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try(var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        try(TowerConnector connector = new TowerConnector("http://127.0.0.1:" + server.getAddress().getPort(),
                null, null, "token", false, false)) {
            var console = new java.io.ByteArrayOutputStream();
            connector.setConsole(new java.io.PrintStream(console));
            connector.setGetWorkflowChildLogs(true);
            connector.getOutcome().accepted(7, "workflow");
            assertTrue(connector.getLogEventsOnce(7, "workflow").toString().contains("VISIBLE_CHILD"));
            assertTrue(connector.getLogEventsOnce(7, "workflow").isEmpty());
            assertEquals(2, unavailable.get());
            assertFalse(console.toString().contains("HTTP request failed"));
            var result = new java.util.Properties();
            connector.getOutcome().publish(result);
            assertEquals("ACCEPTED", result.getProperty("OPERATION_STATE"));
            assertEquals("NONE", result.getProperty("ERROR_TYPE"));
            assertThrows(org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException.class,
                () -> connector.getLogEventsOnce(8, "job"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cyclicWorkflowFailsWithoutCommittingVisitedNodes() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/", e -> {
            String body = e.getRequestURI().getPath().endsWith("ping/")
                ? "{\"version\":\"3.8.0\"}" : page(node(1, 7, "workflow_job"), null);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(200, bytes.length);
            try(var output = e.getResponseBody()) { output.write(bytes); }
        }); server.start();
        try(TowerConnector connector = new TowerConnector("http://127.0.0.1:" + server.getAddress().getPort(),
                null, null, "token", false, false)) {
            connector.setGetWorkflowChildLogs(true);
            for(int attempt = 0; attempt < 2; attempt++) {
                var failure = assertThrows(org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException.class,
                    () -> connector.getLogEventsOnce(7, "workflow"));
                assertTrue(failure.getMessage().contains("Cyclic workflow"));
            }
        } finally { server.stop(0); }
    }

    @Test
    void retriesRetainEarlierOutputAcrossNestedChildrenAndPages() throws Exception {
        for(boolean nested : new boolean[] {false, true}) {
            for(boolean paginated : new boolean[] {false, true}) {
                AtomicInteger failures = new AtomicInteger();
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/api/v2/", e -> {
                    String path = e.getRequestURI().getPath();
                    boolean secondPage = "page=2".equals(e.getRequestURI().getQuery());
                    int status = 200;
                    String body;
                    if(path.endsWith("ping/")) { body = "{\"version\":\"3.8.0\"}"; }
                    else if(nested && path.equals("/api/v2/workflow_jobs/7/workflow_nodes/")) {
                        body = page(node(1, 8, "workflow_job"), null);
                    } else if(path.contains("workflow_nodes")) {
                        if(paginated && secondPage && failures.getAndIncrement() == 0) {
                            status = 503; body = "{}";
                        } else if(secondPage) { body = page(node(3, 10, "job"), null); }
                        else if(paginated) {
                            body = page(node(2, 9, "job"), path + "?page=2");
                        } else { body = page(node(2, 9, "job") + "," + node(3, 10, "job"), null); }
                    } else if(path.contains("/jobs/10/") && !paginated && failures.getAndIncrement() == 0) {
                        status = 503; body = "{}";
                    } else {
                        String text = path.contains("/jobs/9/") ? "FIRST_CHILD JENKINS_EXPORT VALUE=one" : "SECOND_CHILD";
                        body = page("{\"id\":91,\"stdout\":\"" + text + "\"}", null);
                    }
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    e.sendResponseHeaders(status, bytes.length);
                    try(var output = e.getResponseBody()) { output.write(bytes); }
                });
                server.start();
                try {
                    TowerConnector connector = new TowerConnector("http://127.0.0.1:" + server.getAddress().getPort(),
                        null, null, "token", false, false);
                    connector.setGetWorkflowChildLogs(true);
                    var exports = connector.getJenkinsExports();
                    assertThrows(AnsibleTowerTransientException.class, () -> connector.getLogEventsOnce(7, "workflow"));
                    assertSame(exports, connector.getJenkinsExports());
                    assertTrue(connector.getJenkinsExports().isEmpty(), "A failed import must not commit partial exports");
                    String recovered = connector.getLogEventsOnce(7, "workflow").toString();
                    assertTrue(recovered.contains("FIRST_CHILD"), "Earlier child lost: nested=" + nested + ", paginated=" + paginated);
                    assertTrue(recovered.contains("SECOND_CHILD"));
                    assertEquals("one", connector.getJenkinsExports().get("VALUE"));
                    assertSame(exports, connector.getJenkinsExports());
                    assertEquals("one", exports.get("VALUE"));
                    assertEquals(recovered.indexOf("FIRST_CHILD"), recovered.lastIndexOf("FIRST_CHILD"));
                    assertTrue(connector.getLogEventsOnce(7, "workflow").isEmpty());
                    connector.releaseToken();
                } finally { server.stop(0); }
            }
        }
    }

    private static String node(int node, int job, String type) {
        return "{\"id\":" + node + ",\"summary_fields\":{\"job\":{\"id\":" + job
            + ",\"name\":\"child\",\"status\":\"successful\",\"type\":\"" + type + "\"}}}";
    }

    private static String page(String results, String next) {
        return "{\"results\":[" + results + "],\"next\":" + (next == null ? "null" : "\"" + next + "\"") + "}";
    }
}
