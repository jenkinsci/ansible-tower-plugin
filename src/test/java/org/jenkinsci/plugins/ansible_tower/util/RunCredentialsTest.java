package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;
import com.cloudbees.plugins.credentials.*;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.sun.net.httpserver.HttpServer;
import hudson.model.*;
import hudson.security.ACL;
import hudson.util.Secret;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class RunCredentialsTest {
    @Test
    void credentialParametersRespectUserScopeAndDefaults(JenkinsRule j) throws Exception {
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy()
            .grant(jenkins.model.Jenkins.READ, Item.READ, Item.BUILD, CredentialsProvider.USE_ITEM, CredentialsProvider.USE_OWN).everywhere().to("alice")
            .grant(jenkins.model.Jenkins.READ, Item.READ, Item.BUILD).everywhere().to("bob"));
        User alice=User.getById("alice",true);
        alice.addProperty(new UserCredentialsProvider.UserCredentialsProperty(List.of(
            new StringCredentialsImpl(CredentialsScope.USER,"alice-token","",Secret.fromString("private-token")),
            new UsernamePasswordCredentialsImpl(CredentialsScope.USER,"alice-login","","alice","password"))));
        SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(
            CredentialsScope.GLOBAL,"global-token","",Secret.fromString("global-token")));
        var project=j.createFreeStyleProject();
        project.addProperty(new ParametersDefinitionProperty(new CredentialsParameterDefinition(
            "AWX_CREDENTIAL_SELECTED","","global-token",StringCredentialsImpl.class.getName(),false)));
        AtomicReference<String> authorization=new AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v2/",exchange->{
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body=(exchange.getRequestURI().getPath().endsWith("/ping/")?"{\"version\":\"3.8.0\"}":"{}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);try(var out=exchange.getResponseBody()){out.write(body);}
        });
        server.start();
        try {
            String url="http://127.0.0.1:"+server.getAddress().getPort();
            Run<?,?> selected;
            try(var ignored=ACL.as2(alice.impersonate2())) {
                selected=project.scheduleBuild2(0,new Cause.UserIdCause(),new ParametersAction(
                    new CredentialsParameterValue("AWX_CREDENTIAL_SELECTED","alice-token","",false))).get();
            }
            TowerInstallation.getTowerConnectorStatic(url,"${AWX_CREDENTIAL_SELECTED}",false,false,selected).testConnection();
            assertEquals("Bearer private-token",authorization.get());
            assertThrows(AnsibleTowerException.class,()->TowerInstallation.getTowerConnectorStatic(
                url,"alice-token",false,false,selected).testConnection(),"Fixed IDs must not access the user's private store");
            assertThrows(AnsibleTowerException.class,()->TowerInstallation.getTowerConnectorStatic(
                url,"alice-token",false,false,null).testConnection(),"Global Test Connection must not access private stores");
            Run<?,?> denied;
            try(var ignored=ACL.as2(User.getById("bob",true).impersonate2())) {
                denied=project.scheduleBuild2(0,new Cause.UserIdCause(),new ParametersAction(
                    new CredentialsParameterValue("AWX_CREDENTIAL_SELECTED","alice-token","",false))).get();
            }
            assertThrows(AnsibleTowerException.class,()->TowerInstallation.getTowerConnectorStatic(
                url,"${AWX_CREDENTIAL_SELECTED}",false,false,denied).testConnection());
            Run<?,?> defaults;
            try(var ignored=ACL.as2(alice.impersonate2())) {
                defaults=project.scheduleBuild2(0,new Cause.UserIdCause(),new ParametersAction(
                    new CredentialsParameterValue("AWX_CREDENTIAL_SELECTED","global-token","",true))).get();
            }
            TowerInstallation.getTowerConnectorStatic(url,"${AWX_CREDENTIAL_SELECTED}",false,false,defaults).testConnection();
            assertEquals("Bearer global-token",authorization.get());
        } finally {server.stop(0);}
    }
}
