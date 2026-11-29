package org.jenkinsci.plugins.ansible_tower;

/*
    This class is the pipeline step
    We simply take the data from Jenkins and call an AnsibleTowerRunner
 */

import com.google.inject.Inject;
import hudson.*;
import hudson.model.*;
import hudson.util.ListBoxModel;
import org.jenkinsci.plugins.ansible_tower.util.GetUserPageCredentials;
import org.jenkinsci.plugins.ansible_tower.util.TowerInstallation;
import org.jenkinsci.plugins.ansible_tower.util.TowerLogger;
import org.jenkinsci.plugins.workflow.steps.AbstractStepDescriptorImpl;
import org.jenkinsci.plugins.workflow.steps.AbstractStepImpl;
import org.jenkinsci.plugins.workflow.steps.AbstractSynchronousNonBlockingStepExecution;
import org.jenkinsci.plugins.workflow.steps.StepContextParameter;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

import edu.umd.cs.findbugs.annotations.NonNull;
import java.util.Properties;
import org.jenkinsci.plugins.ansible_tower.util.TowerHttpTimeouts;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.cloudbees.plugins.credentials.CredentialsMatchers.instanceOf;

public class AnsibleTowerProjectSyncStep extends AbstractStepImpl {
    private Integer connectTimeoutSeconds;
    private Integer connectionPoolTimeoutSeconds;
    private Integer readTimeoutSeconds;
    private Integer requestTimeoutSeconds;

    private static final Logger LOGGER = Logger.getLogger(AnsibleTowerProjectSyncStep.class.getName());
    private String towerServer              = "";
    private String towerCredentialsId       = "";
    private String project                  = "";
    private Boolean verbose                 = false;
    private Boolean importTowerLogs         = false;
    private Boolean removeColor             = false;
    private Boolean throwExceptionWhenFail  = true;
    private Boolean async                   = false;

    public Integer getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
    @DataBoundSetter
    public void setConnectTimeoutSeconds(Object value) {
        this.connectTimeoutSeconds = TowerHttpTimeouts.validateSeconds("connectTimeoutSeconds", value);
    }
    public Integer getConnectionPoolTimeoutSeconds() { return connectionPoolTimeoutSeconds; }
    @DataBoundSetter
    public void setConnectionPoolTimeoutSeconds(Object value) {
        this.connectionPoolTimeoutSeconds = TowerHttpTimeouts.validateSeconds("connectionPoolTimeoutSeconds", value);
    }
    public Integer getReadTimeoutSeconds() { return readTimeoutSeconds; }
    @DataBoundSetter
    public void setReadTimeoutSeconds(Object value) {
        this.readTimeoutSeconds = TowerHttpTimeouts.validateSeconds("readTimeoutSeconds", value);
    }

    public Integer getRequestTimeoutSeconds() { return requestTimeoutSeconds; }
    @DataBoundSetter
    public void setRequestTimeoutSeconds(Object value) {
        this.requestTimeoutSeconds = TowerHttpTimeouts.validateSeconds("requestTimeoutSeconds", value);
    }

    public TowerHttpTimeouts getHttpTimeouts() {
        return new TowerHttpTimeouts(connectTimeoutSeconds, connectionPoolTimeoutSeconds, readTimeoutSeconds, requestTimeoutSeconds);
    }

    @DataBoundConstructor
    public AnsibleTowerProjectSyncStep(
            @NonNull String towerServer, @NonNull String towerCredentialsId, @NonNull String project, Boolean verbose,
            Boolean importTowerLogs, Boolean removeColor, Boolean throwExceptionWhenFail, Boolean async
    ) {
        this.towerServer = towerServer;
        this.towerCredentialsId = towerCredentialsId;
        this.project = project;
        this.verbose = verbose;
        this.importTowerLogs = importTowerLogs;
        this.removeColor = removeColor;
        this.throwExceptionWhenFail = throwExceptionWhenFail;
        this.async = async;
    }

    @NonNull
    public String getTowerServer()              { return towerServer; }
    public String getTowerCredentialsId()       { return towerCredentialsId; }
    @NonNull
    public String getProject()                  { return project; }
    public Boolean getVerbose()                 { return verbose; }
    public Boolean getImportTowerLogs()         { return importTowerLogs; }
    public Boolean getRemoveColor()             { return removeColor; }
    public Boolean getThrowExceptionWhenFail()  { return throwExceptionWhenFail; }
    public Boolean getAsync()                   { return async; }

    @DataBoundSetter
    public void setTowerServer(String towerServer) { this.towerServer = towerServer; }
    @DataBoundSetter
    public void setTowerCredentialsId(String towerCredentialsId) { this.towerCredentialsId = towerCredentialsId; }
    @DataBoundSetter
    public void setProject(String project) { this.project = project; }
    @DataBoundSetter
    public void setVerbose(Boolean verbose) { this.verbose = verbose; }
    @DataBoundSetter
    public void setImportTowerLogs(Boolean importTowerLogs) { this.importTowerLogs = importTowerLogs; }
    @DataBoundSetter
    public void setRemoveColor(Boolean removeColor) { this.removeColor = removeColor; }
    @DataBoundSetter
    public void setThrowExceptionWhenFail(Boolean throwExceptionWhenFail) { this.throwExceptionWhenFail = throwExceptionWhenFail; }
    @DataBoundSetter
    public void setAsync(Boolean async) { this.async = async; }

    public boolean isGlobalColorAllowed() {
        LOGGER.log(Level.FINE, "Using the class-level global color setting");
        return true;
    }

    @Extension(optional = true)
    public static final class DescriptorImpl extends AbstractStepDescriptorImpl {
        public static final String towerServer              = AnsibleTowerProjectSyncFreestyle.DescriptorImpl.towerServer;
        public static final String towerCredentailsId       = AnsibleTowerProjectSyncFreestyle.DescriptorImpl.towerCredentialsId;
        public static final String project                  = AnsibleTowerProjectSyncFreestyle.DescriptorImpl.project;
        public static final Boolean verbose                 = AnsibleTowerProjectSyncFreestyle.DescriptorImpl.verbose;
        public static final Boolean importTowerLogs         = AnsibleTowerProjectSyncFreestyle.DescriptorImpl.importTowerLogs;
        public static final Boolean removeColor             = AnsibleTowerProjectSyncFreestyle.DescriptorImpl.removeColor;
        public static final Boolean throwExceptionWhenFail  = AnsibleTowerProjectSyncFreestyle.DescriptorImpl.throwExceptionWhenFail;
        public static final Boolean async                   = AnsibleTowerProjectSyncFreestyle.DescriptorImpl.async;

        public DescriptorImpl() {
            super(AnsibleTowerProjectSyncStepExecution.class);
        }

        @Override
        public String getFunctionName() {
            return "ansibleTowerProjectSync";
        }

        @Override
        public String getDisplayName() {
            return "Have Ansible Tower update a Tower project";
        }

        @POST
        public ListBoxModel doFillTowerServerItems(@AncestorInPath Item item) {
            if (item != null) {
                item.checkPermission(Item.CONFIGURE);
            } else {
                jenkins.model.Jenkins.get().checkPermission(jenkins.model.Jenkins.ADMINISTER);
            }
            ListBoxModel items = new ListBoxModel();
            items.add(" - None -");
            for (TowerInstallation towerServer : AnsibleTowerGlobalConfig.get().getTowerInstallation()) {
                items.add(towerServer.getTowerDisplayName());
            }
            return items;
        }

        public boolean isGlobalColorAllowed() {
            LOGGER.log(Level.FINE, "Using the descriptor-level global color setting");
            return true;
        }

        // This requires a POST method to protect from CSFR
        @POST
        public ListBoxModel doFillTowerCredentialsIdItems(@AncestorInPath Item item, @QueryParameter String towerCredentialsId) {
            return GetUserPageCredentials.getUserAvailableCredentials(item, towerCredentialsId);
        }
    }


    public static final class AnsibleTowerProjectSyncStepExecution extends AbstractSynchronousNonBlockingStepExecution<Properties> {
        private static final long serialVersionUID = 1L;

        @Inject
        private transient AnsibleTowerProjectSyncStep step;

        @StepContextParameter
        private transient TaskListener listener;

        @StepContextParameter
        private transient Launcher launcher;

        @StepContextParameter
        private transient Run<?,?> run;

        @StepContextParameter
        private transient FilePath ws;

        @StepContextParameter
        private transient EnvVars envVars;

        @StepContextParameter
        private transient Computer computer;

        private volatile transient Throwable stopCause;

        @Override
        public void stop(@NonNull Throwable cause) throws Exception {
            this.stopCause = cause;
            super.stop(cause);
        }

        @Override
        protected Properties run() throws Exception {
            if ((computer == null) || (computer.getNode() == null)) {
                throw new AbortException("The Ansible Tower Project Sync build step requires to be launched on a node");
            }

            AnsibleTowerRunner runner = new AnsibleTowerRunner();

            // Doing this will make the options optional in the pipeline step.
            String project = "";
            if(step.getProject() != null) { project = step.getProject(); }
            boolean verbose = false;
            if(step.getVerbose() != null) { verbose = step.getVerbose(); }
            boolean importTowerLogs = false;
            if(step.getImportTowerLogs() != null) { importTowerLogs = step.getImportTowerLogs(); }
            boolean removeColor = false;
            if(step.getRemoveColor() != null) { removeColor = step.getRemoveColor(); }
            boolean throwExceptionWhenFail = true;
            if(step.getThrowExceptionWhenFail() != null) { throwExceptionWhenFail = step.getThrowExceptionWhenFail(); }
            boolean async = false;
            if(step.getAsync() != null) { async = step.getAsync(); }
            Properties map = new org.jenkinsci.plugins.ansible_tower.util.TowerStepResult();
            boolean runResult;
            try {
                runResult = runner.projectSync(
                        listener.getLogger(), step.getTowerServer(), step.getTowerCredentialsId(), project, verbose,
                        importTowerLogs, removeColor, envVars, ws, run, map, async, step.getHttpTimeouts()
                );
            } catch(RuntimeException failure) {
                throw AnsibleTowerRunner.handleStepRuntimeFailure(
                    "Ansible Tower project sync operation", failure, stopCause);
            }
            return AnsibleTowerRunner.completeStep(runResult, throwExceptionWhenFail, stopCause, runner, map);
        }
    }
}
