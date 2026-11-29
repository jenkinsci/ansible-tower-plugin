package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.apache.http.conn.params.ConnManagerParams;
import org.apache.http.impl.client.DefaultHttpClient;
import org.apache.http.params.BasicHttpParams;
import org.apache.http.params.HttpConnectionParams;
import org.apache.http.params.HttpParams;
import org.junit.jupiter.api.Test;

class TowerHttpTimeoutsTest {
    @Test void scopedResultReadPermissionsDoNotExposeArbitraryPropertiesOrMutation() throws Exception {
        var whitelist = new TowerStepResult.ReadWhitelist();
        var getter = java.util.Dictionary.class.getMethod("get", Object.class);
        assertTrue(whitelist.permitsMethod(getter, new TowerStepResult(), new Object[] {"OPERATION_STATE"}));
        assertFalse(whitelist.permitsMethod(getter, new java.util.Properties(), new Object[] {"secret"}));
        assertFalse(whitelist.permitsMethod(java.util.Properties.class.getMethod("setProperty", String.class, String.class),
            new TowerStepResult(), new Object[] {"OPERATION_STATE", "COMPLETED"}));
    }

    @Test void requestBudgetDefaultsAndOverridesPreserveLongLegacyReadSettings() {
        assertEquals(120, TowerHttpTimeouts.DEFAULTS.getRequestTimeoutSeconds());
        assertEquals(180, TowerHttpTimeouts.DEFAULTS.withReadTimeoutDefault(180).getRequestTimeoutSeconds());
        assertEquals(12, TowerHttpTimeouts.DEFAULTS.withRequestTimeoutDefault(12).getRequestTimeoutSeconds());
        assertEquals(8, new TowerHttpTimeouts(null,null,null,8).withRequestTimeoutDefault(12).getRequestTimeoutSeconds());
    }

    @Test void eachTimeoutHasIndependentDefaultsValidationAndSafeMilliseconds() {
        assertTimeouts(TowerHttpTimeouts.DEFAULTS, 10000, 10000L, 30000);
        assertTimeouts(new TowerHttpTimeouts(2, 3, 4), 2000, 3000L, 4000);
        assertTimeouts(new TowerHttpTimeouts(null, null, 120), 10000, 10000L, 120000);
        assertTimeouts(TowerHttpTimeouts.DEFAULTS.withReadTimeoutDefault(120), 10000, 10000L, 120000);
        assertTimeouts(new TowerHttpTimeouts(2, 3, 4).withReadTimeoutDefault(120), 2000, 3000L, 4000);
        assertTimeouts(new TowerHttpTimeouts(TowerHttpTimeouts.MAX_SECONDS, TowerHttpTimeouts.MAX_SECONDS,
            TowerHttpTimeouts.MAX_SECONDS), 2147483000, 2147483000L, 2147483000);
        for(int invalid : new int[] {-1, 0, TowerHttpTimeouts.MAX_SECONDS + 1}) {
            assertThrows(IllegalArgumentException.class, () -> new TowerHttpTimeouts(invalid, null, null));
            assertThrows(IllegalArgumentException.class, () -> new TowerHttpTimeouts(null, invalid, null));
            assertThrows(IllegalArgumentException.class, () -> new TowerHttpTimeouts(null, null, invalid));
        }
    }

    @Test void operationConnectorsAreIsolatedAndSerializedHandlesRetainTimeouts() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/ping/", e -> {
            byte[] body = "{\"version\":\"3.8.0\"}".getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200, body.length);
            try(var out = e.getResponseBody()) { out.write(body); }
        });
        server.start();
        try {
            TowerInstallation installation = new TowerInstallation("tower", "http://127.0.0.1:"
                + server.getAddress().getPort(), "", false, false);
            installation.setTowerReadTimeoutSeconds(120);
            TowerConnector first = installation.getTowerConnector(new TowerHttpTimeouts(2, 3, 4));
            TowerConnector second = installation.getTowerConnector(new TowerHttpTimeouts(5, 6, 7));
            assertParams(params(first), 2000, 3000L, 4000);
            assertParams(params(second), 5000, 6000L, 7000);
            assertEquals(120, installation.getTowerReadTimeoutSeconds());
            TowerJob job = new TowerJob(first); job.setJobId(42); job.setTemplateType("job");
            TowerJob restored = roundtrip(job);
            var field = TowerJob.class.getDeclaredField("connection"); field.setAccessible(true);
            assertParams(params((TowerConnector) field.get(restored)), 2000, 3000L, 4000);
            // Simulate primitive fields absent in a previously serialized connector.
            for(String name : new String[] {"connectTimeoutSeconds", "connectionPoolTimeoutSeconds", "readTimeoutSeconds"}) {
                var timeout = TowerConnector.class.getDeclaredField(name); timeout.setAccessible(true); timeout.setInt(first, 0);
            }
            assertParams(params(roundtrip(first)), 10000, 10000L, 30000);
        } finally { server.stop(0); }
    }

    private static void assertTimeouts(TowerHttpTimeouts timeouts, int connect, long pool, int read) {
        BasicHttpParams params = new BasicHttpParams();
        TowerConnector.configureHttpTimeouts(params, timeouts);
        assertParams(params, connect, pool, read);
    }
    private static void assertParams(HttpParams params, int connect, long pool, int read) {
        assertEquals(connect, HttpConnectionParams.getConnectionTimeout(params));
        assertEquals(pool, ConnManagerParams.getTimeout(params));
        assertEquals(read, HttpConnectionParams.getSoTimeout(params));
    }
    private static HttpParams params(TowerConnector connector) throws Exception {
        var method = TowerConnector.class.getDeclaredMethod("getHttpClient"); method.setAccessible(true);
        DefaultHttpClient client = (DefaultHttpClient) method.invoke(connector);
        try { return client.getParams().copy(); } finally { client.getConnectionManager().shutdown(); }
    }
    @SuppressWarnings("unchecked")
    private static <T> T roundtrip(T value) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try(var output = new ObjectOutputStream(bytes)) { output.writeObject(value); }
        try(var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) { return (T) input.readObject(); }
    }
}
