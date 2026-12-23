package org.jenkinsci.plugins.ansible_tower.util;

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLHandshakeException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.sf.json.JSONObject;
import org.apache.http.util.EntityUtils;
import org.apache.http.params.BasicHttpParams;
import org.apache.http.params.HttpConnectionParams;
import org.apache.http.conn.params.ConnManagerParams;
import org.hamcrest.CoreMatchers;
import org.hamcrest.MatcherAssert;
import org.junit.jupiter.api.Test;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;

class TowerConnectorTest {

    @Test
    public void configureHttpTimeouts_appliesConnectPoolAndReadLimits() {
        BasicHttpParams params = new BasicHttpParams();

        TowerConnector.configureHttpTimeouts(params);

        MatcherAssert.assertThat(HttpConnectionParams.getConnectionTimeout(params), CoreMatchers.is(10000));
        MatcherAssert.assertThat(ConnManagerParams.getTimeout(params), CoreMatchers.is(10000L));
        MatcherAssert.assertThat(HttpConnectionParams.getSoTimeout(params), CoreMatchers.is(30000));
    }

    @Test
    void configuredReadTimeoutPreservesConnectLimitsAndRejectsUnboundedValues() {
        BasicHttpParams params = new BasicHttpParams();
        TowerConnector.configureHttpTimeouts(params, 120);
        MatcherAssert.assertThat(HttpConnectionParams.getSoTimeout(params), CoreMatchers.is(120000));
        MatcherAssert.assertThat(HttpConnectionParams.getConnectionTimeout(params), CoreMatchers.is(10000));
        MatcherAssert.assertThat(ConnManagerParams.getTimeout(params), CoreMatchers.is(10000L));
        TowerConnector.configureHttpTimeouts(params, TowerConnector.MAX_READ_TIMEOUT_SECONDS);
        MatcherAssert.assertThat(HttpConnectionParams.getSoTimeout(params), CoreMatchers.is(2147483000));
        for(int invalid : new int[] {-1, 0, TowerConnector.MAX_READ_TIMEOUT_SECONDS + 1}) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> TowerConnector.configureHttpTimeouts(params, invalid));
        }
    }

    @Test
    void configuredReadTimeoutAppliesToInitialPingAndGatewayAuthentication() throws Exception {
        AtomicInteger pingCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/api/controller/v2/ping/", exchange -> {
            pingCalls.incrementAndGet();
            delayedRespond(exchange, "{\"version\":\"4.6.0\"}");
        });
        server.createContext("/api/gateway/v1/tokens/", exchange -> delayedRespond(exchange, "{\"token\":\"token\"}"));
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), "user", "password",
                null, false, false, TowerConnector.API_BASE_PATH_AAP_CONTROLLER, new TowerHttpTimeouts(null,null,1,1));
            MatcherAssert.assertThat(pingCalls.get(), CoreMatchers.is(1));
            // Constructor ping failures are intentionally tolerated. No version means the first ping timed out.
            java.lang.reflect.Field version = TowerConnector.class.getDeclaredField("towerVersion");
            version.setAccessible(true);
            MatcherAssert.assertThat(version.get(connector), CoreMatchers.nullValue());
            AnsibleTowerException failure = org.junit.jupiter.api.Assertions.assertThrows(
                AnsibleTowerException.class, connector::testConnection);
            MatcherAssert.assertThat(failure.getMessage(), CoreMatchers.containsString("AAP platform gateway"));
            MatcherAssert.assertThat(failure.getMessage(), CoreMatchers.containsString("timed out"));
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void timedOutLaunchIsSentOnceAndRetainsUnknownOutcomeDiagnostic() throws Exception {
        AtomicInteger launches = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/ping/", exchange -> respond(exchange, "{\"version\":\"3.8.0\"}"));
        server.createContext("/api/v2/job_templates/12/launch/", exchange -> {
            launches.incrementAndGet();
            delayedRespond(exchange, "{\"id\":99}");
        });
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "test-token", false, false, TowerConnector.API_BASE_PATH_LEGACY, new TowerHttpTimeouts(null,null,1,1));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            connector.setConsole(new PrintStream(output, true, StandardCharsets.UTF_8));
            org.junit.jupiter.api.Assertions.assertThrows(AnsibleTowerException.class,
                () -> connector.submitTemplate(12L, null, null, null, null, null,
                    null, null, null, TowerConnector.JOB_TEMPLATE_TYPE));
            MatcherAssert.assertThat(launches.get(), CoreMatchers.is(1));
            MatcherAssert.assertThat(output.toString(StandardCharsets.UTF_8),
                CoreMatchers.containsString("outcome is unknown"));
        } finally {
            server.stop(0);
        }
    }

    private static void delayedRespond(HttpExchange exchange, String body) throws IOException {
        try {
            Thread.sleep(1500);
            respond(exchange, body);
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    public void transientTransportClassification_recognizesPeerCloseDuringHandshake() {
        SSLHandshakeException closed = new SSLHandshakeException("Handshake interrupted");
        closed.initCause(new EOFException());
        MatcherAssert.assertThat(TowerConnector.isTransientTransportFailure(new IOException(closed)), CoreMatchers.is(true));

        SSLHandshakeException terminated = new SSLHandshakeException("Remote host terminated the handshake");
        MatcherAssert.assertThat(TowerConnector.isTransientTransportFailure(terminated), CoreMatchers.is(true));
        terminated.initCause(new java.security.cert.CertificateException());
        MatcherAssert.assertThat(TowerConnector.isTransientTransportFailure(terminated), CoreMatchers.is(false));
        MatcherAssert.assertThat(TowerConnector.isTransientTransportFailure(new EOFException()), CoreMatchers.is(false));
    }

    @Test
    public void transientTransportClassification_excludesTlsConfigurationFailures() {
        MatcherAssert.assertThat(
            TowerConnector.isTransientTransportFailure(new SocketTimeoutException("timed out")),
            CoreMatchers.is(true));
        MatcherAssert.assertThat(
            TowerConnector.isTransientTransportFailure(new SSLHandshakeException("bad certificate")),
            CoreMatchers.is(false));
    }

    @Test
    public void workflowEvents_processCompletedParallelNodesAcrossPagesWithoutDuplicates() throws Exception {
        AtomicInteger firstPageCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/ping/", exchange -> respond(exchange,
            "{\"version\":\"3.8.0\"}"));
        server.createContext("/api/v2/workflow_jobs/7/workflow_nodes/", exchange -> {
            if(exchange.getRequestURI().getQuery().contains("page=2")) {
                respond(exchange, workflowPage(null, node(3, "third", "successful")));
                return;
            }
            boolean firstRequest = firstPageCalls.incrementAndGet() == 1;
            respond(exchange, workflowPage(
                "/api/v2/workflow_jobs/7/workflow_nodes/?page=2",
                node(1, "first", firstRequest ? "running" : "successful"),
                node(2, "second", "successful")));
        });
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "test-token", false, false);

            Vector<String> firstImport = connector.getLogEventsOnce(7L, TowerConnector.WORKFLOW_TEMPLATE_TYPE);
            Vector<String> secondImport = connector.getLogEventsOnce(7L, TowerConnector.WORKFLOW_TEMPLATE_TYPE);

            MatcherAssert.assertThat(firstImport.toString(), CoreMatchers.containsString("second => successful"));
            MatcherAssert.assertThat(firstImport.toString(), CoreMatchers.containsString("third => successful"));
            MatcherAssert.assertThat(firstImport.toString().contains("first =>"), CoreMatchers.is(false));
            MatcherAssert.assertThat(secondImport.toString(), CoreMatchers.containsString("first => successful"));
            MatcherAssert.assertThat(secondImport.toString().contains("second =>"), CoreMatchers.is(false));
            MatcherAssert.assertThat(secondImport.toString().contains("third =>"), CoreMatchers.is(false));
        } finally {
            server.stop(0);
        }
    }

    private static String node(long id, String name, String status) {
        return "{\"id\":" + id + ",\"summary_fields\":{\"job\":{\"id\":" + (100 + id)
            + ",\"name\":\"" + name + "\",\"status\":\"" + status
            + "\"},\"unified_job_template\":{\"unified_job_type\":\"job\"}}}";
    }

    private static String workflowPage(String next, String... nodes) {
        String nextValue = next == null ? "null" : "\"" + next + "\"";
        return "{\"next\":" + nextValue + ",\"results\":[" + String.join(",", nodes) + "]}";
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        respond(exchange, 200, body);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, response.length);
        try(OutputStream output = exchange.getResponseBody()) {
            output.write(response);
        }
    }

    @Test
    public void failedGet_writesSanitizedOperationalMetadataToBuildConsole() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/ping/", exchange -> respond(exchange, "{\"version\":\"3.8.0\"}"));
        server.createContext("/api/v2/job_templates/", exchange -> respond(exchange, 502, "gateway failure"));
        server.start();
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "test-token", false, false, "/api/v2", new TowerHttpTimeouts(null,null,null,1));
            connector.setConsole(new PrintStream(output, true, StandardCharsets.UTF_8));

            org.junit.jupiter.api.Assertions.assertThrows(AnsibleTowerException.class, () ->
                connector.makeRequest(TowerConnector.GET, "/job_templates/?name=private-template", null, false));

            String console = output.toString(StandardCharsets.UTF_8);
            MatcherAssert.assertThat(console, CoreMatchers.containsString("method=GET"));
            MatcherAssert.assertThat(console, CoreMatchers.containsString(
                "url=http://127.0.0.1:" + server.getAddress().getPort()
                    + "/api/v2/job_templates/?name=<redacted>"));
            MatcherAssert.assertThat(console, CoreMatchers.containsString("httpStatus=502"));
            MatcherAssert.assertThat(console, CoreMatchers.containsString("durationMs="));
            MatcherAssert.assertThat(console, CoreMatchers.containsString("name=<redacted>"));
            MatcherAssert.assertThat(console.contains("private-template"), CoreMatchers.is(false));
            MatcherAssert.assertThat(console.contains("test-token"), CoreMatchers.is(false));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void nonSuccessLookupResponses_areNotParsedOrCopiedIntoConsoleException() throws Exception {
        String html = "<html><style>secret-route-style</style><h1>Application is not available</h1></html>";
        AtomicInteger responseStatus = new AtomicInteger(503);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/ping/", exchange -> respond(exchange, "{\"version\":\"3.8.0\"}"));
        server.createContext("/api/v2/workflow_job_templates/8/",
            exchange -> respond(exchange, responseStatus.get(), html));
        server.start();
        try {
            int[] representativeStatuses = {400, 401, 403, 404, 429, 500, 502, 503, 504};
            for(int status : representativeStatuses) {
                responseStatus.set(status);
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                TowerConnector connector = new TowerConnector(
                    "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                    "test-token", false, false, "/api/v2", new TowerHttpTimeouts(null,null,null,1));
                connector.setConsole(new PrintStream(output, true, StandardCharsets.UTF_8));

                AnsibleTowerException failure = org.junit.jupiter.api.Assertions.assertThrows(
                    AnsibleTowerException.class,
                    () -> connector.getJobTemplate("8", TowerConnector.WORKFLOW_TEMPLATE_TYPE));

                MatcherAssert.assertThat(failure.getMessage().contains("<html>"), CoreMatchers.is(false));
                MatcherAssert.assertThat(failure.getMessage().contains("secret-route-style"), CoreMatchers.is(false));
                String console = output.toString(StandardCharsets.UTF_8);
                MatcherAssert.assertThat(console, CoreMatchers.containsString("httpStatus=" + status));
                MatcherAssert.assertThat(console.contains("<html>"), CoreMatchers.is(false));
                MatcherAssert.assertThat(console.contains("secret-route-style"), CoreMatchers.is(false));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void transientLaunchResponse_warnsThatOutcomeIsUnknownWithoutLoggingBody() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/ping/", exchange -> respond(exchange, "{\"version\":\"3.8.0\"}"));
        server.createContext("/api/v2/job_templates/12/launch/",
            exchange -> respond(exchange, 502, "gateway failure"));
        server.start();
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "test-token", false, false);
            connector.setConsole(new PrintStream(output, true, StandardCharsets.UTF_8));
            JSONObject body = new JSONObject();
            body.put("extra_vars", "TOP_SECRET_VALUE");

            connector.makeRequest(TowerConnector.POST,
                "/job_templates/12/launch/", body, false);

            String console = output.toString(StandardCharsets.UTF_8);
            MatcherAssert.assertThat(console, CoreMatchers.containsString("method=POST"));
            MatcherAssert.assertThat(console, CoreMatchers.containsString(
                "url=http://127.0.0.1:" + server.getAddress().getPort()
                    + "/api/v2/job_templates/12/launch/"));
            MatcherAssert.assertThat(console, CoreMatchers.containsString("httpStatus=502"));
            MatcherAssert.assertThat(console, CoreMatchers.containsString("launch outcome is unknown"));
            MatcherAssert.assertThat(console, CoreMatchers.containsString("Automatic retry was not performed"));
            MatcherAssert.assertThat(console.contains("TOP_SECRET_VALUE"), CoreMatchers.is(false));
            MatcherAssert.assertThat(console.contains("test-token"), CoreMatchers.is(false));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void projectSyncPost_isClassifiedAsHavingAnUncertainOutcome() {
        MatcherAssert.assertThat(
            TowerConnector.isOutcomeUncertainEndpoint("/projects/12/update/"), CoreMatchers.is(true));
        MatcherAssert.assertThat(
            TowerConnector.unknownOutcomeMessage("/projects/12/update/", "Jenkins received HTTP 503"),
            CoreMatchers.containsString("project sync outcome is unknown"));
    }

    @Test
    public void createJsonEntity_encodesNonAsciiContentAsUtf8() throws IOException {
        JSONObject body = new JSONObject();
        body.put("message", "Tiếng Việt");

        byte[] content = EntityUtils.toByteArray(TowerConnector.createJsonEntity(body));

        MatcherAssert.assertThat(content, CoreMatchers.is(body.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void normalizeBaseURL_removesTrailingSlash() {
        MatcherAssert.assertThat(
                TowerConnector.normalizeBaseURL("https://tower.example.com/"),
                CoreMatchers.is("https://tower.example.com"));
    }

    @Test
    public void normalizeApiBasePath_defaultsToLegacy() {
        MatcherAssert.assertThat(
                TowerConnector.normalizeApiBasePath(null),
                CoreMatchers.is(TowerConnector.API_BASE_PATH_LEGACY));
    }

    @Test
    public void normalizeApiBasePath_addsLeadingSlashAndRemovesTrailingSlash() {
        MatcherAssert.assertThat(
                TowerConnector.normalizeApiBasePath("api/controller/v2/"),
                CoreMatchers.is(TowerConnector.API_BASE_PATH_AAP_CONTROLLER));
    }

    @Test
    public void buildEndpoint_usesLegacyApiBasePathByDefault() {
        MatcherAssert.assertThat(
                TowerConnector.buildEndpoint("workflow_job_templates/8/", null),
                CoreMatchers.is("/api/v2/workflow_job_templates/8/"));
    }

    @Test
    public void buildEndpoint_usesAAPControllerApiBasePath() {
        MatcherAssert.assertThat(
                TowerConnector.buildEndpoint("workflow_job_templates/8/", TowerConnector.API_BASE_PATH_AAP_CONTROLLER),
                CoreMatchers.is("/api/controller/v2/workflow_job_templates/8/"));
    }

    @Test
    public void buildEndpoint_keepsAbsoluteApiEndpoint() {
        MatcherAssert.assertThat(
                TowerConnector.buildEndpoint("/api/v2/jobs/", TowerConnector.API_BASE_PATH_AAP_CONTROLLER),
                CoreMatchers.is("/api/v2/jobs/"));
    }

    @Test
    public void buildOAuthTokenEndpoint_usesLegacyApiBasePathByDefault() {
        MatcherAssert.assertThat(
                TowerConnector.buildOAuthTokenEndpoint(null),
                CoreMatchers.is("/api/v2/tokens/"));
    }

    @Test
    public void buildOAuthTokenEndpoint_usesGatewayForAAPControllerApiBasePath() {
        MatcherAssert.assertThat(
                TowerConnector.buildOAuthTokenEndpoint(TowerConnector.API_BASE_PATH_AAP_CONTROLLER),
                CoreMatchers.is(TowerConnector.API_GATEWAY_TOKEN_ENDPOINT));
    }

    @Test
    public void shouldProbeOAuthSupport_keepsLegacyProbe() {
        MatcherAssert.assertThat(
                TowerConnector.shouldProbeOAuthSupport(TowerConnector.API_BASE_PATH_LEGACY),
                CoreMatchers.is(true));
    }

    @Test
    public void shouldProbeOAuthSupport_skipsProbeForAAPControllerMode() {
        MatcherAssert.assertThat(
                TowerConnector.shouldProbeOAuthSupport(TowerConnector.API_BASE_PATH_AAP_CONTROLLER),
                CoreMatchers.is(false));
    }

    @Test
    public void buildJobURL_keepsLegacyJobURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://ansible.example.com", TowerConnector.API_BASE_PATH_LEGACY, 8, "job"),
                CoreMatchers.is("https://ansible.example.com/#/jobs/8"));
    }

    @Test
    public void buildJobURL_usesLegacyWorkflowJobURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://ansible.example.com", TowerConnector.API_BASE_PATH_LEGACY, 770889, "workflow_job"),
                CoreMatchers.is("https://ansible.example.com/#/jobs/workflow/770889"));
    }

    @Test
    public void buildJobURL_usesLegacyWorkflowAliasURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://ansible.example.com", TowerConnector.API_BASE_PATH_LEGACY, 770889, TowerConnector.WORKFLOW_TEMPLATE_TYPE),
                CoreMatchers.is("https://ansible.example.com/#/jobs/workflow/770889"));
    }

    @Test
    public void buildJobURL_keepsLegacyProjectUpdateURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://ansible.example.com", TowerConnector.API_BASE_PATH_LEGACY, 9, "project_update"),
                CoreMatchers.is("https://ansible.example.com/#/jobs/project/9"));
    }

    @Test
    public void buildJobURL_keepsLegacyInventoryUpdateURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://ansible.example.com", TowerConnector.API_BASE_PATH_LEGACY, 10, "inventory_update"),
                CoreMatchers.is("https://ansible.example.com/#/jobs/inventory/10"));
    }

    @Test
    public void buildJobURL_usesAAPControllerPlaybookOutputURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://aap.example.com", TowerConnector.API_BASE_PATH_AAP_CONTROLLER, 8, "job"),
                CoreMatchers.is("https://aap.example.com/execution/jobs/playbook/8/output"));
    }

    @Test
    public void buildJobURL_usesAAPControllerWorkflowOutputURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://aap.example.com", TowerConnector.API_BASE_PATH_AAP_CONTROLLER, 7, "workflow_job"),
                CoreMatchers.is("https://aap.example.com/execution/jobs/workflow/7/output"));
    }

    @Test
    public void buildJobURL_usesAAPControllerProjectUpdateOutputURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://aap.example.com", TowerConnector.API_BASE_PATH_AAP_CONTROLLER, 9, "project_update"),
                CoreMatchers.is("https://aap.example.com/execution/jobs/project_update/9/output"));
    }

    @Test
    public void buildJobURL_usesAAPControllerInventoryUpdateOutputURL() {
        MatcherAssert.assertThat(
                TowerConnector.buildJobURL("https://aap.example.com", TowerConnector.API_BASE_PATH_AAP_CONTROLLER, 10, "inventory_update"),
                CoreMatchers.is("https://aap.example.com/execution/jobs/inventory_update/10/output"));
    }

    @Test
    public void isTransientGatewayStatus_onlyRetriesGatewayFailures() {
        MatcherAssert.assertThat(TowerConnector.isTransientGatewayStatus(502), CoreMatchers.is(true));
        MatcherAssert.assertThat(TowerConnector.isTransientGatewayStatus(503), CoreMatchers.is(true));
        MatcherAssert.assertThat(TowerConnector.isTransientGatewayStatus(504), CoreMatchers.is(true));
        MatcherAssert.assertThat(TowerConnector.isTransientGatewayStatus(500), CoreMatchers.is(false));
        MatcherAssert.assertThat(TowerConnector.isTransientGatewayStatus(200), CoreMatchers.is(false));
    }

    @Test
    public void buildRetryLogMessage_containsOperationalMetadataWithoutPayload() {
        String message = TowerConnector.buildRetryLogMessage(
                "workflow_events_poll", 720828L, TowerConnector.WORKFLOW_TEMPLATE_TYPE,
                "/api/controller/v2/workflow_jobs/720828/workflow_nodes/", 502, 1, 5, 10000L);

        MatcherAssert.assertThat(message, CoreMatchers.is(
                "workflow_events_poll failed: jobId=720828, templateType=workflow, "
                + "endpoint=/api/controller/v2/workflow_jobs/720828/workflow_nodes/, "
                + "httpStatus=502, attempt=1/5, retryDelayMs=10000"));
    }

    @Test
    public void buildRetryExhaustedLogMessage_containsFinalAttemptMetadata() {
        String message = TowerConnector.buildRetryExhaustedLogMessage(
                "job_status_poll", 720828L, TowerConnector.JOB_TEMPLATE_TYPE,
                "/api/controller/v2/jobs/720828/", 504, 6);

        MatcherAssert.assertThat(message, CoreMatchers.is(
                "job_status_poll exhausted retries: jobId=720828, templateType=job, "
                + "endpoint=/api/controller/v2/jobs/720828/, httpStatus=504, attempts=6"));
    }

    @Test
    public void autoTemplateType_resolvesJobTemplateThroughUnifiedApi() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/controller/v2/ping/", exchange -> respond(exchange, "{\"version\":\"4.6.0\"}"));
        server.createContext("/api/controller/v2/unified_job_templates/", exchange -> respond(exchange,
            "{\"count\":1,\"results\":[{\"id\":12,\"type\":\"job_template\"}]}"));
        server.createContext("/api/controller/v2/job_templates/12/", exchange -> respond(exchange,
            "{\"id\":12,\"name\":\"deploy\"}"));
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "test-token", false, false, TowerConnector.API_BASE_PATH_AAP_CONTROLLER);

            TowerConnector.ResolvedTemplate resolved = connector.resolveJobTemplate(
                "12", TowerConnector.AUTO_TEMPLATE_TYPE);

            MatcherAssert.assertThat(resolved.getTemplateType(), CoreMatchers.is(TowerConnector.JOB_TEMPLATE_TYPE));
            MatcherAssert.assertThat(resolved.getTemplate().getLong("id"), CoreMatchers.is(12L));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void autoTemplateType_rejectsAmbiguousJobAndWorkflowNames() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/controller/v2/ping/", exchange -> respond(exchange, "{\"version\":\"4.6.0\"}"));
        server.createContext("/api/controller/v2/unified_job_templates/", exchange -> respond(exchange,
            "{\"count\":2,\"results\":[{\"id\":12,\"type\":\"job_template\"},"
                + "{\"id\":13,\"type\":\"workflow_job_template\"}]}"));
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "test-token", false, false, TowerConnector.API_BASE_PATH_AAP_CONTROLLER);

            AnsibleTowerException failure = org.junit.jupiter.api.Assertions.assertThrows(
                AnsibleTowerException.class,
                () -> connector.resolveJobTemplate("deploy", TowerConnector.AUTO_TEMPLATE_TYPE));

            MatcherAssert.assertThat(failure.getMessage(), CoreMatchers.containsString("ambiguous"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void aapGatewayTokenFailure_doesNotFallBackToComponentAuth() throws Exception {
        AtomicInteger componentCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/controller/v2/ping/", exchange -> respond(exchange, "{\"version\":\"4.6.0\"}"));
        server.createContext("/api/gateway/v1/tokens/", exchange -> respond(exchange, 403, "{}"));
        server.createContext("/api/controller/v2/authtoken/", exchange -> {
            componentCalls.incrementAndGet();
            respond(exchange, "{}");
        });
        server.createContext("/api/controller/v2/jobs/", exchange -> {
            componentCalls.incrementAndGet();
            respond(exchange, "{}");
        });
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), "user", "password",
                null, false, false, TowerConnector.API_BASE_PATH_AAP_CONTROLLER);

            AnsibleTowerException failure = org.junit.jupiter.api.Assertions.assertThrows(
                AnsibleTowerException.class,
                () -> connector.makeRequest(TowerConnector.GET, "/jobs/", null, false));

            MatcherAssert.assertThat(failure.getMessage(), CoreMatchers.containsString("AAP platform gateway"));
            MatcherAssert.assertThat(componentCalls.get(), CoreMatchers.is(0));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void projectUpdateEvents_arePaginatedAndDeduplicated() throws Exception {
        AtomicInteger firstPageCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/controller/v2/ping/", exchange -> respond(exchange, "{\"version\":\"4.6.0\"}"));
        server.createContext("/api/controller/v2/project_updates/9/events/", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            if(query != null && query.contains("page=2")) {
                respond(exchange, "{\"next\":null,\"results\":[{\"id\":2,\"stdout\":\"second\"}]}");
            } else if(firstPageCalls.incrementAndGet() == 1) {
                respond(exchange, "{\"next\":\"/api/controller/v2/project_updates/9/events/?page=2\","
                    + "\"results\":[{\"id\":1,\"stdout\":\"first\"}]}");
            } else {
                respond(exchange, "{\"next\":null,\"results\":[]}");
            }
        });
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "test-token", false, false, TowerConnector.API_BASE_PATH_AAP_CONTROLLER);

            Vector<String> first = connector.logProjectSync(9L);
            Vector<String> second = connector.logProjectSync(9L);

            MatcherAssert.assertThat(first.toString(), CoreMatchers.containsString("first"));
            MatcherAssert.assertThat(first.toString(), CoreMatchers.containsString("second"));
            MatcherAssert.assertThat(second.isEmpty(), CoreMatchers.is(true));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void aapLaunch_usesModernCredentialsFieldAndTrimsReferences() throws Exception {
        AtomicReference<String> credentialQuery = new AtomicReference<String>();
        AtomicReference<JSONObject> launchBody = new AtomicReference<JSONObject>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/controller/v2/ping/", exchange -> respond(exchange, "{\"version\":\"4.6.0\"}"));
        server.createContext("/api/controller/v2/credential_types/", exchange -> respond(exchange,
            "{\"count\":2,\"results\":[{\"id\":1,\"kind\":\"ssh\"},{\"id\":2,\"kind\":\"vault\"}]}"));
        server.createContext("/api/controller/v2/credentials/", exchange -> {
            credentialQuery.set(exchange.getRequestURI().getQuery());
            respond(exchange, "{\"count\":1,\"results\":[{\"id\":5,\"credential_type\":1}]}");
        });
        server.createContext("/api/controller/v2/job_templates/12/launch/", exchange -> {
            launchBody.set(JSONObject.fromObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            respond(exchange, 201, "{\"id\":99}");
        });
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                "test-token", false, false, TowerConnector.API_BASE_PATH_AAP_CONTROLLER);

            long jobId = connector.submitTemplate(12L, null, null, null, null, null,
                null, "  machine cred  ", null, TowerConnector.JOB_TEMPLATE_TYPE);

            MatcherAssert.assertThat(jobId, CoreMatchers.is(99L));
            MatcherAssert.assertThat(credentialQuery.get(), CoreMatchers.is("name=machine+cred"));
            MatcherAssert.assertThat(launchBody.get().containsKey("credentials"), CoreMatchers.is(true));
            MatcherAssert.assertThat(launchBody.get().getJSONArray("credentials").getLong(0), CoreMatchers.is(5L));
            MatcherAssert.assertThat(launchBody.get().containsKey("credential"), CoreMatchers.is(false));
            MatcherAssert.assertThat(launchBody.get().containsKey("vault_credential"), CoreMatchers.is(false));
        } finally {
            server.stop(0);
        }
    }
    @Test
    void numericTemplatesFetchDetailsOnlyOnceAndRetainPromptValidationFields() throws Exception {
        AtomicInteger detailCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/ping/", exchange -> respond(exchange, "{\"version\":\"3.8.0\"}"));
        for(String endpoint : new String[] {"job_templates", "workflow_job_templates"}) {
            server.createContext("/api/v2/" + endpoint + "/12/", exchange -> {
                detailCalls.incrementAndGet();
                respond(exchange, "{\"id\":12,\"ask_variables_on_launch\":true,\"ask_limit_on_launch\":false,\"extra_vars\":\"key: value\"}");
            });
        }
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null, "test-token", false, false);
            for(String type : new String[] {"job", "workflow"}) {
                detailCalls.set(0);
                TowerConnector.ResolvedTemplate result = connector.resolveJobTemplate("12", type);
                MatcherAssert.assertThat(detailCalls.get(), CoreMatchers.is(1));
                MatcherAssert.assertThat(result.getTemplateType(), CoreMatchers.is(type));
                MatcherAssert.assertThat(result.getTemplate().getLong("id"), CoreMatchers.is(12L));
                MatcherAssert.assertThat(result.getTemplate().getBoolean("ask_variables_on_launch"), CoreMatchers.is(true));
                MatcherAssert.assertThat(result.getTemplate().getBoolean("ask_limit_on_launch"), CoreMatchers.is(false));
                MatcherAssert.assertThat(result.getTemplate().getString("extra_vars"), CoreMatchers.is("key: value"));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void namedTemplateStillFetchesFullDetailsAndNumericLookupStillRequiresId() throws Exception {
        AtomicInteger nameCalls = new AtomicInteger();
        AtomicInteger detailCalls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/ping/", exchange -> respond(exchange, "{\"version\":\"3.8.0\"}"));
        server.createContext("/api/v2/job_templates/", exchange -> {
            if(exchange.getRequestURI().getQuery() != null) {
                nameCalls.incrementAndGet();
                respond(exchange, "{\"count\":1,\"results\":[{\"id\":12}]}");
            } else if(exchange.getRequestURI().getPath().endsWith("/13/")) {
                respond(exchange, "{}");
            } else {
                detailCalls.incrementAndGet();
                respond(exchange, "{\"id\":12,\"ask_variables_on_launch\":true}");
            }
        });
        server.start();
        try {
            TowerConnector connector = new TowerConnector(
                "http://127.0.0.1:" + server.getAddress().getPort(), null, null, "test-token", false, false);
            JSONObject template = connector.getJobTemplate("deploy", "job");
            MatcherAssert.assertThat(nameCalls.get(), CoreMatchers.is(1));
            MatcherAssert.assertThat(detailCalls.get(), CoreMatchers.is(1));
            MatcherAssert.assertThat(template.getBoolean("ask_variables_on_launch"), CoreMatchers.is(true));
            AnsibleTowerException missingId = org.junit.jupiter.api.Assertions.assertThrows(
                AnsibleTowerException.class, () -> connector.getJobTemplate("13", "job"));
            MatcherAssert.assertThat(missingId.getMessage(), CoreMatchers.containsString("does not exist"));
        } finally {
            server.stop(0);
        }
    }

}
