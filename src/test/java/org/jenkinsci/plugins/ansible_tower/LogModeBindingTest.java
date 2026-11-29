package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;
import java.util.HashMap;
import java.util.Map;
import org.jenkinsci.plugins.structs.describable.DescribableModel;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class LogModeBindingTest {
    @Test
    void jobDslDescribableBindingAcceptsBooleanStringAndOmittedModes(JenkinsRule j) throws Exception {
        for(Object mode : new Object[] {true,false,"true","false","vars","full",null}) {
            Map<String,Object> values=new HashMap<>();values.put("towerServer","tower");values.put("jobTemplate","deploy");
            if(mode!=null) values.put("importTowerLogs",mode);
            var tower=new DescribableModel<>(AnsibleTower.class).instantiate(values);
            assertEquals(mode==null?"false":mode.toString(),tower.getImportTowerLogs());
            var project=j.createFreeStyleProject();project.getBuildersList().add(tower);
            project=j.configRoundtrip(project);
            assertEquals(tower.getImportTowerLogs(),project.getBuildersList().get(AnsibleTower.class).getImportTowerLogs());
        }
    }
    @Test
    void actualJobDslGeneratesBooleanStringAndDefaultModes(JenkinsRule j) throws Exception {
        var seed=j.createFreeStyleProject();
        var dsl = new javaposse.jobdsl.plugin.ExecuteDslScripts();
        dsl.setUseScriptText(true);
        dsl.setScriptText("job('generated-boolean') { steps { ansibleTower { towerServer('tower'); jobTemplate('deploy'); connectTimeoutSeconds(2); connectionPoolTimeoutSeconds(3); readTimeoutSeconds(4); importTowerLogs(true) } } }\n"
                + "job('generated-string') { steps { ansibleTower { towerServer('tower'); jobTemplate('deploy'); importTowerLogs('full') } } }\n"
                + "job('generated-default') { steps { ansibleTower { towerServer('tower'); jobTemplate('deploy') } } }");
        seed.getBuildersList().add(dsl);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v2/",exchange->{
            String path=exchange.getRequestURI().getPath();String body;int status=200;
            if(path.endsWith("ping/")) body="{\"version\":\"3.8.0\"}";
            else if(path.endsWith("launch/")){status=201;body="{\"id\":99}";}
            else if(path.contains("job_events")) body="{\"next\":null,\"results\":[]}";
            else if(path.contains("/jobs/")) body="{\"id\":99,\"status\":\"successful\",\"failed\":false,\"finished\":\"2026-01-01\"}";
            else if(exchange.getRequestURI().getQuery()!=null) body="{\"count\":1,\"results\":[{\"id\":12}]}";
            else body="{\"id\":12}";
            byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,bytes.length);
            try(var out=exchange.getResponseBody()){out.write(bytes);}
        });
        com.cloudbees.plugins.credentials.SystemCredentialsProvider.getInstance().getCredentials().add(
            new org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl(com.cloudbees.plugins.credentials.CredentialsScope.GLOBAL,
                "token","",hudson.util.Secret.fromString("token")));
        AnsibleTowerGlobalConfig.get().setTowerInstallation(java.util.List.of(new org.jenkinsci.plugins.ansible_tower.util.TowerInstallation(
            "tower","http://127.0.0.1:"+server.getAddress().getPort(),"token",false,false)));
        AnsibleTowerGlobalConfig.get().save();server.start();
        try {
            j.buildAndAssertSuccess(seed);
            String[] names={"generated-boolean","generated-string","generated-default"};
            String[] modes={"true","full","false"};
            for(int i=0;i<names.length;i++) {
                var generated=j.jenkins.getItemByFullName(names[i],hudson.model.FreeStyleProject.class);
                assertEquals(modes[i],generated.getBuildersList().get(AnsibleTower.class).getImportTowerLogs());
                if(i == 0) {
                    var step = generated.getBuildersList().get(AnsibleTower.class);
                    assertEquals(2, step.getConnectTimeoutSeconds());
                    assertEquals(3, step.getConnectionPoolTimeoutSeconds());
                    assertEquals(4, step.getReadTimeoutSeconds());
                }
                j.buildAndAssertSuccess(generated);
            }
        } finally {server.stop(0);}
    }

    @Test
    void rejectsInvalidModesAndRetainsBothLegacySetterSignatures(JenkinsRule j) {
        var model=new DescribableModel<>(AnsibleTower.class);
        for(Object invalid : new Object[] {42,"invalid"}) {
            assertThrows(IllegalArgumentException.class,()->model.instantiate(Map.of(
                "towerServer","tower","jobTemplate","deploy","importTowerLogs",invalid)));
        }
        var tower=model.instantiate(Map.of("towerServer","tower","jobTemplate","deploy"));
        tower.setImportTowerLogs(Boolean.TRUE);assertEquals("true",tower.getImportTowerLogs());
        tower.setImportTowerLogs("full");assertEquals("full",tower.getImportTowerLogs());
        tower.setImportTowerLogs((Boolean)null);assertEquals("false",tower.getImportTowerLogs());
    }
}
