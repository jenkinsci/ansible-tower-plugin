package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;
import com.cloudbees.plugins.credentials.*;
import com.sun.net.httpserver.*;
import hudson.model.*;
import hudson.tasks.Builder;
import hudson.util.Secret;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.jenkinsci.plugins.ansible_tower.util.*;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.jenkinsci.plugins.structs.describable.DescribableModel;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class PerStepTimeoutTest {
    private static final List<Class<?>> TYPES = List.of(AnsibleTower.class, AnsibleTowerStep.class,
        AnsibleTowerProjectSyncFreestyle.class, AnsibleTowerProjectSyncStep.class,
        AnsibleTowerProjectRevisionFreestyle.class, AnsibleTowerProjectRevisionStep.class);

    @Test void allEntryPointsBindDefaultsAndRejectInvalidTimeouts(JenkinsRule j) throws Exception {
        for(Class<?> type : TYPES) {
            var values = arguments(type);
            Object defaults = new DescribableModel<>(type).instantiate(values);
            assertTimeouts(defaults, 10, 10, 30);
            values.put("connectTimeoutSeconds", 2); values.put("connectionPoolTimeoutSeconds", 3); values.put("readTimeoutSeconds", 4); values.put("requestTimeoutSeconds", 6);
            Object configured = new DescribableModel<>(type).instantiate(values);
            assertTimeouts(configured, 2, 3, 4);
            Object restored = j.jenkins.XSTREAM2.fromXML(j.jenkins.XSTREAM2.toXML(configured));
            assertTimeouts(restored, 2, 3, 4);
            assertEquals(Integer.valueOf(6), type.getMethod("getRequestTimeoutSeconds").invoke(restored));
            if(configured instanceof Builder) {
                var project = j.createFreeStyleProject(); project.getBuildersList().add((Builder) configured);
                project = j.configRoundtrip(project);
                assertTimeouts(project.getBuildersList().get(0), 2, 3, 4);
            }
            for(String field : List.of("connectTimeoutSeconds", "connectionPoolTimeoutSeconds", "readTimeoutSeconds", "requestTimeoutSeconds")) {
                for(Object invalid : new Object[] {-1, 0, TowerHttpTimeouts.MAX_SECONDS + 1,
                        1.5, 4294967297L, "1.5", true}) {
                    Map<String,Object> bad = new HashMap<>(values); bad.put(field, invalid);
                    assertThrows(IllegalArgumentException.class, () -> new DescribableModel<>(type).instantiate(bad));
                }
                Map<String,Object> nullable = arguments(type); nullable.put(field, null);
                assertTimeouts(new DescribableModel<>(type).instantiate(nullable), 10, 10, 30);
            }
        }
    }

    @Test void pipelineAndFreestylePassTimeoutsToEveryOperation(JenkinsRule j) throws Exception {
        try(Fixture fixture = new Fixture(j)) {
            WorkflowJob pipeline = j.createProject(WorkflowJob.class, "timeouts");
            pipeline.setDefinition(new CpsFlowDefinition("node {\n"
                + "def common=[towerServer:'tower',towerCredentialsId:'',connectTimeoutSeconds:2,connectionPoolTimeoutSeconds:2,readTimeoutSeconds:3]\n"
                + "ansibleTower(common + [jobTemplate:'12',jobType:'run',towerLogLevel:'false'])\n"
                + "ansibleTowerProjectSync(common + [project:'12',importTowerLogs:false])\n"
                + "ansibleTowerProjectRevision(common + [project:'12',revision:'main'])\n}", true));
            j.buildAndAssertSuccess(pipeline);
            var freestyle = j.createFreeStyleProject();
            for(Class<?> type : List.of(AnsibleTower.class, AnsibleTowerProjectSyncFreestyle.class, AnsibleTowerProjectRevisionFreestyle.class)) {
                var values = arguments(type); values.put("connectTimeoutSeconds", 2); values.put("connectionPoolTimeoutSeconds", 2); values.put("readTimeoutSeconds", 3);
                freestyle.getBuildersList().add((Builder) new DescribableModel<>(type).instantiate(values));
            }
            j.buildAndAssertSuccess(freestyle);
            assertEquals(2, fixture.launches.get()); assertEquals(2, fixture.syncs.get()); assertEquals(2, fixture.revisions.get());
        }
    }

    @Test void omittedTimeoutInheritsInstallationAndStepCanOverrideIt(JenkinsRule j) throws Exception {
        try(Fixture fixture = new Fixture(j)) {
            var defaults = j.createFreeStyleProject();
            defaults.getBuildersList().add((Builder) new DescribableModel<>(AnsibleTower.class).instantiate(arguments(AnsibleTower.class)));
            defaults = j.configRoundtrip(defaults);
            assertNull(defaults.getBuildersList().get(AnsibleTower.class).getReadTimeoutSeconds(),
                "Saving an older job must preserve installation inheritance");
            var failed = j.buildAndAssertStatus(Result.FAILURE, defaults);
            j.assertLogContains("outcome is unknown", failed);
            var override = j.createFreeStyleProject(); var values = arguments(AnsibleTower.class); values.put("readTimeoutSeconds", 3);
            override.getBuildersList().add((Builder) new DescribableModel<>(AnsibleTower.class).instantiate(values));
            j.buildAndAssertSuccess(override);
            assertEquals(2, fixture.launches.get(), "Each build must send exactly one launch POST");
        }
    }

    @Test void jobDslProjectOperationsAndNullPipelineLogFlagUseSafeDefaults(JenkinsRule j) throws Exception {
        try(Fixture fixture = new Fixture(j)) {
            var seed = j.createFreeStyleProject();
            var dsl = new javaposse.jobdsl.plugin.ExecuteDslScripts();
            dsl.setUseScriptText(true);
            dsl.setScriptText(
                "job('sync-defaults') { steps { ansibleTowerProjectSyncFreestyle { towerServer('tower'); project('12'); readTimeoutSeconds(3) } } }\n"
                + "job('revision-defaults') { steps { ansibleTowerProjectRevisionFreestyle { towerServer('tower'); project('12'); revision('main'); readTimeoutSeconds(3) } } }");
            seed.getBuildersList().add(dsl);
            j.buildAndAssertSuccess(seed);
            for(String name : List.of("sync-defaults", "revision-defaults")) {
                j.buildAndAssertSuccess(j.jenkins.getItemByFullName(name, FreeStyleProject.class));
            }
            WorkflowJob pipeline = j.createProject(WorkflowJob.class, "null-log-mode");
            pipeline.setDefinition(new CpsFlowDefinition("node { def result = ansibleTower(towerServer:'tower', "
                + "jobTemplate:'12', jobType:'run', importTowerLogs:null, readTimeoutSeconds:3); "
                + "assert result.JOB_RESULT == 'SUCCESS' }", true));
            j.buildAndAssertSuccess(pipeline);
            assertEquals(1, fixture.launches.get());
            assertEquals(1, fixture.syncs.get());
            assertEquals(1, fixture.revisions.get());
        }
    }

    private static Map<String,Object> arguments(Class<?> type) {
        Map<String,Object> values = new HashMap<>();
        values.put("towerServer", "tower"); values.put("towerCredentialsId", ""); values.put("verbose", false);
        if(type == AnsibleTower.class || type == AnsibleTowerStep.class) {
            values.put("jobTemplate", "12"); values.put("jobType", "run");
        } else { values.put("project", "12"); }
        if(type == AnsibleTowerProjectRevisionFreestyle.class || type == AnsibleTowerProjectRevisionStep.class) {
            values.put("revision", "main");
        } else {
            values.put("importTowerLogs", false); values.put("removeColor", false);
        }
        return values;
    }
    private static void assertTimeouts(Object step, int connect, int pool, int read) throws Exception {
        TowerHttpTimeouts values = (TowerHttpTimeouts) step.getClass().getMethod("getHttpTimeouts").invoke(step);
        assertEquals(connect, values.getConnectTimeoutSeconds()); assertEquals(pool, values.getConnectionPoolTimeoutSeconds()); assertEquals(read, values.getReadTimeoutSeconds());
    }
    private static final class Fixture implements AutoCloseable {
        final HttpServer server;
        final java.util.concurrent.ExecutorService executor = Executors.newCachedThreadPool();
        final AtomicInteger launches = new AtomicInteger(), syncs = new AtomicInteger(), revisions = new AtomicInteger();
        Fixture(JenkinsRule j) throws Exception {
            SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(CredentialsScope.GLOBAL, "token", "", Secret.fromString("token")));
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); server.setExecutor(executor);
            server.createContext("/api/v2/", e -> {
                String path = e.getRequestURI().getPath(); String body; int status = 200; boolean delayed = false;
                if(path.endsWith("ping/")) { body = "{\"version\":\"3.8.0\"}"; }
                else if(!"Bearer token".equals(e.getRequestHeaders().getFirst("Authorization"))) { status = 403; body = "{}"; }
                else if(path.endsWith("launch/")) { launches.incrementAndGet(); status = 201; body = "{\"id\":99}"; delayed = true; }
                else if(path.endsWith("update/")) {
                    if(e.getRequestMethod().equals("GET")) { body = "{\"can_update\":true}"; }
                    else { syncs.incrementAndGet(); status = 202; body = "{\"id\":98,\"url\":\"/api/v2/project_updates/98/\"}"; delayed = true; }
                } else if(e.getRequestMethod().equals("PATCH")) { revisions.incrementAndGet(); body = "{}"; delayed = true; }
                else if(path.contains("/jobs/")) { body = "{\"id\":99,\"finished\":\"2026-11-28\",\"failed\":false}"; }
                else if(path.contains("project_updates")) { body = "{\"id\":98,\"url\":\"/api/v2/project_updates/98/\",\"finished\":\"2026-11-28\",\"failed\":false}"; }
                else if(path.contains("/unified_job_templates/")) { body = "{\"count\":1,\"results\":[{\"id\":12,\"type\":\"job_template\"}]}"; }
                else { body = "{\"id\":12,\"related\":{\"update\":\"/api/v2/projects/12/update/\"}}"; }
                try {
                    if(delayed) { Thread.sleep(1400); }
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(status, bytes.length);
                    try(var out = e.getResponseBody()) { out.write(bytes); }
                } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch(IOException disconnected) { /* Expected when the client times out. */ }
                finally { e.close(); }
            }); server.start();
            TowerInstallation installation = new TowerInstallation("tower", "http://127.0.0.1:" + server.getAddress().getPort(), "token", false, false);
            installation.setTowerReadTimeoutSeconds(1);
            AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(installation)); AnsibleTowerGlobalConfig.get().save();
        }
        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
