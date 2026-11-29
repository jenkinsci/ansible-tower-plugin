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
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.sf.json.JSONObject;
import org.jenkinsci.plugins.ansible_tower.util.TowerInstallation;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class WorkflowLaunchPolicyTest {
    @Test
    void sendsVariablesWithoutChangingWorkflowPolicyAndReportsOnlyIgnoredFieldNames(JenkinsRule j) throws Exception {
        AtomicReference<JSONObject> payload = new AtomicReference<>();
        AtomicInteger patches = new AtomicInteger();
        SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(
            CredentialsScope.GLOBAL, "token", "", Secret.fromString("token")));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v2/", e -> {
            String path = e.getRequestURI().getPath();
            if(e.getRequestMethod().equals("PATCH")) { patches.incrementAndGet(); }
            int status = 200;
            String body;
            if(path.endsWith("ping/")) { body = "{\"version\":\"3.3.0\"}"; }
            else if(path.endsWith("launch/")) {
                payload.set(JSONObject.fromObject(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                status = 201;
                body = "{\"id\":99,\"type\":\"workflow_job\",\"ignored_fields\":{\"extra_vars\":\"private-value\"}}";
            } else { body = "{\"id\":12,\"ask_variables_on_launch\":false}"; }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(status, bytes.length);
            try(var output = e.getResponseBody()) { output.write(bytes); }
        }); server.start();
        try {
            AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(new TowerInstallation("tower",
                "http://127.0.0.1:" + server.getAddress().getPort(), "token", false, false)));
            AnsibleTowerGlobalConfig.get().save();
            ByteArrayOutputStream console = new ByteArrayOutputStream();
            assertTrue(new AnsibleTowerRunner().runJobTemplate(new PrintStream(console), "tower", "", "12", "run",
                "color: private-value", "", "", "", "", "", "", false, "false", false,
                new EnvVars(), "workflow", false, null, null, new Properties(), true));
            assertEquals("color: private-value", payload.get().getString("extra_vars"));
            assertEquals(0, patches.get());
            String text = console.toString(StandardCharsets.UTF_8);
            assertTrue(text.contains("Controller ignored launch fields: extra_vars"));
            assertFalse(text.contains("private-value"));
        } finally { server.stop(0); }
    }
}
