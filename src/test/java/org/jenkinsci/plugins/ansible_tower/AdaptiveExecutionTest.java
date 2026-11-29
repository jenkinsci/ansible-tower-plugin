package org.jenkinsci.plugins.ansible_tower;
import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.*;
import com.cloudbees.plugins.credentials.*;
import hudson.model.Result;
import hudson.util.Secret;
import java.io.*;import java.net.*;import java.nio.charset.StandardCharsets;
import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;
import org.jenkinsci.plugins.ansible_tower.util.*;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
@WithJenkins
class AdaptiveExecutionTest {
 @Test void transientLookupRecoversWithoutStoppingTenJobs(JenkinsRule j)throws Exception{
  try(Fixture f=new Fixture(j)){
   WorkflowJob p=j.createProject(WorkflowJob.class,"sequence-default");
   p.setDefinition(new CpsFlowDefinition("node { for (int i=1;i<=10;i++) { ansibleTower(towerServer:'tower', jobTemplate: \"${i}\", templateType:'job', jobType:'run', towerLogLevel:'false'); echo \"AFTER_${i}\" } }",true));
   var build=j.buildAndAssertSuccess(p);
   j.assertLogContains("AFTER_4",build);j.assertLogContains("AFTER_10",build);
   assertEquals(10,f.launches.get());assertTrue(f.flakyLookups.get()>1);
   assertTrue(JenkinsRule.getLog(build).contains("AFTER_6"));
  }
 }
 @Test void disablingThrowContinuesButDoesNotCreateAnOutcomeForMissingJob(JenkinsRule j)throws Exception{
  try(Fixture f=new Fixture(j)){
   WorkflowJob p=j.createProject(WorkflowJob.class,"sequence-nothrow");
   p.setDefinition(new CpsFlowDefinition("node { for (int i=1;i<=10;i++) { def r=ansibleTower(towerServer:'tower', jobTemplate: \"${i}\", templateType:'job', jobType:'run', towerLogLevel:'false', throwExceptionWhenFail:false); echo \"RESULT_${i}=${r.getProperty('JOB_RESULT')} ID=${r.getProperty('JOB_ID')}\" } }",false));
   var build=j.buildAndAssertSuccess(p);
   j.assertLogContains("RESULT_5=SUCCESS",build);j.assertLogContains("RESULT_10=SUCCESS",build);
   assertEquals(10,f.launches.get());assertTrue(f.flakyLookups.get()>1);
  }
 }
 @Test void createdLocationRecoversIdentityWhenBodyContainsNoId(JenkinsRule j)throws Exception{
  try(Fixture f=new Fixture(j)){
   TowerConnector c=new TowerConnector(f.url,null,null,"fake",false,false,"/api/controller/v2");
   assertEquals(777,c.submitTemplate(777,null,null,null,null,null,null,null,null,"job"));
   assertEquals(1,f.launches.get());assertEquals(0,f.jobReads.get(),"Retain the handle before reading status");
   assertEquals(200,c.makeRequest(TowerConnector.GET,"/jobs/777/",null,false).getStatusLine().getStatusCode());
   assertEquals(1,f.jobReads.get());
   c.releaseToken();
  }
 }
 @Test void confirmedAapFailureHasAnExplicitFailedResult(JenkinsRule j)throws Exception{
  try(Fixture f=new Fixture(j)){
   f.failKnown=true;
   WorkflowJob p=j.createProject(WorkflowJob.class,"aap-confirmed-failure");
   p.setDefinition(new CpsFlowDefinition("node { def r=ansibleTower(towerServer:'tower', jobTemplate:'1', templateType:'job', jobType:'run', towerLogLevel:'false', throwExceptionWhenFail:false); echo \"CONFIRMED=${r.getProperty('JOB_RESULT')}\" }",false));
   var build=j.buildAndAssertSuccess(p);j.assertLogContains("CONFIRMED=FAILED",build);assertEquals(1,f.launches.get());
  }
 }
 @Test void knownJobRecoversOneTransientStatusWithoutLaunchingAgain(JenkinsRule j)throws Exception{
  try(Fixture f=new Fixture(j)){
   f.flakyStatus=true;
   WorkflowJob p=j.createProject(WorkflowJob.class,"known-job-recovery");
   p.setDefinition(new CpsFlowDefinition("node { ansibleTower(towerServer:'tower', jobTemplate:'1', templateType:'job', jobType:'run', towerLogLevel:'false'); echo 'RECOVERED_KNOWN_JOB' }",true));
   var build=j.buildAndAssertSuccess(p);j.assertLogContains("RECOVERED_KNOWN_JOB",build);
   assertEquals(1,f.launches.get());assertEquals(2,f.jobReads.get());
  }
 }
 @Test void failedLookupReturnsAnExplicitNotLaunchedOutcome(JenkinsRule j)throws Exception{
  try(Fixture f=new Fixture(j)){
   f.failLookup=true;
   AnsibleTowerGlobalConfig.get().getTowerInstallationByName("tower").setTowerRequestTimeoutSeconds(2);
   AnsibleTowerGlobalConfig.get().save();
   WorkflowJob p=j.createProject(WorkflowJob.class,"lookup-exhausted");
   p.setDefinition(new CpsFlowDefinition("node { def r=ansibleTower(towerServer:'tower',jobTemplate:'5',templateType:'job',jobType:'run',towerLogLevel:'false',throwExceptionWhenFail:false); assert r.OPERATION_STATE=='NOT_LAUNCHED'; assert r.JOB_ID==null; assert r.JOB_RESULT==null; assert r.ERROR_TYPE!='NONE' }",true));
   j.buildAndAssertSuccess(p);assertEquals(0,f.launches.get());
  }
 }
 @Test void lostMonitoringReturnsUnknownAndKeepsTheAcceptedId(JenkinsRule j)throws Exception{
  try(Fixture f=new Fixture(j)){
   f.failStatus=true;
   AnsibleTowerGlobalConfig.get().getTowerInstallationByName("tower").setTowerRequestTimeoutSeconds(2);
   AnsibleTowerGlobalConfig.get().save();
   WorkflowJob p=j.createProject(WorkflowJob.class,"monitor-exhausted");
   p.setDefinition(new CpsFlowDefinition("node { def r=ansibleTower(towerServer:'tower',jobTemplate:'1',templateType:'job',jobType:'run',towerLogLevel:'false',throwExceptionWhenFail:false); assert r.OPERATION_STATE=='UNKNOWN'; assert r.JOB_ID=='101'; assert r.JOB_RESULT==null; assert r.ERROR_TYPE!='NONE' }",true));
   j.buildAndAssertSuccess(p);assertEquals(1,f.launches.get());
  }
 }
 @Test void projectSyncUsesReadRecoveryWithoutLaunchingAgain(JenkinsRule j)throws Exception{
  try(Fixture f=new Fixture(j)){
   f.flakySyncStatus=true;
   WorkflowJob p=j.createProject(WorkflowJob.class,"sync-recovery");
   p.setDefinition(new CpsFlowDefinition("node { def r=ansibleTowerProjectSync(towerServer:'tower',project:'12',importTowerLogs:false); assert r.SYNC_RESULT=='SUCCESS'; assert r.OPERATION_STATE=='COMPLETED'; assert r.SYNC_ID==88 }",true));
   j.buildAndAssertSuccess(p);assertEquals(1,f.launches.get());assertTrue(f.syncReads.get()>=2);
  }
 }
 static class Fixture implements AutoCloseable{
  volatile boolean failKnown,flakyStatus,failLookup,failStatus,flakySyncStatus;
  final AtomicInteger syncReads=new AtomicInteger();
  final AtomicInteger launches=new AtomicInteger(),flakyLookups=new AtomicInteger(),jobReads=new AtomicInteger();
  final ExecutorService executor=Executors.newCachedThreadPool();final HttpServer server;final String url;
  Fixture(JenkinsRule j)throws Exception{
   SystemCredentialsProvider.getInstance().getCredentials().add(new StringCredentialsImpl(CredentialsScope.GLOBAL,"fake","",Secret.fromString("fake")));
   server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
   server.createContext("/",e->{try{
    String path=e.getRequestURI().getPath();int code=200;String body="{}";
    if(path.endsWith("ping/"))body="{\"version\":\"4.7.0\"}";
    else if(path.contains("/jobs/")){int n=jobReads.incrementAndGet();if(failStatus||flakyStatus&&n==1)code=503;body="{\"id\":777,\"status\":\"successful\",\"finished\":\"2026-11-29\",\"failed\":false}";}
    else if(path.endsWith("launch/")){
     launches.incrementAndGet();code=201;
     if(path.contains("/777/")){body="{}";e.getResponseHeaders().set("Location","/api/controller/v2/jobs/777/");}
     else{int id=Integer.parseInt(path.split("/")[5]);body="{\"id\":"+(100+id)+",\"type\":\"job\"}";}
    }else if(path.contains("job_templates/5/")&&(flakyLookups.incrementAndGet()==1||failLookup)){code=503;}
    else if(path.endsWith("/projects/12/")){body="{\"id\":12,\"related\":{\"update\":\"/api/controller/v2/projects/12/update/\"}}";}
    else if(path.endsWith("/projects/12/update/")){
     if(e.getRequestMethod().equals("GET"))body="{\"can_update\":true}";
     else{launches.incrementAndGet();code=202;body="{\"id\":88,\"url\":\"/api/controller/v2/project_updates/88/\",\"related\":{}}";}
    }
    else if(path.contains("project_updates/88/")){if(flakySyncStatus&&syncReads.incrementAndGet()==1)code=503;body="{\"id\":88,\"url\":\"/api/controller/v2/project_updates/88/\",\"status\":\"successful\",\"finished\":\"today\",\"failed\":false}";}
    else if(path.contains("job_templates/")){int id=Integer.parseInt(path.split("/")[5]);body="{\"id\":"+id+"}";}
    if(failKnown&&path.contains("/jobs/"))body=body.replace("successful","failed").replace("false","true");
    byte[] bytes=body.getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(code,bytes.length);try(var out=e.getResponseBody()){out.write(bytes);}
   }finally{e.close();}});server.start();url="http://127.0.0.1:"+server.getAddress().getPort();
   TowerInstallation install=new TowerInstallation("tower",url,"/api/controller/v2","fake",false,false);
   AnsibleTowerGlobalConfig.get().setTowerInstallation(List.of(install));AnsibleTowerGlobalConfig.get().save();
  }
  public void close(){server.stop(0);executor.shutdownNow();}
 }
}
