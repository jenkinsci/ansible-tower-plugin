package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import hudson.util.FormValidation;
import hudson.util.Secret;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import org.jenkinsci.plugins.ansible_tower.AnsibleTowerGlobalConfig;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class TowerTlsVerificationTest {
    private static Path certs;

    @BeforeAll static void certificates() throws Exception {
        certs = Files.createTempDirectory("tower-tls-fixture-");
        keytool("-genkeypair", "-alias", "ca", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=Tower Test CA", "-ext", "bc=ca:true", "-validity", "30", "-keystore", file("ca.p12"));
        keytool("-exportcert", "-alias", "ca", "-keystore", file("ca.p12"), "-rfc", "-file", file("ca.pem"));
        keytool("-importcert", "-alias", "ca", "-keystore", file("trust.p12"), "-file", file("ca.pem"));
        certificate("mismatch", "dns:legacy.example.invalid", false);
        certificate("matching", "ip:127.0.0.1", false);
        certificate("expired", "ip:127.0.0.1", true);
        certificate("dns", "dns:localhost", false);
        keytool("-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "2", "-keystore", file("selfsigned.p12"));
    }

    @Test void explicitOptInWorksWithoutWeakeningOtherClients(JenkinsRule j) throws Exception {
        addToken();
        try(Fixture f = new Fixture("mismatch")) {
            SSLContext context = SSLContext.getDefault();
            var verifier = HttpsURLConnection.getDefaultHostnameVerifier();
            var sockets = HttpsURLConnection.getDefaultSSLSocketFactory();
            TowerInstallation insecure = f.installation(true);
            java.io.ByteArrayOutputStream console = new java.io.ByteArrayOutputStream();
            try(TowerConnector c = insecure.getTowerConnector()) {
                c.setConsole(new PrintStream(console));
                c.testConnection();
            }
            assertTrue(console.toString(StandardCharsets.UTF_8).contains("Force Trust Cert is enabled"));
            assertFalse(console.toString(StandardCharsets.UTF_8).contains("test-token"));
            try(TowerConnector strict = f.installation().getTowerConnector()) {
                assertThrows(AnsibleTowerException.class, strict::testConnection);
            }
            assertSame(context, SSLContext.getDefault());
            assertSame(verifier, HttpsURLConnection.getDefaultHostnameVerifier());
            assertSame(sockets, HttpsURLConnection.getDefaultSSLSocketFactory());
            var unrelated = (HttpsURLConnection) new java.net.URL(f.url()+"/api/v2/ping/").openConnection();
            unrelated.setConnectTimeout(2000); unrelated.setReadTimeout(2000);
            try { assertThrows(SSLException.class, unrelated::getInputStream); }
            finally { unrelated.disconnect(); }
        }
    }

    @Test void savedFlagAndOriginalJavaApisRestoreTheirOriginalBehavior(JenkinsRule j) throws Exception {
        addToken();
        try(Fixture f = new Fixture("mismatch")) {
            TowerInstallation old = f.installation(true);
            String xml = j.jenkins.XSTREAM2.toXML(old);
            assertTrue(xml.contains("<towerTrustCert>true</towerTrustCert>"));
            TowerInstallation restored = (TowerInstallation) j.jenkins.XSTREAM2.fromXML(xml);
            assertTrue(restored.getTowerTrustCert());
            try(TowerConnector c = restored.getTowerConnector()) { c.testConnection(); }
            String withoutFlag = xml.replace("<towerTrustCert>true</towerTrustCert>", "");
            TowerInstallation defaults = (TowerInstallation) j.jenkins.XSTREAM2.fromXML(withoutFlag);
            assertFalse(defaults.getTowerTrustCert());
            try(TowerConnector c = defaults.getTowerConnector()) {
                assertThrows(AnsibleTowerException.class, c::testConnection);
            }
            try(TowerConnector c = new TowerConnector(f.url(), null, null, "test-token", true, false)) {
                c.testConnection();
                c.setTrustAllCerts(false);
                assertThrows(AnsibleTowerException.class, c::testConnection);
                c.setTrustAllCerts(true);
                c.testConnection();
            }
            try(TowerConnector c = TowerInstallation.getTowerConnectorStatic(f.url(), "token", true, false, null)) {
                c.testConnection();
            }
            var descriptor = (TowerInstallation.TowerInstallationDescriptor) old.getDescriptor();
            assertEquals(FormValidation.Kind.WARNING, descriptor.doTestTowerConnection(f.url(), "/api/v2", "token", true, false).kind);
        }
    }

    @Test void dnsEndpointsAcceptUntrustedCaAndSelfSignedCertificatesOnlyWhenEnabled(JenkinsRule j) throws Exception {
        addToken();
        for(String certificate : List.of("dns", "selfsigned")) {
            try(Fixture f = new Fixture(certificate, "localhost"); TowerConnector strict = f.installation().getTowerConnector()) {
                assertThrows(AnsibleTowerException.class, strict::testConnection, certificate);
                try(TowerConnector insecure = f.installation(true).getTowerConnector()) { insecure.testConnection(); }
            }
        }
    }

    @Test void strictTlsAcceptsTrustedDnsAndIpWhileOptInAlsoAllowsWrongHostnameAndExpiry(JenkinsRule j) throws Exception {
        addToken();
        Properties previous = new Properties();
        for(String key : List.of("javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType")) {
            if(System.getProperty(key) != null) { previous.setProperty(key, System.getProperty(key)); }
        }
        System.setProperty("javax.net.ssl.trustStore", file("trust.p12"));
        System.setProperty("javax.net.ssl.trustStorePassword", "changeit");
        System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
        try {
            try(Fixture f = new Fixture("matching"); TowerConnector c = f.installation().getTowerConnector()) { c.testConnection(); }
            try(Fixture f = new Fixture("dns", "localhost"); TowerConnector c = f.installation().getTowerConnector()) { c.testConnection(); }
            for(String certificate : List.of("mismatch", "expired")) {
                try(Fixture f = new Fixture(certificate); TowerConnector c = f.installation().getTowerConnector()) {
                    assertThrows(AnsibleTowerException.class, c::testConnection, certificate);
                    try(TowerConnector insecure = f.installation(true).getTowerConnector()) { insecure.testConnection(); }
                }
            }
        } finally {
            for(String key : List.of("javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType")) {
                if(previous.containsKey(key)) { System.setProperty(key, previous.getProperty(key)); }
                else { System.clearProperty(key); }
            }
        }
    }

    @Test void checkboxRoundTripAndUnsavedTestConnectionUseSamePolicy(JenkinsRule j) throws Exception {
        addToken();
        try(Fixture f = new Fixture("mismatch")) {
            TowerInstallation i = f.installation(true);
            AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(i));AnsibleTowerGlobalConfig.get().save();
            j.configRoundtrip();AnsibleTowerGlobalConfig.get().load();
            var restored = AnsibleTowerGlobalConfig.get().getTowerInstallationByName("tower");
            assertTrue(restored.getTowerTrustCert());
            try(TowerConnector c = restored.getTowerConnector(new TowerHttpTimeouts(null, null, 2, 3))) { c.testConnection(); }
            var descriptor = (TowerInstallation.TowerInstallationDescriptor) i.getDescriptor();
            assertEquals(FormValidation.Kind.WARNING, descriptor.doTestTowerConnection(f.url(), "/api/v2", "token", "2", "3", false, true).kind);
            assertEquals(FormValidation.Kind.ERROR, descriptor.doTestTowerConnection(f.url(), "/api/v2", "token", "2", "3", false, false).kind);
        }
    }

    @Test void nonAdminCannotUseTestConnectionToBypassTls(JenkinsRule j) throws Exception {
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new org.jvnet.hudson.test.MockAuthorizationStrategy().grant(jenkins.model.Jenkins.READ).everywhere().to("reader"));
        var descriptor = new TowerInstallation.TowerInstallationDescriptor();
        try(var ignored = hudson.security.ACL.as2(hudson.model.User.getById("reader", true).impersonate2())) {
            assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> descriptor.doTestTowerConnection("https://unused.invalid", "/api/v2", "", "2", "3", false, true));
        }
    }

    @Test void authenticationLaunchPollingCancelAndCleanupShareInstallationPolicy(JenkinsRule j) throws Exception {
        SystemCredentialsProvider.getInstance().getCredentials().add(new UsernamePasswordCredentialsImpl(CredentialsScope.GLOBAL,"login","","test-user","test-password"));
        try(Fixture f = new Fixture("mismatch")) {
            TowerInstallation i = new TowerInstallation("tower", f.url(), "login", true, false);
            TowerConnector restored;
            try(TowerConnector c = i.getTowerConnector()) {
                TowerJob job = c.launchTemplate(1, null, null, null, null, "run", null, null, null, "job");
                assertFalse(job.isComplete());
                assertTrue(job.getLogs().toString().contains("fixture output"));
                restored = (TowerConnector) j.jenkins.XSTREAM2.fromXML(j.jenkins.XSTREAM2.toXML(c));
                job.cancelJob();
            }
            assertEquals(1, f.launches.get(), "launch POST");
            assertEquals(1, f.cancels.get(), "cancel POST");
            assertEquals(1, f.tokens.get(), "OAuth token POST");
            assertEquals(1, f.deletes.get(), "OAuth token DELETE");
            try(restored) { restored.getVersion(); } // TLS policy survives serialization; credential restoration is outside scope.
        }
    }

    @Test void aapGatewayAuthenticationAndControllerRequestsUseTheSameSavedFlag(JenkinsRule j) throws Exception {
        SystemCredentialsProvider.getInstance().getCredentials().add(new UsernamePasswordCredentialsImpl(CredentialsScope.GLOBAL,"login","","test-user","test-password"));
        try(Fixture f = new Fixture("selfsigned", "localhost", TowerConnector.API_BASE_PATH_AAP_CONTROLLER)) {
            TowerInstallation strict = new TowerInstallation("tower", f.url(), TowerConnector.API_BASE_PATH_AAP_CONTROLLER, "login", false, false);
            try(TowerConnector c = strict.getTowerConnector()) { assertThrows(AnsibleTowerException.class, c::testConnection); }
            TowerInstallation insecure = new TowerInstallation("tower", f.url(), TowerConnector.API_BASE_PATH_AAP_CONTROLLER, "login", true, false);
            try(TowerConnector c = insecure.getTowerConnector()) {
                TowerJob job = c.launchTemplate(1, null, null, null, null, "run", null, null, null, "job");
                assertFalse(job.isComplete());
                assertTrue(job.getLogs().toString().contains("fixture output"));
                job.cancelJob();
            }
            assertEquals(1, f.tokens.get(), "Gateway OAuth token POST");
            assertEquals(1, f.deletes.get(), "Gateway OAuth token DELETE");
            assertEquals(1, f.launches.get(), "Controller launch POST");
            assertEquals(1, f.cancels.get(), "Controller cancel POST");
        }
    }

    private static void addToken() {
        SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(CredentialsScope.GLOBAL,"token","",Secret.fromString("test-token")));
    }
    private static String file(String name) { return certs.resolve(name).toString(); }
    private static void certificate(String name, String san, boolean expired) throws Exception {
        keytool("-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=legacy.example.invalid", "-keystore", file(name+".p12"));
        keytool("-certreq", "-alias", "server", "-keystore", file(name+".p12"), "-file", file(name+".csr"));
        List<String> args = new ArrayList<>(List.of("-gencert", "-alias", "ca", "-keystore", file("ca.p12"), "-infile", file(name+".csr"), "-outfile", file(name+".pem"), "-rfc", "-validity", "2", "-ext", "SAN="+san, "-ext", "EKU=serverAuth"));
        if(expired) { args.addAll(List.of("-startdate", "-3d")); }
        keytool(args.toArray(new String[0]));
        keytool("-importcert", "-alias", "ca", "-keystore", file(name+".p12"), "-file", file("ca.pem"));
        keytool("-importcert", "-alias", "server", "-keystore", file(name+".p12"), "-file", file(name+".pem"));
    }
    private static void keytool(String... options) throws Exception {
        List<String> args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
        args.addAll(List.of(options));args.addAll(List.of("-storepass", "changeit", "-noprompt"));
        Process p = new ProcessBuilder(args).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), output);
    }

    private static class Fixture implements AutoCloseable {
        final HttpsServer server;
        final String hostname;
        final ExecutorService handlers = Executors.newCachedThreadPool();
        final AtomicInteger launches = new AtomicInteger(), cancels = new AtomicInteger(), tokens = new AtomicInteger(), deletes = new AtomicInteger();
        Fixture(String certificate) throws Exception { this(certificate, "127.0.0.1"); }
        Fixture(String certificate, String hostname) throws Exception {
            this(certificate, hostname, TowerConnector.API_BASE_PATH_LEGACY);
        }
        Fixture(String certificate, String hostname, String apiBasePath) throws Exception {
            this.hostname = hostname;
            String tokenEndpoint = TowerConnector.API_BASE_PATH_AAP_CONTROLLER.equals(apiBasePath)
                ? TowerConnector.API_GATEWAY_TOKEN_ENDPOINT : apiBasePath+"/tokens/";
            KeyStore keys = KeyStore.getInstance("PKCS12");
            try(var in = Files.newInputStream(Path.of(file(certificate+".p12")))) { keys.load(in, "changeit".toCharArray()); }
            KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(keys, "changeit".toCharArray());
            SSLContext tls = SSLContext.getInstance("TLS");tls.init(km.getKeyManagers(), null, null);
            server = HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setHttpsConfigurator(new HttpsConfigurator(tls));server.setExecutor(handlers);
            server.createContext("/api/o/", e -> { e.sendResponseHeaders(200, -1);e.close(); });
            server.createContext("/api/", e -> {
                String path = e.getRequestURI().getPath(), method = e.getRequestMethod(), body="{}";int status=200;
                if(path.equals(apiBasePath+"/ping/")) { body="{\"version\":\""+(TowerConnector.API_BASE_PATH_AAP_CONTROLLER.equals(apiBasePath) ? "4.8.12" : "3.8.0")+"\"}"; }
                else if(path.equals(tokenEndpoint)) { tokens.incrementAndGet();status=201;body="{\"id\":71,\"token\":\"test-token\"}"; }
                else if(method.equals("DELETE") && path.equals(tokenEndpoint+"71/")) { deletes.incrementAndGet();status=204; }
                else if(path.endsWith("launch/")) { launches.incrementAndGet();status=201;body="{\"id\":99,\"type\":\"job\"}"; }
                else if(path.endsWith("cancel/")) {
                    if(method.equals("POST")) { cancels.incrementAndGet();status=202; }
                    else { body="{\"can_cancel\":"+(cancels.get()==0)+"}"; }
                } else if(path.contains("job_events")) {
                    body="{\"next\":null,\"results\":"+(e.getRequestURI().getQuery().contains("id__gt=0") ? "[{\"id\":1,\"stdout\":\"fixture output\"}]" : "[]")+"}";
                } else if(path.equals(apiBasePath+"/jobs/99/")) { body="{\"id\":99,\"status\":\"running\",\"finished\":null,\"failed\":false}"; }
                byte[] bytes=body.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(status,status==204 ? -1 : bytes.length);
                try(var out=e.getResponseBody()) { if(status!=204) { out.write(bytes); } }
            });server.start();
        }
        String url() { return "https://"+hostname+":"+server.getAddress().getPort(); }
        TowerInstallation installation() { return installation(false); }
        TowerInstallation installation(boolean trustCert) { return new TowerInstallation("tower",url(),"token",trustCert,false); }
        public void close() { server.stop(0);handlers.shutdownNow(); }
    }
}
