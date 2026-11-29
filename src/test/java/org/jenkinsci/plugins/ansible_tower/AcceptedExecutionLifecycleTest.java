package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpExchange;
import hudson.EnvVars;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.jenkinsci.plugins.ansible_tower.util.TowerProjectSync;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class AcceptedExecutionLifecycleTest {
    private enum Kind { JOB, WORKFLOW, SYNC }
    private enum Stop { LAUNCH_BODY, FIRST_STATUS, NONE }

    @Test void interruptedJobLaunchRetainsHandleAndCancels(JenkinsRule j) throws Exception {
        check(j, Kind.JOB, Stop.LAUNCH_BODY, false);
    }

    @Test void interruptedWorkflowLaunchRetainsHandleAndCancels(JenkinsRule j) throws Exception {
        check(j, Kind.WORKFLOW, Stop.LAUNCH_BODY, false);
    }

    @Test void interruptedSyncLaunchRetainsHandleAndCancels(JenkinsRule j) throws Exception {
        check(j, Kind.SYNC, Stop.LAUNCH_BODY, false);
    }

    @Test void interruptedAsyncJobLaunchCancelsBeforeReturningHandle(JenkinsRule j) throws Exception {
        check(j, Kind.JOB, Stop.LAUNCH_BODY, true);
    }

    @Test void interruptedAsyncSyncLaunchCancelsBeforeReturningHandle(JenkinsRule j) throws Exception {
        check(j, Kind.SYNC, Stop.LAUNCH_BODY, true);
    }

    @Test void interruptedFirstJobReadCanCancelLocationIdentity(JenkinsRule j) throws Exception {
        check(j, Kind.JOB, Stop.FIRST_STATUS, false);
    }

    @Test void interruptedFirstWorkflowReadCanCancelLocationIdentity(JenkinsRule j) throws Exception {
        check(j, Kind.WORKFLOW, Stop.FIRST_STATUS, false);
    }

    @Test void interruptedFirstSyncReadCanCancelLocationIdentity(JenkinsRule j) throws Exception {
        check(j, Kind.SYNC, Stop.FIRST_STATUS, false);
    }

    @Test void asyncSyncReturnsLocationHandleBeforeLoadingRelatedMetadata(JenkinsRule j) throws Exception {
        check(j, Kind.SYNC, Stop.NONE, true);
    }

    @Test void untrustedLocationCannotBeUsedToCancelAnotherExecution(JenkinsRule j) throws Exception {
        check(j, Kind.JOB, Stop.LAUNCH_BODY, false, true);
    }

    private void check(JenkinsRule j, Kind kind, Stop stop, boolean async) throws Exception {
        check(j, kind, stop, async, false);
    }

    private void check(JenkinsRule j, Kind kind, Stop stop, boolean async, boolean untrusted) throws Exception {
        try(var f = new AdaptiveExecutionTest.Fixture(j)) {
            boolean sync = kind == Kind.SYNC;
            String type = kind == Kind.WORKFLOW ? "workflow" : "job";
            String resource = sync ? "project_updates/88" : kind == Kind.WORKFLOW ? "workflow_jobs/101" : "jobs/101";
            String launch = sync ? "projects/12/update/" : kind == Kind.WORKFLOW
                ? "workflow_job_templates/1/launch/" : "job_templates/1/launch/";
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            AtomicInteger reads = new AtomicInteger(), cancels = new AtomicInteger();
            AtomicReference<Thread> caller = new AtomicReference<>();
            f.server.createContext("/api/controller/v2/" + launch, e -> {
                if(sync && e.getRequestMethod().equals("GET")) { respond(e, 200, "{\"can_update\":true}"); return; }
                f.launches.incrementAndGet();
                e.getResponseHeaders().set("Location", (untrusted ? "https://untrusted.invalid" : "")
                    + "/api/controller/v2/" + resource + "/");
                if(stop == Stop.LAUNCH_BODY) {
                    e.sendResponseHeaders(sync ? 202 : 201, 100);
                    try(var body = e.getResponseBody()) {
                        body.write('{'); body.flush(); entered.countDown(); release.await(15, TimeUnit.SECONDS);
                    } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    catch(IOException disconnected) { /* interrupted launch body */ }
                    finally { e.close(); }
                } else { respond(e, sync ? 202 : 201, "{}"); }
            });
            f.server.createContext("/api/controller/v2/" + resource + "/", e -> {
                if(e.getRequestURI().getPath().endsWith("cancel/")) {
                    if(e.getRequestMethod().equals("POST")) { cancels.incrementAndGet(); respond(e, 202, "{}"); }
                    else { respond(e, 200, "{\"can_cancel\":" + (cancels.get() == 0) + "}"); }
                    return;
                }
                reads.incrementAndGet();
                if(stop == Stop.FIRST_STATUS) {
                    entered.countDown();
                    try { release.await(15, TimeUnit.SECONDS); }
                    catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    finally { e.close(); }
                } else {
                    respond(e, 200, "{\"id\":" + (sync ? 88 : 101)
                        + ",\"url\":\"/api/controller/v2/" + resource + "/\",\"finished\":null,\"status\":\"running\","
                        + "\"related\":{\"events\":\"/api/controller/v2/" + resource + "/events/\"}}");
                }
            });
            f.server.createContext("/api/controller/v2/" + resource + "/events/", e -> respond(e, 200, "{\"next\":null,\"results\":[]}"));
            Properties result = new Properties();
            ExecutorService worker = Executors.newSingleThreadExecutor();
            Future<Boolean> execution = worker.submit(() -> {
                caller.set(Thread.currentThread());
                try {
                    AnsibleTowerRunner runner = new AnsibleTowerRunner();
                    boolean success = sync
                        ? runner.projectSync(System.out, "tower", null, "12", false, false, false,
                            new EnvVars(), null, null, result, async)
                        : runner.runJobTemplate(System.out, "tower", null, "1", "run", null, null,
                            null, null, null, null, null, false, "false", false, new EnvVars(), type,
                            false, null, null, result, async);
                    assertEquals(stop == Stop.NONE, success);
                    return Thread.currentThread().isInterrupted();
                } finally { Thread.interrupted(); }
            });
            try {
                if(stop != Stop.NONE) {
                    assertTrue(entered.await(10, TimeUnit.SECONDS));
                    caller.get().interrupt();
                }
                assertEquals(stop != Stop.NONE, execution.get(5, TimeUnit.SECONDS));
                assertEquals(1, f.launches.get());
                assertEquals(untrusted ? null : sync ? Long.valueOf(88) : "101", result.get(sync ? "SYNC_ID" : "JOB_ID"));
                assertEquals(stop == Stop.FIRST_STATUS ? 1 : 0, reads.get(), "No confirmation I/O before a handle exists");
                assertFalse(result.containsKey(sync ? "SYNC_RESULT" : "JOB_RESULT"));
                if(stop != Stop.NONE) {
                    assertEquals(untrusted ? 0 : 1, cancels.get());
                    assertEquals("UNKNOWN", result.getProperty("OPERATION_STATE"));
                    assertEquals("INTERRUPTED", result.getProperty("ERROR_TYPE"));
                    assertFalse(result.containsKey(sync ? "sync" : "job"), "Do not hand an interrupted operation back as async success");
                } else {
                    assertEquals(0, cancels.get());
                    TowerProjectSync handle = (TowerProjectSync) result.get("sync");
                    assertNotNull(handle);
                    assertTrue(handle.getLogs().isEmpty());
                    assertEquals(1, reads.get(), "Fetch related metadata on first use");
                    handle.releaseToken();
                }
            } finally { release.countDown(); worker.shutdownNow(); }
        }
    }

    private static void respond(HttpExchange e, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try { e.sendResponseHeaders(code, bytes.length); e.getResponseBody().write(bytes); }
        finally { e.close(); }
    }
}
