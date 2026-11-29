package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.jenkinsci.plugins.ansible_tower.util.TowerInstallation;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** Opt-in: caller must select a harmless template and supply a local three-line credential file. */
@WithJenkins
class LiveAapSmokeTest {
    @Test void realControllerLaunchAndMonitoringThroughJenkinsPipeline(JenkinsRule j) throws Exception {
        String file=System.getenv("TOWER_LIVE_CREDENTIAL_FILE");
        String template=System.getenv("TOWER_LIVE_TEMPLATE_ID");
        assumeTrue(file!=null && template!=null,"Live controller test is opt-in");
        assertTrue(template.matches("[1-9][0-9]*"));
        List<String> values=Files.readAllLines(Path.of(file));
        assertEquals(3,values.size(),"Expected URL, username and password on separate lines");
        SystemCredentialsProvider.getInstance().getCredentials().add(new UsernamePasswordCredentialsImpl(
            CredentialsScope.GLOBAL,"live-controller","",values.get(1).trim(),values.get(2)));
        TowerInstallation installation=new TowerInstallation("live-controller",values.get(0).trim(),
            "/api/controller/v2","live-controller",false,false);
        installation.setTowerReadTimeoutSeconds(120);
        installation.setTowerRequestTimeoutSeconds(120);
        AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(installation));
        AnsibleTowerGlobalConfig.get().save();
        WorkflowJob pipeline=j.createProject(WorkflowJob.class,"issue90-live-smoke");
        pipeline.setDefinition(new CpsFlowDefinition("node { timeout(time:3,unit:'MINUTES') { "
            +"def r=ansibleTower(towerServer:'live-controller',jobTemplate:'"+template+"',templateType:'job',"
            +"jobType:'run',towerLogLevel:'false'); assert r.JOB_RESULT=='SUCCESS'; "
            +"assert r.OPERATION_STATE=='COMPLETED'; assert r.ERROR_TYPE=='NONE'; "
            +"echo \"LIVE_AAP_SUCCESS id=${r.JOB_ID} status=${r.AAP_STATUS}\" } }",true));
        var build=j.buildAndAssertSuccess(pipeline);
        j.assertLogContains("LIVE_AAP_SUCCESS",build);
    }
}
