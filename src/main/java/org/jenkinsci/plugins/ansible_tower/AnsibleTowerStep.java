package org.jenkinsci.plugins.ansible_tower;

/*
    This class is the pipeline step
    We simply take the data from Jenkins and call an AnsibleTowerRunner
 */

import com.google.inject.Inject;
import hudson.Launcher;
import hudson.model.*;
import hudson.*;
import hudson.util.ListBoxModel;
import org.jenkinsci.plugins.ansible_tower.util.GetUserPageCredentials;
import org.jenkinsci.plugins.ansible_tower.util.TowerInstallation;
import org.jenkinsci.plugins.ansible_tower.util.TowerLogger;
import org.jenkinsci.plugins.workflow.steps.AbstractStepImpl;
import org.jenkinsci.plugins.workflow.steps.AbstractSynchronousNonBlockingStepExecution;
import org.jenkinsci.plugins.workflow.steps.StepContextParameter;
import org.jenkinsci.plugins.workflow.steps.AbstractStepDescriptorImpl;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

import edu.umd.cs.findbugs.annotations.NonNull;
import java.util.Properties;
import org.jenkinsci.plugins.ansible_tower.util.TowerHttpTimeouts;

public class AnsibleTowerStep extends AbstractStepImpl {
    private Integer connectTimeoutSeconds;
    private Integer connectionPoolTimeoutSeconds;
    private Integer readTimeoutSeconds;
    private Integer requestTimeoutSeconds;

    private String towerServer              = "";
    private String towerCredentialsId       = "";
    private String jobTemplate              = "";
    private String jobType                  = "run";
    private String extraVars                = "";
    private String limit                    = "";
    private String jobTags                  = "";
    private String skipJobTags              = "";
    private String inventory                = "";
    // Tower-side credential name/ID, not an authentication secret.
    // lgtm[jenkins/plaintext-storage]
    private String credential               = "";
    private String scmBranch                = "";
    private Boolean verbose                 = false;
    private Boolean importTowerLogs         = null;
    private String towerLogLevel            = null;
    private Boolean removeColor             = false;
    private String templateType             = "job";
    private Boolean importWorkflowChildLogs = false;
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

    /* This dericated function will remain here in order for any thing calling our plugin to remain functional */
    @Deprecated
    public AnsibleTowerStep(
            @NonNull String towerServer, @NonNull String towerCredentialsId, @NonNull String jobTemplate, String jobType, String extraVars, String jobTags,
            String skipJobTags, String limit, String inventory, String credential, String scmBranch, Boolean verbose,
            Boolean importTowerLogs, Boolean removeColor, String templateType, Boolean importWorkflowChildLogs,
            Boolean throwExceptionWhenFail, Boolean async
    ) {
        this.towerServer = towerServer;
        this.towerCredentialsId = towerCredentialsId;
        this.jobTemplate = jobTemplate;
        this.extraVars = extraVars;
        this.jobTags = jobTags;
        this.skipJobTags = skipJobTags;
        this.jobType = jobType;
        this.limit = limit;
        this.inventory = inventory;
        this.credential = credential;
        this.scmBranch = scmBranch;
        this.verbose = verbose;
        this.towerLogLevel = Boolean.toString(Boolean.TRUE.equals(importTowerLogs));
        this.importTowerLogs = importTowerLogs;
        this.removeColor = removeColor;
        this.templateType = templateType;
        this.importWorkflowChildLogs = importWorkflowChildLogs;
        this.throwExceptionWhenFail = throwExceptionWhenFail;
        this.async = async;
    }


    /** @since 0.16.0 */
    @DataBoundConstructor
    public AnsibleTowerStep(
            @NonNull String towerServer, @NonNull String towerCredentialsId, @NonNull String jobTemplate, String jobType
    ) {
        this.towerServer = towerServer;
        this.towerCredentialsId = towerCredentialsId;
        this.jobTemplate = jobTemplate;
        this.jobType = jobType;
    }

    @NonNull
    public String getTowerServer()              { return towerServer; }
    @NonNull
    public String getJobTemplate()              { return jobTemplate; }
    public String getTowerCredentialsId()       { return towerCredentialsId; }
    public String getExtraVars()                { return extraVars; }
    public String getJobTags()                  { return jobTags; }
    public String getSkipJobTags()              { return skipJobTags; }
    public String getJobType()                  { return jobType;}
    public String getLimit()                    { return limit; }
    public String getInventory()                { return inventory; }
    public String getCredential()               { return credential; }
    public String getScmBranch()                { return scmBranch; }
    public Boolean getVerbose()                 { return verbose; }
    public Boolean getImportTowerLogs()         { return importTowerLogs; }
    public String getTowerLogLevel()            { return towerLogLevel; }
    public Boolean getRemoveColor()             { return removeColor; }
    public String getTemplateType()             { return templateType; }
    public Boolean getImportWorkflowChildLogs() { return importWorkflowChildLogs; }
    public Boolean getThrowExceptionWhenFail()  { return throwExceptionWhenFail; }
    public Boolean getAsync()                   { return async; }

    @DataBoundSetter
    public void setTowerServer(String towerServer) { this.towerServer = towerServer; }
    @DataBoundSetter
    public void setJobTemplate(String jobTemplate) { this.jobTemplate = jobTemplate; }
    @DataBoundSetter
    public void setTowerCredentialsId(String towerCredentialsId) { this.towerCredentialsId = towerCredentialsId; }
     @DataBoundSetter
    public void setExtraVars(String extraVars) { this.extraVars = extraVars; }
    @DataBoundSetter
    public void setJobTags(String jobTags) { this.jobTags = jobTags; }
    @DataBoundSetter
    public void setSkipJobTags(String skipJobTags) { this.skipJobTags = skipJobTags; }
    @DataBoundSetter
    public void setJobType(String jobType) { this.jobType = jobType; }
    @DataBoundSetter
    public void setLimit(String limit) { this.limit = limit; }
    @DataBoundSetter
    public void setInventory(String inventory) { this.inventory = inventory; }
    @DataBoundSetter
    public void setCredential(String credential) { this.credential = credential; }
    @DataBoundSetter
	public void setScmBranch(String scmBranch) { this.scmBranch = scmBranch; }
	@DataBoundSetter
    public void setVerbose(Boolean verbose) { this.verbose = verbose; }
    @DataBoundSetter
    public void setImportTowerLogs(Boolean importTowerLogs) {
        this.importTowerLogs = importTowerLogs;
        this.towerLogLevel = Boolean.toString(Boolean.TRUE.equals(importTowerLogs));
    }
    @DataBoundSetter
    public void setTowerLogLevel(String importTowerLogs) { this.towerLogLevel = importTowerLogs; }
    @DataBoundSetter
    public void setRemoveColor(Boolean removeColor) { this.removeColor = removeColor; }
    @DataBoundSetter
    public void setTemplateType(String templateType) { this.templateType = templateType; }
    @DataBoundSetter
    public void setImportWorkflowChildLogs(Boolean importWorkflowChildLogs) { this.importWorkflowChildLogs = importWorkflowChildLogs; }
    @DataBoundSetter
    public void setThrowExceptionWhenFail(Boolean throwExceptionWhenFail) { this.throwExceptionWhenFail = throwExceptionWhenFail; }
    @DataBoundSetter
    public void setAsync(Boolean async) { this.async = async; }

    public boolean isGlobalColorAllowed() {
        return true;
    }

    @Extension(optional = true)
    public static final class DescriptorImpl extends AbstractStepDescriptorImpl {
        public static final String towerServer              = AnsibleTower.DescriptorImpl.towerServer;
        public static final String towerCredentialsId       = AnsibleTower.DescriptorImpl.towerCredentialsId;
        public static final String jobTemplate              = AnsibleTower.DescriptorImpl.jobTemplate;
        public static final String jobType                  = AnsibleTower.DescriptorImpl.jobType;
        public static final String extraVars                = AnsibleTower.DescriptorImpl.extraVars;
        public static final String limit                    = AnsibleTower.DescriptorImpl.limit;
        public static final String jobTags                  = AnsibleTower.DescriptorImpl.jobTags;
        public static final String skipJobTags              = AnsibleTower.DescriptorImpl.skipJobTags;
        public static final String inventory                = AnsibleTower.DescriptorImpl.inventory;
        public static final String credential               = AnsibleTower.DescriptorImpl.credential;
        public static final String scmBranch                = AnsibleTower.DescriptorImpl.scmBranch;
        public static final Boolean verbose                 = AnsibleTower.DescriptorImpl.verbose;
        public static final String towerLogLevel            = AnsibleTower.DescriptorImpl.importTowerLogs;
        public static final Boolean removeColor             = AnsibleTower.DescriptorImpl.removeColor;
        public static final String templateType             = AnsibleTower.DescriptorImpl.templateType;
        public static final Boolean importWorkflowChildLogs = AnsibleTower.DescriptorImpl.importWorkflowChildLogs;
        public static final Boolean throwExceptionWhenFail  = AnsibleTower.DescriptorImpl.throwExceptionWhenFail;
        public static final Boolean async                   = AnsibleTower.DescriptorImpl.async;

        public DescriptorImpl() {
            super(AnsibleTowerStepExecution.class);
        }

        @Override
        public String getFunctionName() {
            return "ansibleTower";
        }

        @Override
        public String getDisplayName() {
            return "Have Ansible Tower run a job template";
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

        public ListBoxModel doFillTemplateTypeItems() {
            ListBoxModel items = new ListBoxModel();
            items.add("auto");
            items.add("job");
            items.add("workflow");
            return items;
        }
        public ListBoxModel doFillJobTypeItems() {
            ListBoxModel items = new ListBoxModel();
            items.add("run");
            items.add("check");
            return items;
        }

        public ListBoxModel doFillTowerLogLevelItems() {
            ListBoxModel items = new ListBoxModel();
            items.add("Do not import", "false");
            items.add("Import Truncated Logs", "true");
            items.add("Import Full Logs", "full");
            items.add("Process Variables Only", "vars");
            return items;
        }

        public boolean isGlobalColorAllowed() {
            return true;
        }

        // This requires a POST method to protect from CSFR
        @POST
        public ListBoxModel doFillTowerCredentialsIdItems(@AncestorInPath Item item, @QueryParameter String towerCredentialsId) {
            return GetUserPageCredentials.getUserAvailableCredentials(item, towerCredentialsId);
        }
    }


    public static final class AnsibleTowerStepExecution extends AbstractSynchronousNonBlockingStepExecution<Properties> {
        private static final long serialVersionUID = 1L;

        @Inject
        private transient AnsibleTowerStep step;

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
                throw new AbortException("The Ansible Tower build step requires to be launched on a node");
            }

            AnsibleTowerRunner runner = new AnsibleTowerRunner();

            // Doing this will make the options optional in the pipeline step.
            String towerCredentialsId = "";
            if(step.getTowerCredentialsId() != null) { towerCredentialsId = step.getTowerCredentialsId(); }
            String extraVars = "";
            if(step.getExtraVars() != null) { extraVars = step.getExtraVars(); }
            String limit = "";
            if(step.getLimit() != null) { limit = step.getLimit(); }
            String tags = "";
            if(step.getJobTags() != null) { tags = step.getJobTags(); }
            String skipTags = "";
            if(step.getSkipJobTags() != null) { skipTags = step.getSkipJobTags(); }
            String jobType = "run";
            if(step.getJobType() != null){ jobType = step.getJobType();}
            String inventory = "";
            if(step.getInventory() != null) { inventory = step.getInventory(); }
            String credential = "";
            if(step.getCredential() != null) { credential = step.getCredential(); }
            String scmBranch = "";
            if(step.getScmBranch() != null) { scmBranch = step.getScmBranch(); }
            boolean verbose = false;
            if(step.getVerbose() != null) { verbose = step.getVerbose(); }
            String towerLogLevel = "false";
            if(step.getTowerLogLevel() != null) { towerLogLevel = step.getTowerLogLevel(); }
            boolean removeColor = false;
            if(step.getRemoveColor() != null) { removeColor = step.getRemoveColor(); }
            String templateType = "job";
            if(step.getTemplateType() != null) { templateType = step.getTemplateType(); }
            boolean importWorkflowChildLogs = false;
            if(step.getImportWorkflowChildLogs() != null) { importWorkflowChildLogs = step.getImportWorkflowChildLogs(); }
            boolean throwExceptionWhenFail = true;
            if(step.getThrowExceptionWhenFail() != null) { throwExceptionWhenFail = step.getThrowExceptionWhenFail(); }
            boolean async = false;
            if(step.getAsync() != null) { async = step.getAsync(); }
            Properties map = new org.jenkinsci.plugins.ansible_tower.util.TowerStepResult();
            boolean runResult;
            try {
                runResult = runner.runJobTemplate(
                        listener.getLogger(), step.getTowerServer(), towerCredentialsId, step.getJobTemplate(), jobType, extraVars,
                        limit, tags, skipTags, inventory, credential, scmBranch, verbose, towerLogLevel, removeColor, envVars,
                        templateType, importWorkflowChildLogs, ws, run, map, async, step.getHttpTimeouts()
                );
            } catch(RuntimeException failure) {
                throw AnsibleTowerRunner.handleStepRuntimeFailure(
                    "Ansible Tower job template operation", failure, stopCause);
            }
            return AnsibleTowerRunner.completeStep(runResult, throwExceptionWhenFail, stopCause, runner, map);
        }
    }
}
