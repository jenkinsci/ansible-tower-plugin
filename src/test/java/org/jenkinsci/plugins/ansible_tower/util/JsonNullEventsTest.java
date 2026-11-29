package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerTransientException;
import org.junit.jupiter.api.Test;

class JsonNullEventsTest {
    @Test void literalNullTextIsNotTreatedAsJsonNull() throws Exception {
        try(Fixture f = new Fixture()) {
            f.events = "{\"id\":1,\"event\":\"runner_on_failed\",\"stdout\":\"event fallback\",\"event_data\":{\"res\":{\"stderr\":\"null\",\"msg\":\"unused\"}}}";
            f.connector.getLogEventsOnce(50, "job");
            assertEquals("null", f.connector.getFailureMessage());
        }
    }

    @Test void nullOptionalObjectsAreSkipped() throws Exception {
        try(Fixture f = new Fixture()) {
            f.nodes = "{\"id\":1,\"summary_fields\":null},{\"id\":2,\"summary_fields\":{\"job\":null,\"unified_job_template\":null}}";
            assertTrue(f.connector.getLogEventsOnce(60, "workflow").isEmpty());
            f.events = "{\"id\":1,\"event\":\"runner_on_failed\",\"stdout\":\"output\",\"event_data\":null},"
                + "{\"id\":2,\"event\":\"runner_on_failed\",\"stdout\":\"output\",\"event_data\":{\"res\":null}}";
            f.connector.getLogEventsOnce(50, "job");
            assertEquals("", f.connector.getFailureMessage());
        }
    }

    @Test void nullFailureFieldsUseFallbackWithoutNullLabels() throws Exception {
        try(Fixture f = new Fixture()) {
            f.events = "{\"id\":1,\"event\":\"runner_on_failed\",\"stdout\":\"event fallback\",\"event_data\":{\"task\":null,\"host\":null,\"res\":{\"stderr\":null,\"msg\":\"Permission denied\"}}}";
            f.connector.getLogEventsOnce(50, "job");
            assertEquals("Permission denied", f.connector.getFailureMessage());
        }
    }

    @Test void nullMessageAndStdoutFallBackToEventOutput() throws Exception {
        try(Fixture f = new Fixture()) {
            f.events = "{\"id\":1,\"event\":\"runner_on_unreachable\",\"stdout\":\"event fallback\",\"event_data\":{\"res\":{\"stderr\":null,\"msg\":null,\"stdout\":null}}}";
            f.connector.getLogEventsOnce(50, "job");
            assertEquals("event fallback", f.connector.getFailureMessage());
        }
    }

    @Test void nullJobRemainsUnreadUntilItExistsAndTypeFallsBack() throws Exception {
        try(Fixture f = new Fixture()) {
            f.nodes = "{\"id\":1,\"summary_fields\":{\"job\":null}}";
            assertTrue(f.connector.getLogEventsOnce(60, "workflow").isEmpty());
            f.nodes = node("null");
            f.events = "{\"id\":1,\"stdout\":\"child output\"}";
            assertTrue(f.connector.getLogEventsOnce(60, "workflow").toString().contains("child output"));
            assertTrue(f.connector.getLogEventsOnce(60, "workflow").isEmpty());
        }
    }

    @Test void nullAndBlankExecutedTypesFallBackToTemplateType() throws Exception {
        for(String type : new String[] {"null", "\"\"", "\" \""}) {
            try(Fixture f = new Fixture()) {
                f.nodes = node(type);
                f.events = "{\"id\":1,\"stdout\":\"child output\"}";
                assertTrue(f.connector.getLogEventsOnce(60, "workflow").toString().contains("child output"), type);
            }
        }
    }

    @Test void failedTraversalDoesNotPublishOrDeduplicateUndeliveredFailureText() throws Exception {
        try(Fixture f = new Fixture()) {
            f.events = "{\"id\":1,\"event\":\"runner_on_failed\",\"stdout\":\"failure\",\"event_data\":{\"res\":{\"msg\":\"retained reason\"}}}";
            f.secondPage.set(true);
            assertThrows(AnsibleTowerTransientException.class, () -> f.connector.getLogEventsOnce(50, "job"));
            assertEquals("", f.connector.getFailureMessage(), "Failed imports must not publish partial metadata");
            f.secondPage.set(false);
            f.connector.getLogEventsOnce(50, "job");
            assertEquals("retained reason", f.connector.getFailureMessage());
            f.connector.getLogEventsOnce(50, "job");
            assertEquals("retained reason", f.connector.getFailureMessage());
        }
    }

    private static String node(String type) {
        return "{\"id\":1,\"summary_fields\":{\"job\":{\"id\":9,\"name\":\"child\",\"type\":"+type+",\"status\":\"successful\"},\"unified_job_template\":{\"unified_job_type\":\"job\"}}}";
    }

    private static class Fixture implements AutoCloseable {
        final HttpServer server;
        final TowerConnector connector;
        volatile String nodes = "", events = "";
        final AtomicBoolean secondPage = new AtomicBoolean();
        Fixture() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v2/", e -> {
                String path = e.getRequestURI().getPath();
                boolean fail = "page=2".equals(e.getRequestURI().getQuery());
                String body = path.endsWith("ping/") ? "{\"version\":\"3.8.0\"}"
                    : "{\"results\":[" + (path.contains("workflow_nodes") ? nodes : events) + "],\"next\":"
                        + (secondPage.get() ? "\"/jobs/50/job_events/?page=2\"" : "null") + "}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                e.sendResponseHeaders(fail ? 503 : 200, bytes.length);
                try(var out = e.getResponseBody()) { out.write(bytes); }
            });
            server.start();
            connector = new TowerConnector("http://127.0.0.1:"+server.getAddress().getPort(), null, null, "token", false, false);
            connector.setGetWorkflowChildLogs(true);
        }
        public void close() { connector.close(); server.stop(0); }
    }
}
