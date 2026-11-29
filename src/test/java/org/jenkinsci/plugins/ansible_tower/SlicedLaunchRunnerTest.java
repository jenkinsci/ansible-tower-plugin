package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.sun.net.httpserver.HttpServer;
import hudson.EnvVars;
import hudson.util.Secret;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.jenkinsci.plugins.ansible_tower.util.*;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class SlicedLaunchRunnerTest {
    @Test
    void runnerUsesLaunchedWorkflowTypeForAsyncHandleUrlAndChildOutput(JenkinsRule j) throws Exception {
        SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(CredentialsScope.GLOBAL,"token","",Secret.fromString("token")));
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v2/",e->{
            String path=e.getRequestURI().getPath();String body;int status=200;
            if(path.endsWith("/ping/")) body="{\"version\":\"3.8.0\"}";
            else if(path.endsWith("/launch/")){status=201;body="{\"id\":42,\"type\":\"workflow_job\"}";}
            else if(path.contains("/workflow_nodes/")) body="{\"next\":null,\"results\":[{\"id\":1,\"summary_fields\":{\"job\":{\"id\":43,\"type\":\"job\",\"name\":\"slice\",\"status\":\"successful\"}}}]}";
            else if(path.contains("/job_events/")) body="{\"next\":null,\"results\":[{\"id\":1,\"stdout\":\"slice output\"}]}";
            else body="{\"id\":12}";
            byte[] bytes=body.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(status,bytes.length);try(var out=e.getResponseBody()){out.write(bytes);}
        });server.start();
        try {
            AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(new TowerInstallation("tower","http://127.0.0.1:"+server.getAddress().getPort(),"token",false,false)));
            AnsibleTowerGlobalConfig.get().save();Properties results=new Properties();
            assertTrue(new AnsibleTowerRunner().runJobTemplate(new PrintStream(new ByteArrayOutputStream()),"tower","","12","run",
                "","","","","","","",false,"true",false,new EnvVars(),"job",false,null,null,results,true));
            assertTrue(results.getProperty("JOB_URL").endsWith("/#/jobs/workflow/42"));
            TowerJob job=(TowerJob)results.get("job");assertEquals("workflow",job.getTemplateType());
            assertTrue(job.getLogs().toString().contains("slice output"));
        } finally {server.stop(0);}
    }
}
