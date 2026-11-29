package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;
import org.junit.jupiter.api.Test;

class MutationResponseTest {
    @Test void truncatedAcceptedLaunchIsUnknownWithoutRetrying() throws Exception {
        checkResponse(201, "20\r\n{\"id\":99}", "job_templates/12/launch/", "UNKNOWN");
    }

    @Test void malformedAcceptedLaunchIsUnknownWithoutRetrying() throws Exception {
        checkResponse(201, "invalid-chunk-size\r\n", "job_templates/12/launch/", "UNKNOWN");
    }

    @Test void truncatedAcceptedSyncIsUnknownWithoutRetrying() throws Exception {
        checkResponse(202, "20\r\n{\"id\":99}", "projects/12/update/", "UNKNOWN");
    }

    @Test void truncatedRejectionDoesNotImplyAcceptedLaunch() throws Exception {
        checkResponse(401, "20\r\n{}", "job_templates/12/launch/", "NOT_LAUNCHED");
    }

    private void checkResponse(int status, String chunkedBody, String endpoint, String expected) throws Exception {
        try(RawResponseFixture f = new RawResponseFixture(status, chunkedBody);
                TowerConnector c = f.connector()) {
            assertThrows(AnsibleTowerException.class, () -> c.makeRequest(TowerConnector.POST, endpoint, null, false));
            Properties result = new Properties();
            c.getOutcome().publish(result);
            assertEquals(expected, result.getProperty("OPERATION_STATE"));
            assertEquals("TRANSPORT", result.getProperty("ERROR_TYPE"));
            assertFalse(result.containsKey("JOB_ID"));
            assertFalse(result.containsKey("JOB_RESULT"));
            assertEquals(1, f.posts.get(), "Unconfirmed mutations must never be retried");
        }
    }

    private static final class RawResponseFixture implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final AtomicInteger posts = new AtomicInteger();
        final Future<?> serving;

        RawResponseFixture(int status, String chunkedBody) throws IOException {
            serving = worker.submit(() -> {
                try {
                    while(!server.isClosed()) {
                        try(Socket socket = server.accept()) {
                            BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                            String first = input.readLine();
                            while(!input.readLine().isEmpty()) { }
                            String response;
                            if(first.startsWith("GET ")) {
                                String body = "{\"version\":\"4.8.12\"}";
                                response = "HTTP/1.1 200 OK\r\nContent-Length: " + body.length()
                                    + "\r\nConnection: close\r\n\r\n" + body;
                            } else {
                                posts.incrementAndGet();
                                response = "HTTP/1.1 " + status + " Response\r\nTransfer-Encoding: chunked"
                                    + "\r\nConnection: close\r\n\r\n" + chunkedBody;
                            }
                            socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                            socket.getOutputStream().flush();
                        }
                    }
                } catch(IOException failure) {
                    if(!server.isClosed()) { throw new UncheckedIOException(failure); }
                }
            });
        }

        TowerConnector connector() {
            return new TowerConnector("http://127.0.0.1:" + server.getLocalPort(), null, null, "fake",
                false, false, "/api/controller/v2", new TowerHttpTimeouts(null, null, 2, 2));
        }

        @Override public void close() throws Exception {
            server.close();
            try { serving.get(5, TimeUnit.SECONDS); }
            finally { worker.shutdownNow(); }
        }
    }
}
