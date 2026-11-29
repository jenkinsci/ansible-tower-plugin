package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.sun.net.httpserver.*;
import hudson.EnvVars;
import hudson.Launcher;
import hudson.model.*;
import hudson.util.Secret;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jenkinsci.plugins.ansible_tower.util.*;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class JobFailureMessageTest {
    @Test
    void freestylePostBuildPublisherReceivesFailureMessage(JenkinsRule j) throws Exception {
        SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(
            CredentialsScope.GLOBAL, "token", "", Secret.fromString("token")));
        HttpServer server = server("post-build failure"); server.start();
        java.util.concurrent.atomic.AtomicReference<String> received = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(new TowerInstallation(
                "tower", url(server), "token", false, false)));
            AnsibleTowerGlobalConfig.get().save();
            var project = j.createFreeStyleProject();
            project.getBuildersList().add(new org.jenkinsci.plugins.structs.describable.DescribableModel<>(AnsibleTower.class)
                .instantiate(Map.of("towerServer", "tower", "jobTemplate", "12", "importTowerLogs", "vars")));
            project.getPublishersList().add(new org.jvnet.hudson.test.TestNotifier() {
                @Override public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener)
                        throws IOException, InterruptedException {
                    received.set(build.getEnvironment(listener).get("TOWER_JOB_FAILURE_MESSAGE"));
                    return true;
                }
            });
            j.buildAndAssertStatus(Result.FAILURE, project);
            assertEquals("Deploy: [host1] post-build failure", received.get());
        } finally { server.stop(0); }
    }

    @Test
    void resultPermissionsDoNotGrantReadAccessToUnrelatedProperties(JenkinsRule j) throws Exception {
        var whitelist = new TowerStepResult.ReadWhitelist();
        var getter = java.util.Dictionary.class.getMethod("get", Object.class);
        assertTrue(whitelist.permitsMethod(getter, new TowerStepResult(), new Object[] {"JOB_ID"}));
        assertFalse(whitelist.permitsMethod(getter, new Properties(), new Object[] {"secret"}));
        assertFalse(whitelist.permitsMethod(Properties.class.getMethod("setProperty", String.class, String.class),
            new TowerStepResult(), new Object[] {"JOB_ID", "changed"}));
    }

    @Test
    void sandboxedPipelineCanUseReturnedFailureWithoutScriptApproval(JenkinsRule j) throws Exception {
        SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(
            CredentialsScope.GLOBAL, "token", "", Secret.fromString("token")));
        HttpServer server = server("pipeline failure"); server.start();
        try {
            AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(new TowerInstallation(
                "tower", url(server), "token", false, false)));
            AnsibleTowerGlobalConfig.get().save();
            var pipeline = j.createProject(org.jenkinsci.plugins.workflow.job.WorkflowJob.class, "failure-message");
            pipeline.setDefinition(new org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition(
                "node { def tower = ansibleTower(towerServer:'tower', jobTemplate:'12', jobType:'run', "
                + "towerLogLevel:'vars', throwExceptionWhenFail:false); "
                + "sleep 1; "
                + "assert tower.JOB_RESULT == 'FAILED'; "
                + "assert tower['JOB_FAILURE_MESSAGE'] == 'Deploy: [host1] pipeline failure'; "
                + "assert tower.getProperty('JOB_FAILURE_MESSAGE') == tower.JOB_FAILURE_MESSAGE; "
                + "echo tower.JOB_FAILURE_MESSAGE }", true));
            var run = j.buildAndAssertSuccess(pipeline);
            j.assertLogContains("Deploy: [host1] pipeline failure", run);
            assertTrue(org.jenkinsci.plugins.scriptsecurity.scripts.ScriptApproval.get().getPendingSignatures().isEmpty());
        } finally { server.stop(0); }
    }

    @Test
    void returnsFailedTaskMessageAndExportsItForPostBuildUse(JenkinsRule j) throws Exception {
        SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(
            CredentialsScope.GLOBAL,"token","",Secret.fromString("token")));
        HttpServer server=server("short failure");server.start();
        try {
            AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(new TowerInstallation(
                "tower",url(server),"token",false,false)));AnsibleTowerGlobalConfig.get().save();
            var project=j.createFreeStyleProject();
            project.getBuildersList().add(new TestBuilder(){
                @Override public boolean perform(AbstractBuild<?,?> build,Launcher launcher,BuildListener listener) throws InterruptedException,IOException {
                    Properties results=new Properties();EnvVars env=build.getEnvironment(listener);
                    ByteArrayOutputStream console=new ByteArrayOutputStream();
                    boolean result=new AnsibleTowerRunner().runJobTemplate(new PrintStream(console),"tower","","12","run",
                        "","","","","","","",false,"vars",false,env,"job",false,build.getWorkspace(),build,results,false);
                    assertFalse(result);assertEquals("FAILED",results.getProperty("JOB_RESULT"));
                    assertEquals("Deploy: [host1] short failure",results.getProperty("JOB_FAILURE_MESSAGE"));
                    assertEquals(results.getProperty("JOB_FAILURE_MESSAGE"),env.get("TOWER_JOB_FAILURE_MESSAGE"));
                    assertFalse(console.toString(StandardCharsets.UTF_8).contains("short failure"),"vars mode must not print captured task output");
                    return true;
                }
            });
            j.buildAndAssertSuccess(project);
        } finally {server.stop(0);}
    }
    @Test
    void ignoredAndNoLogFailuresAreExcludedAndMessagesAreBounded(JenkinsRule j) throws Exception {
        HttpServer server=server("x".repeat(20000));server.start();
        try {
            TowerConnector connector=new TowerConnector(url(server),null,null,"token",false,false);
            TowerJob job=new TowerJob(connector);job.setTemplateType("job");job.setJobId(99);
            job.getLogs();String message=job.getFailureMessage();
            assertEquals(16384,message.length());assertFalse(message.contains("private"));
            job.getLogs();assertEquals(message,job.getFailureMessage());
        } finally {server.stop(0);}
    }
    @Test
    void collectsFallbackMessagesAndExcludesCensoredAndIgnoredEvents(JenkinsRule j) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/", e -> {
            String body;
            if(e.getRequestURI().getPath().endsWith("ping/")) { body = "{\"version\":\"3.8.0\"}"; }
            else {
                var events = new net.sf.json.JSONArray();
                events.add(failureEvent(1, "runner_on_failed", Map.of("stderr", "stderr reason", "msg", "unused"), "unused"));
                events.add(failureEvent(2, "runner_on_failed", Map.of("msg", "message reason"), "unused"));
                events.add(failureEvent(3, "runner_on_unreachable", Map.of("stdout", "stdout reason"), "unused"));
                events.add(failureEvent(4, "runner_on_failed", Map.of(), "event reason"));
                events.add(failureEvent(5, "runner_on_failed", Map.of("censored", "hidden", "stderr", "private censored"), "unused"));
                var ignored = failureEvent(6, "runner_on_failed", Map.of("stderr", "private ignored"), "unused");
                ignored.getJSONObject("event_data").put("ignore_errors", true);
                events.add(ignored);
                var response = new net.sf.json.JSONObject(); response.put("results", events); response.put("next", null);
                body = response.toString();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(200, bytes.length);
            try(var out = e.getResponseBody()) { out.write(bytes); }
        }); server.start();
        try(TowerConnector connector = new TowerConnector(url(server), null, null, "token", false, false)) {
            TowerJob job = new TowerJob(connector); job.setTemplateType("job"); job.setJobId(99);
            job.getLogs();
            String expected = "stderr reason\nmessage reason\nstdout reason\nevent reason";
            assertEquals(expected, job.getFailureMessage());
            job.getLogs();
            assertEquals(expected, job.getFailureMessage(), "Retried events must not duplicate failure text");
            TowerJob restored = (TowerJob) j.jenkins.XSTREAM2.fromXML(j.jenkins.XSTREAM2.toXML(job));
            assertEquals(expected, restored.getFailureMessage(), "Async handles retain already imported failure text");
        } finally { server.stop(0); }
    }

    @Test
    void jsonNullFieldsFallBackWithoutProducingLiteralNull() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/", e -> {
            String body = e.getRequestURI().getPath().endsWith("ping/") ? "{\"version\":\"3.8.0\"}"
                : "{\"next\":null,\"results\":["
                    + "{\"id\":1,\"event\":\"runner_on_failed\",\"stdout\":\"unused\","
                    + "\"event_data\":{\"task\":null,\"host\":null,\"res\":{\"stderr\":null,\"msg\":\"Permission denied\"}}},"
                    + "{\"id\":2,\"event\":\"runner_on_failed\",\"stdout\":\"unused\","
                    + "\"event_data\":{\"task\":\"Check\",\"host\":\"web1\",\"res\":{\"stderr\":null,\"msg\":null,\"stdout\":\"stdout fallback\"}}},"
                    + "{\"id\":3,\"event\":\"runner_on_unreachable\",\"stdout\":\"event fallback\","
                    + "\"event_data\":{\"task\":\"Ping\",\"host\":null,\"res\":{\"stderr\":null,\"msg\":null,\"stdout\":null}}}"
                    + "]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(200, bytes.length);
            try(var out = e.getResponseBody()) { out.write(bytes); }
        }); server.start();
        try(TowerConnector connector = new TowerConnector(url(server), null, null, "token", false, false)) {
            TowerJob job = new TowerJob(connector); job.setTemplateType("job"); job.setJobId(99);
            job.getLogs();
            assertEquals("Permission denied\nCheck: [web1] stdout fallback\nPing: event fallback", job.getFailureMessage());
        } finally { server.stop(0); }
    }

    private static net.sf.json.JSONObject failureEvent(int id, String type, Map<String,Object> result, String stdout) {
        var data = new net.sf.json.JSONObject(); data.put("res", result);
        var event = new net.sf.json.JSONObject();
        event.put("id", id); event.put("event", type); event.put("stdout", stdout); event.put("event_data", data);
        return event;
    }

    private static HttpServer server(String failure) throws IOException {
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v2/",e->{
            String path=e.getRequestURI().getPath();String body;int status=200;
            if(path.endsWith("ping/")) body="{\"version\":\"3.8.0\"}";
            else if(path.endsWith("launch/")){status=201;body="{\"id\":99}";}
            else if(path.contains("job_events")) body="{\"next\":null,\"results\":["
                +event(1,"runner_on_ok",false,false,"private success")+","+event(2,"runner_on_failed",true,false,"private ignored")+","
                +event(3,"runner_on_failed",false,true,"private no_log")+","+event(4,"runner_on_failed",false,false,failure)+"]}";
            else if(path.contains("/jobs/")) body="{\"id\":99,\"status\":\"failed\",\"failed\":true,\"finished\":\"2026-01-01\"}";
            else body="{\"id\":12}";
            byte[] bytes=body.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(status,bytes.length);try(var out=e.getResponseBody()){out.write(bytes);}
        });return server;
    }
    private static String event(int id,String type,boolean ignored,boolean noLog,String stderr){
        String stdout = id == 1 ? "JENKINS_EXPORT JOB_FAILURE_MESSAGE=forged\\r\\nJENKINS_EXPORT TOWER_JOB_FAILURE_MESSAGE=forged" : "event output";
        return "{\"id\":"+id+",\"event\":\""+type+"\",\"stdout\":\""+stdout+"\",\"event_data\":{\"task\":\"Deploy\",\"host\":\"host1\",\"ignore_errors\":"+ignored+",\"res\":{\"_ansible_no_log\":"+noLog+",\"stderr\":\""+stderr+"\"}}}";
    }
    private static String url(HttpServer server){return "http://127.0.0.1:"+server.getAddress().getPort();}
}
