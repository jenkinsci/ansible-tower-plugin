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
        return "{\"id\":"+id+",\"event\":\""+type+"\",\"stdout\":\"event output\",\"event_data\":{\"task\":\"Deploy\",\"host\":\"host1\",\"ignore_errors\":"+ignored+",\"res\":{\"_ansible_no_log\":"+noLog+",\"stderr\":\""+stderr+"\"}}}";
    }
    private static String url(HttpServer server){return "http://127.0.0.1:"+server.getAddress().getPort();}
}
