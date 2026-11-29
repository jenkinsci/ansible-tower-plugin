package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;

import com.cloudbees.plugins.credentials.*;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.sun.net.httpserver.HttpExchange;
import hudson.EnvVars;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class CancellationCleanupTest {
    @Test void jobOAuthCleanupSharesTheCancellationDeadline(JenkinsRule j) throws Exception {
        check(j, false, false, false);
    }

    @Test void syncOAuthCleanupSharesTheCancellationDeadline(JenkinsRule j) throws Exception {
        check(j, true, false, false);
    }

    @Test void timeSpentCancelingIsNotGrantedAgainToTokenCleanup(JenkinsRule j) throws Exception {
        check(j, false, true, false);
    }

    @Test void exhaustedCancellationBudgetSkipsRemoteTokenDeletion(JenkinsRule j) throws Exception {
        check(j, false, false, true);
    }

    private void check(JenkinsRule j, boolean sync, boolean delayedCancel, boolean exhausted) throws Exception {
        try(var f = new AdaptiveExecutionTest.Fixture(j)) {
            SystemCredentialsProvider.getInstance().getCredentials().add(new UsernamePasswordCredentialsImpl(
                CredentialsScope.GLOBAL, "cleanup-login", "", "fixture-user", "fixture-password"));
            var installation = AnsibleTowerGlobalConfig.get().getTowerInstallationByName("tower");
            installation.setTowerCredentialsId("cleanup-login");
            if(exhausted) { installation.setTowerRequestTimeoutSeconds(1); }
            AnsibleTowerGlobalConfig.get().save();
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), deleting = new CountDownLatch(1);
            AtomicInteger tokens = new AtomicInteger(), deletes = new AtomicInteger(), cancels = new AtomicInteger();
            AtomicReference<Thread> caller = new AtomicReference<>();
            f.server.createContext("/api/gateway/v1/tokens/", e -> {
                if(e.getRequestMethod().equals("POST")) {
                    tokens.incrementAndGet(); respond(e, 201, "{\"id\":44,\"token\":\"fixture-token\"}");
                } else {
                    deletes.incrementAndGet(); deleting.countDown();
                    try { release.await(20, TimeUnit.SECONDS); e.sendResponseHeaders(204, -1); }
                    catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    catch(IOException disconnected) { /* cancellation cleanup deadline */ }
                    finally { e.close(); }
                }
            });
            String resource = sync ? "project_updates/88" : "jobs/101";
            f.server.createContext("/api/controller/v2/" + resource + "/", e -> {
                if(e.getRequestURI().getPath().endsWith("cancel/")) {
                    if(e.getRequestMethod().equals("POST")) {
                        cancels.incrementAndGet();
                        try {
                            if(exhausted) { release.await(20, TimeUnit.SECONDS); }
                            else if(delayedCancel) { Thread.sleep(4000); }
                            respond(e, 202, "{}");
                        } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); e.close(); }
                        catch(IOException disconnected) { e.close(); }
                    } else { respond(e, 200, "{\"can_cancel\":" + (cancels.get() == 0) + "}"); }
                } else {
                    entered.countDown();
                    try { release.await(20, TimeUnit.SECONDS); }
                    catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    finally { e.close(); }
                }
            });
            Properties result = new Properties();
            ExecutorService worker = Executors.newSingleThreadExecutor();
            Future<Boolean> execution = worker.submit(() -> {
                caller.set(Thread.currentThread());
                try {
                    AnsibleTowerRunner runner = new AnsibleTowerRunner();
                    boolean success = sync
                        ? runner.projectSync(System.out, "tower", null, "12", false, false, false,
                            new EnvVars(), null, null, result, false)
                        : runner.runJobTemplate(System.out, "tower", null, "1", "run", null, null,
                            null, null, null, null, null, false, "false", false, new EnvVars(), "job",
                            false, null, null, result, false);
                    assertFalse(success);
                    return Thread.currentThread().isInterrupted();
                } finally { Thread.interrupted(); }
            });
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                long interruptedAt = System.nanoTime();
                caller.get().interrupt();
                if(!exhausted) { assertTrue(deleting.await(7, TimeUnit.SECONDS)); }
                long remaining = TimeUnit.SECONDS.toNanos(exhausted ? 4 : 12) - (System.nanoTime() - interruptedAt);
                assertTrue(remaining > 0);
                assertTrue(execution.get(remaining, TimeUnit.NANOSECONDS), "Restore interruption after cleanup");
                assertEquals(1, cancels.get());
                assertEquals(exhausted ? 0 : 1, deletes.get(), "Do not restart cleanup after its deadline");
                assertEquals(1, tokens.get());
                assertEquals(1, f.launches.get());
                assertEquals("UNKNOWN", result.getProperty("OPERATION_STATE"));
                assertEquals("INTERRUPTED", result.getProperty("ERROR_TYPE"));
                assertEquals(sync ? Long.valueOf(88) : "101", result.get(sync ? "SYNC_ID" : "JOB_ID"));
                assertFalse(result.containsKey(sync ? "SYNC_RESULT" : "JOB_RESULT"));
            } finally {
                release.countDown();
                try { execution.get(5, TimeUnit.SECONDS); }
                finally { worker.shutdownNow(); }
            }
        }
    }

    private static void respond(HttpExchange e, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try { e.sendResponseHeaders(code, bytes.length); e.getResponseBody().write(bytes); }
        finally { e.close(); }
    }
}
