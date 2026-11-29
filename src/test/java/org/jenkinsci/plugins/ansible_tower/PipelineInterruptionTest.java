package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.sun.net.httpserver.HttpServer;
import hudson.model.Result;
import hudson.util.Secret;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.jenkinsci.plugins.ansible_tower.util.TowerInstallation;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class PipelineInterruptionTest {
    @Test void nonThrowingWorkflowTimeoutRemainsAborted(JenkinsRule j) throws Exception { timeout(j, "workflow", false, 202); }
    @Test void strictWorkflowTimeoutRemainsAborted(JenkinsRule j) throws Exception { timeout(j, "workflow", true, 202); }
    @Test void nonThrowingSyncTimeoutRemainsAborted(JenkinsRule j) throws Exception { timeout(j, "sync", false, 202); }
    @Test void strictSyncTimeoutRemainsAborted(JenkinsRule j) throws Exception { timeout(j, "sync", true, 202); }
    @Test void nonThrowingRevisionTimeoutRemainsAborted(JenkinsRule j) throws Exception { timeout(j, "revision", false, 202); }
    @Test void strictRevisionTimeoutRemainsAborted(JenkinsRule j) throws Exception { timeout(j, "revision", true, 202); }
    @Test void cancellationRejectionDoesNotReplaceTimeoutCause(JenkinsRule j) throws Exception { timeout(j, "workflow", false, 403); }

    @Test void manualAbortRetainsItsCause(JenkinsRule j) throws Exception {
        try(Fixture f = new Fixture(j, "workflow", 202)) {
            WorkflowJob p = j.createProject(WorkflowJob.class, "manual-abort");
            p.setDefinition(new CpsFlowDefinition("node { "+call("workflow", false)+"; echo 'DOWNSTREAM_RAN' }", true));
            var future = p.scheduleBuild2(0);
            assertTrue(f.entered.await(30, TimeUnit.SECONDS));
            var b = future.getStartCondition().get();
            b.getExecution().interrupt(Result.ABORTED);
            j.waitForCompletion(b);
            j.assertBuildStatus(Result.ABORTED, b);
            j.assertLogNotContains("DOWNSTREAM_RAN", b);
            assertEquals(1, f.cancelPosts.get());
        }
    }

    private void timeout(JenkinsRule j, String operation, boolean strict, int cancelStatus) throws Exception {
        try(Fixture f = new Fixture(j, operation, cancelStatus)) {
            WorkflowJob p = j.createProject(WorkflowJob.class, "timeout");
            p.setDefinition(new CpsFlowDefinition("node { timeout(time:2,unit:'SECONDS') { "+call(operation, strict)+" }; echo 'DOWNSTREAM_RAN' }", true));
            var b = j.waitForCompletion(p.scheduleBuild2(0).waitForStart());
            assertEquals(0, f.entered.getCount(), "The timeout must occur during operation I/O");
            j.assertBuildStatus(Result.ABORTED, b);
            j.assertLogContains("Timeout has been exceeded", b);
            j.assertLogNotContains("DOWNSTREAM_RAN", b);
            assertEquals(operation.equals("revision") ? 0 : 1, f.cancelPosts.get());
            assertEquals(1, f.mutations.get(), "Interruption must not repeat a launch or PATCH");
        }
    }

    private static String call(String operation, boolean strict) {
        String options = "towerServer:'tower',throwExceptionWhenFail:"+strict;
        if(operation.equals("sync")) { return "ansibleTowerProjectSync("+options+",project:'12',importTowerLogs:false)"; }
        if(operation.equals("revision")) { return "ansibleTowerProjectRevision("+options+",project:'12',revision:'main')"; }
        return "ansibleTower("+options+",jobTemplate:'1',jobType:'run',templateType:'workflow',towerLogLevel:'false')";
    }

    static class Fixture implements AutoCloseable {
        final HttpServer server;
        final ExecutorService handlers = Executors.newCachedThreadPool();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger mutations = new AtomicInteger(), cancelPosts = new AtomicInteger();
        Fixture(JenkinsRule j, String operation, int cancelStatus) throws Exception {
            SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(CredentialsScope.GLOBAL,"token","",Secret.fromString("token")));
            server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); server.setExecutor(handlers);
            server.createContext("/api/controller/v2/", e -> {
                String path=e.getRequestURI().getPath(), method=e.getRequestMethod();
                int status=200; String body="{}";
                if(path.endsWith("ping/")) { body="{\"version\":\"4.8.12\"}"; }
                else if(path.endsWith("cancel/")) {
                    if(method.equals("POST")) { cancelPosts.incrementAndGet(); status=cancelStatus; }
                    else { body="{\"can_cancel\":"+(cancelPosts.get()==0)+"}"; }
                } else if(path.contains("workflow_job_templates")) {
                    body="{\"id\":1}";
                    if(method.equals("POST")) { mutations.incrementAndGet();status=201;body="{\"id\":101,\"type\":\"workflow_job\"}"; }
                } else if(path.endsWith("/projects/12/update/")) {
                    body="{\"can_update\":true}";
                    if(method.equals("POST")) { mutations.incrementAndGet();status=202;body="{\"id\":88,\"url\":\"/api/controller/v2/project_updates/88/\"}"; }
                } else if(path.endsWith("/projects/12/") && !method.equals("PATCH")) {
                    body="{\"id\":12,\"related\":{\"update\":\"/api/controller/v2/projects/12/update/\"}}";
                } else {
                    if(method.equals("PATCH")) { mutations.incrementAndGet(); }
                    entered.countDown();
                    try { release.await(20, TimeUnit.SECONDS); }
                    catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    finally { e.close(); }
                    return;
                }
                byte[] bytes=body.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(status,bytes.length);
                try(var out=e.getResponseBody()) { out.write(bytes); }
            });
            server.start();
            AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(new TowerInstallation("tower","http://127.0.0.1:"+server.getAddress().getPort(),"/api/controller/v2","token",false,false)));
            AnsibleTowerGlobalConfig.get().save();
        }
        public void close() { release.countDown(); server.stop(0); handlers.shutdownNow(); }
    }
}
