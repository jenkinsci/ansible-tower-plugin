package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;

import hudson.EnvVars;
import java.io.IOException;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class InterruptedExecutionTest {
    private enum Phase { STATUS_IO, RETRY_WAIT, POLL_WAIT }

    @Test void jobStatusInterruptionCancelsAcceptedJob(JenkinsRule j) throws Exception {
        checkCancellation(j, false, false, Phase.STATUS_IO);
    }

    @Test void workflowStatusInterruptionCancelsAcceptedWorkflow(JenkinsRule j) throws Exception {
        checkCancellation(j, false, true, Phase.STATUS_IO);
    }

    @Test void jobRetryInterruptionCancelsAcceptedJob(JenkinsRule j) throws Exception {
        checkCancellation(j, false, false, Phase.RETRY_WAIT);
    }

    @Test void jobPollSleepInterruptionCancelsAcceptedJob(JenkinsRule j) throws Exception {
        checkCancellation(j, false, false, Phase.POLL_WAIT);
    }

    @Test void syncStatusInterruptionCancelsAcceptedSync(JenkinsRule j) throws Exception {
        checkCancellation(j, true, false, Phase.STATUS_IO);
    }

    @Test void syncRetryInterruptionCancelsAcceptedSync(JenkinsRule j) throws Exception {
        checkCancellation(j, true, false, Phase.RETRY_WAIT);
    }

    @Test void syncPollSleepInterruptionCancelsAcceptedSync(JenkinsRule j) throws Exception {
        checkCancellation(j, true, false, Phase.POLL_WAIT);
    }

    @Test void cancellationRejectionStillPreservesInterruption(JenkinsRule j) throws Exception {
        checkCancellation(j, false, false, Phase.STATUS_IO, 403, false);
    }

    @Test void cancellationHasItsOwnBoundedDeadline(JenkinsRule j) throws Exception {
        checkCancellation(j, false, false, Phase.STATUS_IO, 202, true);
    }

    @Test void pipelineTimeoutPreservesAbortedAndBlocksDownstreamSteps(JenkinsRule j) throws Exception {
        try(var f = new AdaptiveExecutionTest.Fixture(j)) {
            AtomicInteger jobCancels = new AtomicInteger(), syncCancels = new AtomicInteger();
            AtomicBoolean canceledCurrent = new AtomicBoolean();
            CountDownLatch releasePatch = new CountDownLatch(1);
            f.server.createContext("/api/controller/v2/workflow_job_templates/1/", e -> {
                boolean launch = e.getRequestURI().getPath().endsWith("launch/");
                respond(e, launch ? 201 : 200, launch ? "{\"id\":101,\"type\":\"workflow_job\"}" : "{\"id\":1}");
            });
            f.server.createContext("/api/controller/v2/workflow_jobs/101/", e -> {
                if(e.getRequestURI().getPath().endsWith("cancel/")) {
                    if("GET".equals(e.getRequestMethod())) {
                        respond(e, 200, "{\"can_cancel\":" + (!canceledCurrent.get()) + "}");
                    } else {
                        jobCancels.incrementAndGet();
                        canceledCurrent.set(true);
                        respond(e, 202, "{}");
                    }
                    return;
                }
                respond(e, 200, "{\"id\":101,\"status\":\"running\",\"finished\":null,\"failed\":false}");
            });
            f.server.createContext("/api/controller/v2/projects/12/", e -> {
                String path = e.getRequestURI().getPath();
                if(path.endsWith("/update/")) {
                    if("GET".equals(e.getRequestMethod())) { respond(e, 200, "{\"can_update\":true}"); }
                    else {
                        respond(e, 202, "{\"id\":202,\"url\":\"/api/controller/v2/project_updates/202/\","
                            + "\"related\":{\"cancel\":\"/api/controller/v2/project_updates/202/cancel/\"}}");
                    }
                } else if("PATCH".equals(e.getRequestMethod())) {
                    try { releasePatch.await(15, TimeUnit.SECONDS); }
                    catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    finally { e.close(); }
                } else {
                    respond(e, 200, "{\"id\":12,\"scm_type\":\"git\",\"related\":{\"update\":\"/api/controller/v2/projects/12/update/\"}}");
                }
            });
            f.server.createContext("/api/controller/v2/project_updates/202/", e -> {
                if(e.getRequestURI().getPath().endsWith("cancel/")) {
                    syncCancels.incrementAndGet();
                    respond(e, 202, "{}");
                } else {
                    respond(e, 200, "{\"id\":202,\"status\":\"running\",\"finished\":null,\"failed\":false,"
                        + "\"related\":{\"cancel\":\"/api/controller/v2/project_updates/202/cancel/\"}}");
                }
            });
            try {
                for(boolean failFlag : new boolean[] {false, true}) {
                    canceledCurrent.set(false);
                    var jobRun = runPipeline(j, "timeout-job-" + failFlag,
                        "node { timeout(time: 2, unit: 'SECONDS') { "
                        + "ansibleTower(towerServer:'tower', jobTemplate:'1', templateType:'workflow', jobType:'run', "
                        + "towerLogLevel:'false', throwExceptionWhenFail:" + failFlag + ") }; echo 'DOWNSTREAM_RAN' }");
                    assertEquals(hudson.model.Result.ABORTED, jobRun.getResult(), "ansibleTower throwExceptionWhenFail=" + failFlag);
                    assertFalse(JenkinsRule.getLog(jobRun).contains("DOWNSTREAM_RAN"));

                    var syncRun = runPipeline(j, "timeout-sync-" + failFlag,
                        "node { timeout(time: 2, unit: 'SECONDS') { "
                        + "ansibleTowerProjectSync(towerServer:'tower', project:'12', throwExceptionWhenFail:" + failFlag + ") }; "
                        + "echo 'DOWNSTREAM_RAN' }");
                    assertEquals(hudson.model.Result.ABORTED, syncRun.getResult(), "projectSync throwExceptionWhenFail=" + failFlag);
                    assertFalse(JenkinsRule.getLog(syncRun).contains("DOWNSTREAM_RAN"));

                    var revRun = runPipeline(j, "timeout-rev-" + failFlag,
                        "node { timeout(time: 2, unit: 'SECONDS') { "
                        + "ansibleTowerProjectRevision(towerServer:'tower', project:'12', revision:'main', throwExceptionWhenFail:" + failFlag + ") }; "
                        + "echo 'DOWNSTREAM_RAN' }");
                    assertEquals(hudson.model.Result.ABORTED, revRun.getResult(), "projectRevision throwExceptionWhenFail=" + failFlag);
                    assertFalse(JenkinsRule.getLog(revRun).contains("DOWNSTREAM_RAN"));
                }
                assertEquals(2, jobCancels.get());
                assertEquals(2, syncCancels.get());
            } finally {
                releasePatch.countDown();
            }
        }
    }

    @Test void freestyleAbortPropagatesInterruptedExceptionAsAborted(JenkinsRule j) throws Exception {
        try(var f = new AdaptiveExecutionTest.Fixture(j)) {
            CountDownLatch polling = new CountDownLatch(1);
            AtomicBoolean canceled = new AtomicBoolean();
            f.server.createContext("/api/controller/v2/jobs/101/", e -> {
                if(e.getRequestURI().getPath().endsWith("cancel/")) {
                    if("GET".equals(e.getRequestMethod())) { respond(e, 200, "{\"can_cancel\":" + (!canceled.get()) + "}"); }
                    else { canceled.set(true); respond(e, 202, "{}"); }
                    return;
                }
                polling.countDown();
                respond(e, 200, "{\"id\":101,\"status\":\"running\",\"finished\":null,\"failed\":false}");
            });
            var project = j.createFreeStyleProject("freestyle-abort");
            project.getBuildersList().add(new org.jenkinsci.plugins.structs.describable.DescribableModel<>(AnsibleTower.class)
                .instantiate(java.util.Map.of("towerServer", "tower", "jobTemplate", "1", "importTowerLogs", "false")));
            var future = project.scheduleBuild2(0);
            var build = future.waitForStart();
            assertTrue(polling.await(10, TimeUnit.SECONDS));
            build.getExecutor().interrupt();
            var finished = future.get(20, TimeUnit.SECONDS);
            assertEquals(hudson.model.Result.ABORTED, finished.getResult());
            assertTrue(canceled.get());
        }
    }

    private static org.jenkinsci.plugins.workflow.job.WorkflowRun runPipeline(
            JenkinsRule j, String name, String script) throws Exception {
        var pipeline = j.createProject(org.jenkinsci.plugins.workflow.job.WorkflowJob.class, name);
        pipeline.setDefinition(new org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition(script, true));
        return pipeline.scheduleBuild2(0).get(30, TimeUnit.SECONDS);
    }

    private void checkCancellation(JenkinsRule j, boolean sync, boolean workflow, Phase phase) throws Exception {
        checkCancellation(j, sync, workflow, phase, 202, false);
    }

    private void checkCancellation(JenkinsRule j, boolean sync, boolean workflow, Phase phase,
            int cancelStatus, boolean slowCancel) throws Exception {
        try(var f = new AdaptiveExecutionTest.Fixture(j)) {
            if(slowCancel) {
                AnsibleTowerGlobalConfig.get().getTowerInstallationByName("tower").setTowerRequestTimeoutSeconds(1);
                AnsibleTowerGlobalConfig.get().save();
            }
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            AtomicInteger cancelPosts = new AtomicInteger(), statusReads = new AtomicInteger();
            AtomicReference<Thread> caller = new AtomicReference<>();
            String resource = sync ? "project_updates/88" : workflow ? "workflow_jobs/101" : "jobs/101";
            if(workflow) {
                f.server.createContext("/api/controller/v2/workflow_job_templates/1/", e -> {
                    boolean launch = e.getRequestURI().getPath().endsWith("launch/");
                    if(launch) { f.launches.incrementAndGet(); }
                    respond(e, launch ? 201 : 200, launch ? "{\"id\":101,\"type\":\"workflow_job\"}" : "{\"id\":1}");
                });
            }
            if(sync) {
                f.server.createContext("/api/controller/v2/projects/12/update/", e -> {
                    if(e.getRequestMethod().equals("GET")) { respond(e, 200, "{\"can_update\":true}"); }
                    else {
                        f.launches.incrementAndGet();
                        respond(e, 202, "{\"id\":88,\"url\":\"/api/controller/v2/project_updates/88/\","
                            + "\"related\":{\"cancel\":\"/api/controller/v2/project_updates/88/cancel/\"}}");
                    }
                });
            }
            f.server.createContext("/api/controller/v2/" + resource + "/", e -> {
                if(e.getRequestURI().getPath().endsWith("cancel/")) {
                    if(e.getRequestMethod().equals("POST")) {
                        cancelPosts.incrementAndGet();
                        if(slowCancel) {
                            try { release.await(10, TimeUnit.SECONDS); }
                            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                            finally { e.close(); }
                        } else { respond(e, cancelStatus, "{}"); }
                    }
                    else { respond(e, 200, "{\"can_cancel\":" + (cancelPosts.get() == 0) + "}"); }
                    return;
                }
                statusReads.incrementAndGet();
                entered.countDown();
                if(phase == Phase.STATUS_IO) {
                    try { release.await(10, TimeUnit.SECONDS); }
                    catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    finally { e.close(); }
                } else {
                    if(phase == Phase.RETRY_WAIT) { e.getResponseHeaders().set("Retry-After", "10"); }
                    respond(e, phase == Phase.RETRY_WAIT ? 503 : 200,
                        "{\"id\":" + (sync ? 88 : 101) + ",\"status\":\"running\",\"finished\":null,\"failed\":false}");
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
                            null, null, null, null, null, false, "false", false, new EnvVars(),
                            workflow ? "workflow" : "job", false, null, null, result, false);
                    assertFalse(success);
                    return Thread.currentThread().isInterrupted();
                } finally { Thread.interrupted(); }
            });
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                if(phase != Phase.STATUS_IO) { awaitSleep(caller.get()); }
                caller.get().interrupt();
                assertTrue(execution.get(5, TimeUnit.SECONDS), "Runner must restore the interrupt flag");
                assertEquals(1, cancelPosts.get(), "Cancel must be sent exactly once: " + result);
                assertEquals(1, f.launches.get());
                assertEquals(1, statusReads.get());
                assertEquals("UNKNOWN", result.getProperty("OPERATION_STATE"));
                assertEquals("INTERRUPTED", result.getProperty("ERROR_TYPE"));
                assertFalse(result.containsKey(sync ? "SYNC_RESULT" : "JOB_RESULT"));
                assertEquals(sync ? Long.valueOf(88) : "101", result.get(sync ? "SYNC_ID" : "JOB_ID"));
            } finally { release.countDown(); worker.shutdownNow(); }
        }
    }

    private static void awaitSleep(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime() < deadline) {
            for(StackTraceElement frame : thread.getStackTrace()) {
                if(frame.getClassName().equals("java.lang.Thread") && frame.getMethodName().startsWith("sleep")) { return; }
            }
            Thread.sleep(10);
        }
        fail("Runner did not reach polling/retry sleep");
    }

    private static void respond(com.sun.net.httpserver.HttpExchange e, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try { e.sendResponseHeaders(status, bytes.length); e.getResponseBody().write(bytes); }
        finally { e.close(); }
    }
}
