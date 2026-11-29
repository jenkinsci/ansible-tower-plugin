package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class WorkflowPendingTest {
    @Test
    void newWaitingPendingAndRunningChildrenRemainUnreadUntilTerminal() throws Exception {
        AtomicReference<String> status = new AtomicReference<>("new");
        AtomicInteger eventRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/", e -> {
            String path = e.getRequestURI().getPath(), body;
            if(path.endsWith("ping/")) { body = "{\"version\":\"3.8.0\"}"; }
            else if(path.contains("workflow_nodes")) {
                body = "{\"next\":null,\"results\":[{\"id\":1,\"summary_fields\":{\"job\":{"
                    + "\"id\":9,\"name\":\"child\",\"type\":\"job\",\"status\":\"" + status.get() + "\"}}}]}";
            } else {
                eventRequests.incrementAndGet();
                body = "{\"next\":null,\"results\":[{\"id\":1,\"stdout\":\"eventually available\"}]}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(200, bytes.length);
            try(var output = e.getResponseBody()) { output.write(bytes); }
        }); server.start();
        try(TowerConnector connector = new TowerConnector("http://127.0.0.1:" + server.getAddress().getPort(),
                null, null, "token", false, false)) {
            connector.setGetWorkflowChildLogs(true);
            for(String incomplete : new String[] {"new", "waiting", "pending", "running"}) {
                status.set(incomplete);
                assertTrue(connector.getLogEventsOnce(7, "workflow").isEmpty(), incomplete + " must remain unread");
            }
            assertEquals(0, eventRequests.get());
            status.set("successful");
            assertTrue(connector.getLogEventsOnce(7, "workflow").toString().contains("eventually available"));
            assertTrue(connector.getLogEventsOnce(7, "workflow").isEmpty());
            assertEquals(1, eventRequests.get());
        } finally { server.stop(0); }
    }

    @Test
    void nullJobNodeIsSkippedAndNullJobTypeFallsBackToUnifiedTemplateType() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/", e -> {
            String path = e.getRequestURI().getPath(), body;
            if(path.endsWith("ping/")) { body = "{\"version\":\"3.8.0\"}"; }
            else if(path.contains("workflow_nodes")) {
                body = "{\"next\":null,\"results\":["
                    + "{\"id\":1,\"summary_fields\":{\"job\":null}},"
                    + "{\"id\":2,\"summary_fields\":{\"job\":{\"id\":9,\"name\":\"child\",\"type\":null,\"status\":\"successful\"},"
                    + "\"unified_job_template\":{\"unified_job_type\":\"job\"}}}"
                    + "]}";
            } else {
                body = "{\"next\":null,\"results\":[{\"id\":1,\"stdout\":\"child output via fallback\"}]}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(200, bytes.length);
            try(var output = e.getResponseBody()) { output.write(bytes); }
        }); server.start();
        try(TowerConnector connector = new TowerConnector("http://127.0.0.1:" + server.getAddress().getPort(),
                null, null, "token", false, false)) {
            connector.setGetWorkflowChildLogs(true);
            String imported = connector.getLogEventsOnce(7, "workflow").toString();
            assertTrue(imported.contains("child output via fallback"), imported);
            assertFalse(imported.contains("Unknown job type"), imported);
        } finally { server.stop(0); }
    }
}
