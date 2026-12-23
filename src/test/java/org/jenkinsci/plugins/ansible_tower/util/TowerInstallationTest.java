package org.jenkinsci.plugins.ansible_tower.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.sun.net.httpserver.HttpServer;
import hudson.model.User;
import hudson.security.ACL;
import hudson.util.FormValidation;
import hudson.util.Secret;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.ansible_tower.AnsibleTowerGlobalConfig;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.kohsuke.stapler.verb.POST;
import org.springframework.security.access.AccessDeniedException;

@WithJenkins
class TowerInstallationTest {
    @Test
    void timeoutSurvivesSystemConfigurationRoundTripAndLegacyXml(JenkinsRule jenkins) throws Exception {
        TowerInstallation installation = new TowerInstallation("tower", "https://tower.example.com", "", false, false);
        assertThat(installation.getTowerReadTimeoutSeconds(), is(30));
        String legacyXml = Jenkins.XSTREAM2.toXML(installation);
        TowerInstallation legacy = (TowerInstallation) Jenkins.XSTREAM2.fromXML(legacyXml);
        assertThat(legacy.getTowerReadTimeoutSeconds(), is(30));

        installation.setTowerReadTimeoutSeconds(120);
        AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(installation));
        jenkins.configRoundtrip();
        TowerInstallation restored = AnsibleTowerGlobalConfig.get().getTowerInstallationByName("tower");
        assertThat(restored.getTowerReadTimeoutSeconds(), is(120));
        AnsibleTowerGlobalConfig.get().load();
        assertThat(AnsibleTowerGlobalConfig.get().getTowerInstallationByName("tower").getTowerReadTimeoutSeconds(), is(120));
    }

    @Test
    void readTimeoutValidationRequiresPostAndAdminister(JenkinsRule jenkins) throws Exception {
        var descriptor = new TowerInstallation.TowerInstallationDescriptor();
        var check = descriptor.getClass().getMethod("doCheckTowerReadTimeoutSeconds", String.class);
        assertThat(check.isAnnotationPresent(POST.class), is(true));

        jenkins.jenkins.setSecurityRealm(jenkins.createDummySecurityRealm());
        jenkins.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
            .grant(Jenkins.READ).everywhere().to("reader"));
        try(var ignored = ACL.as2(User.getById("reader", true).impersonate2())) {
            assertThrows(AccessDeniedException.class, () -> descriptor.doCheckTowerReadTimeoutSeconds("120"));
        }
    }

    @Test
    void invalidTimeoutsAreRejectedAndBlankConnectionTestUsesDefault(JenkinsRule jenkins) {
        TowerInstallation installation = new TowerInstallation("tower", "https://tower.example.com", "", false, false);
        TowerInstallation.TowerInstallationDescriptor descriptor =
            (TowerInstallation.TowerInstallationDescriptor) installation.getDescriptor();
        for(int invalid : new int[] {-1, 0, 2147484}) {
            assertThrows(IllegalArgumentException.class, () -> installation.setTowerReadTimeoutSeconds(invalid));
            assertThat(descriptor.doCheckTowerReadTimeoutSeconds(Integer.toString(invalid)).kind,
                is(FormValidation.Kind.ERROR));
        }
        assertThat(descriptor.doCheckTowerReadTimeoutSeconds("1.5").kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckTowerReadTimeoutSeconds("").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckTowerReadTimeoutSeconds("120").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doTestTowerConnection("https://unused.invalid", "/api/v2", "", "0", false).kind,
            is(FormValidation.Kind.ERROR));
    }

    @Test
    void testConnectionAndBuildConnectorUseInstallationTimeout(JenkinsRule jenkins) throws Exception {
        SystemCredentialsProvider.getInstance().getCredentials().add(
            new StringCredentialsImpl(CredentialsScope.GLOBAL, "token", "", Secret.fromString("test-token")));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/api/v2/ping/", exchange -> {
            byte[] body = "{\"version\":\"3.8.0\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try(var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.createContext("/api/v2/jobs/", exchange -> {
            try {
                Thread.sleep(1500);
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try(var output = exchange.getResponseBody()) { output.write(body); }
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            TowerInstallation installation = new TowerInstallation("tower", url, "token", false, false);
            TowerInstallation.TowerInstallationDescriptor descriptor =
                (TowerInstallation.TowerInstallationDescriptor) installation.getDescriptor();
            assertThat(descriptor.doTestTowerConnection(url, "/api/v2", "token", "1", "1", false).kind,
                is(FormValidation.Kind.ERROR));
            assertThat(descriptor.doTestTowerConnection(url, "/api/v2", "token", "3", false).kind,
                is(FormValidation.Kind.OK));
            installation.setTowerReadTimeoutSeconds(1);
            installation.setTowerRequestTimeoutSeconds(1);
            assertThrows(org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException.class,
                () -> installation.getTowerConnector().testConnection());
            installation.setTowerReadTimeoutSeconds(3);
            installation.setTowerRequestTimeoutSeconds(3);
            installation.getTowerConnector().testConnection();
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
