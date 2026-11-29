package org.jenkinsci.plugins.ansible_tower;

/*
    This class is a bridge between the Jenkins workflow/plugin step and TowerConnector.
    The intention is to abstract the "work" from the two Jenkins classes
 */

import hudson.AbortException;
import hudson.EnvVars;
import hudson.FilePath;
import hudson.Plugin;
import hudson.model.Run;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;
import org.jenkinsci.plugins.ansible_tower.exceptions.ConsoleDiagnosedException;
import org.jenkinsci.plugins.ansible_tower.util.*;
import org.jenkinsci.plugins.envinject.service.EnvInjectActionSetter;

import java.io.PrintStream;
import java.util.*;

public class AnsibleTowerRunner {
    private TowerJob myJob = null;
    private TowerOperationOutcome currentOutcome = new TowerOperationOutcome();
    private Properties operationResults;

    private void beginOperation(Properties results) {
        operationResults = results;
        for(String key : new String[] {"JOB_ID", "JOB_URL", "JOB_RESULT", "SYNC_ID", "SYNC_URL", "SYNC_RESULT", "RESOURCE_TYPE"}) {
            results.remove(key);
        }
        currentOutcome = new TowerOperationOutcome();
        currentOutcome.publish(results);
    }

    private String lastFailureMessage = "Ansible Tower operation failed";

    public String getLastFailureMessage() { return lastFailureMessage; }

    static Properties completeStep(boolean runResult, boolean throwExceptionWhenFail, Throwable stopCause,
            AnsibleTowerRunner runner, Properties result) throws Exception {
        // Always clear the interrupt flag before returning the pooled step worker thread.
        boolean interrupted = Thread.interrupted();
        if(stopCause != null || interrupted) {
            if(stopCause instanceof Exception) { throw (Exception) stopCause; }
            if(stopCause instanceof Error) { throw (Error) stopCause; }
            InterruptedException failure = new InterruptedException(runner.getLastFailureMessage());
            if(stopCause != null) { failure.initCause(stopCause); }
            throw failure;
        }
        if(!runResult && throwExceptionWhenFail) {
            throw new AbortException(runner.getLastFailureMessage());
        }
        return result;
    }

    static Exception handleStepRuntimeFailure(String operation, RuntimeException failure, Throwable stopCause) {
        boolean interrupted = Thread.interrupted();
        if(stopCause != null || interrupted) {
            if(stopCause != null) {
                stopCause.addSuppressed(failure);
                if(stopCause instanceof Exception) { return (Exception) stopCause; }
                if(stopCause instanceof Error) { throw (Error) stopCause; }
            }
            InterruptedException cause = new InterruptedException(TowerLogger.reportUnexpected(operation, failure));
            cause.initCause(stopCause != null ? stopCause : failure);
            return cause;
        }
        return new AbortException(TowerLogger.reportUnexpected(operation, failure));
    }

    private boolean fail(PrintStream console, String message) {
        currentOutcome.integrationFailure();
        if(operationResults != null) { currentOutcome.publish(operationResults); }
        return failExecution(console, message);
    }

    private boolean failExecution(PrintStream console, String message) {
        lastFailureMessage = TowerLogger.sanitizeMessage(message);
        console.println("[Ansible-Tower] ERROR: " + lastFailureMessage);
        return false;
    }

    private boolean failOperation(PrintStream console, String outcome, AnsibleTowerException failure) {
        String message = hasConsoleDiagnostics(failure)
            ? outcome
            : outcome + ": " + failure.getMessage();
        return fail(console, message);
    }

    static boolean hasConsoleDiagnostics(Throwable failure) {
        Throwable current = failure;
        while(current != null) {
            if(current instanceof ConsoleDiagnosedException) { return true; }
            current = current.getCause();
        }
        return false;
    }

    /**
     * A workflow's useful output is produced by its child jobs. Once Tower
     * output import is enabled, importing only the workflow-node summary is
     * therefore incomplete. The log mode is the single source of truth; the
     * legacy child-log flag is retained only for API compatibility.
     */
    static boolean shouldImportWorkflowChildLogs(String templateType, String logMode) {
        if(!TowerConnector.WORKFLOW_TEMPLATE_TYPE.equalsIgnoreCase(templateType)) {
            return false;
        }
        return logMode != null && !"false".equalsIgnoreCase(logMode);
    }

    private void milestone(PrintStream console, String message) {
        console.println("[Ansible-Tower] INFO: " + TowerLogger.sanitizeMessage(message));
    }

    public boolean runJobTemplate(
            PrintStream logger, String towerServer, String towerCredentialsId, String jobTemplate, String jobType,
            String extraVars, String limit, String jobTags, String skipJobTags, String inventory, String credential, String scmBranch,
            boolean verbose, String importTowerLogs, boolean removeColor, EnvVars envVars, String templateType,
            boolean legacyImportWorkflowChildLogs, FilePath ws, Run<?, ?> run, Properties towerResults
    ) {
        return this.runJobTemplate(logger, towerServer, towerCredentialsId, jobTemplate, jobType, extraVars, limit,
                jobTags, skipJobTags, inventory, credential, scmBranch, verbose, importTowerLogs, removeColor, envVars,
                templateType, legacyImportWorkflowChildLogs, ws, run, towerResults, false);
    }
    
    public boolean runJobTemplate(
            PrintStream logger, String towerServer, String towerCredentialsId, String jobTemplate, String jobType,
            String extraVars, String limit, String jobTags, String skipJobTags, String inventory, String credential, String scmBranch,
            boolean verbose, String importTowerLogs, boolean removeColor, EnvVars envVars, String templateType,
            boolean legacyImportWorkflowChildLogs, FilePath ws, Run<?, ?> run, Properties towerResults, boolean async
    ) {
        return runJobTemplate(logger, towerServer, towerCredentialsId, jobTemplate, jobType, extraVars, limit,
            jobTags, skipJobTags, inventory, credential, scmBranch, verbose, importTowerLogs, removeColor,
            envVars, templateType, legacyImportWorkflowChildLogs, ws, run, towerResults, async, TowerHttpTimeouts.DEFAULTS);
    }

    public boolean runJobTemplate(
            PrintStream logger, String towerServer, String towerCredentialsId, String jobTemplate, String jobType,
            String extraVars, String limit, String jobTags, String skipJobTags, String inventory, String credential, String scmBranch,
            boolean verbose, String importTowerLogs, boolean removeColor, EnvVars envVars, String templateType,
            boolean legacyImportWorkflowChildLogs, FilePath ws, Run<?, ?> run, Properties towerResults, boolean async,
            TowerHttpTimeouts httpTimeouts
    ) {
        beginOperation(towerResults);
        milestone(logger, "Starting job template operation: server=" + towerServer
            + ", template=" + jobTemplate + ", templateType=" + templateType);
        AnsibleTowerGlobalConfig myConfig = new AnsibleTowerGlobalConfig();
        TowerInstallation towerConfigToRunOn = myConfig.getTowerInstallationByName(towerServer);
        if (towerConfigToRunOn == null) {
            return fail(logger, "Ansible Tower server " + towerServer + " does not exist in Jenkins configuration");
        }

        if (towerCredentialsId != null && !towerCredentialsId.equals("")) {
            towerConfigToRunOn.setTowerCredentialsId(towerCredentialsId);
        }

        towerConfigToRunOn.setRun(run);
        TowerConnector myTowerConnection = towerConfigToRunOn.getTowerConnector(httpTimeouts);
        currentOutcome = myTowerConnection.getOutcome();
        try(myTowerConnection) {
            myTowerConnection.setConsole(logger);
            this.myJob = new TowerJob(myTowerConnection);

            // Check the import logs settings
            if (!(importTowerLogs.matches("false") || importTowerLogs.matches("true") || importTowerLogs.matches("vars") || importTowerLogs.matches("full"))) {
                return fail(logger, "Import Tower Logs must be one of false, true, vars, or full");
            }

            // If they came in empty then set them to null so that we don't pass a nothing through
            if (jobTemplate != null && jobTemplate.equals("")) {
                jobTemplate = null;
            }
            if (extraVars != null && extraVars.equals("")) {
                extraVars = null;
            }
            if (limit != null && limit.equals("")) {
                limit = null;
            }
            if (jobTags != null && jobTags.equals("")) {
                jobTags = null;
            }
            if (skipJobTags != null && skipJobTags.equals("")) {
                skipJobTags = null;
            }
            if (inventory != null && inventory.equals("")) {
                inventory = null;
            }
            if (credential != null && credential.equals("")) {
                credential = null;
            }
            if (scmBranch != null && scmBranch.equals("")) {
                scmBranch = null;
            }

            // Expand all of the parameters
            String expandedJobTemplate = envVars.expand(jobTemplate);
            String expandedExtraVars = envVars.expand(extraVars);
            String expandedLimit = envVars.expand(limit);
            String expandedJobTags = envVars.expand(jobTags);
            String expandedSkipJobTags = envVars.expand(skipJobTags);
            String expandedInventory = envVars.expand(inventory);
            String expandedCredential = envVars.expand(credential);
            String expandedScmBranch = envVars.expand(scmBranch);

            if (verbose) {
                if (expandedJobTemplate != null && !expandedJobTemplate.equals(jobTemplate)) {
                    logger.println("Expanded job template to " + expandedJobTemplate);
                }
                if (expandedExtraVars != null && !expandedExtraVars.equals(extraVars)) {
                    logger.println("Expanded extra vars from the Jenkins environment");
                }
                if (expandedLimit != null && !expandedLimit.equals(limit)) {
                    logger.println("Expanded limit to " + expandedLimit);
                }
                if (expandedJobTags != null && !expandedJobTags.equals(jobTags)) {
                    logger.println("Expanded job tags to " + expandedJobTags);
                }
                if (expandedSkipJobTags != null && !expandedSkipJobTags.equals(skipJobTags)) {
                    logger.println("Expanded skip job tags to " + expandedSkipJobTags);
                }
                if (expandedInventory != null && !expandedInventory.equals(inventory)) {
                    logger.println("Expanded inventory to " + expandedInventory);
                }
                if (expandedCredential != null && !expandedCredential.equals(credential)) {
                    logger.println("Expanded launch credential reference from the Jenkins environment");
                }
                if (expandedScmBranch != null && !expandedScmBranch.equals(scmBranch)) {
                    logger.println("Expanded scmBranch to " + expandedScmBranch);
                }
            }

            if (expandedJobTags != null && expandedJobTags.equalsIgnoreCase("")) {
                if (!expandedJobTags.startsWith(",")) {
                    expandedJobTags = "," + expandedJobTags;
                }
            }

            if (expandedSkipJobTags != null && expandedSkipJobTags.equalsIgnoreCase("")) {
                if (!expandedSkipJobTags.startsWith(",")) {
                    expandedSkipJobTags = "," + expandedSkipJobTags;
                }
            }

            milestone(logger, "Resolving job template: template=" + jobTemplate);
            // Get the job template.
            JSONObject template;
            try {
                TowerConnector.ResolvedTemplate resolvedTemplate =
                    myTowerConnection.resolveJobTemplate(expandedJobTemplate, templateType);
                template = resolvedTemplate.getTemplate();
                templateType = resolvedTemplate.getTemplateType();
                this.myJob.setTemplateType(templateType);
            } catch (AnsibleTowerException e) {
                return failOperation(logger, "Job was not launched because template lookup failed", e);
            }
            milestone(logger, "Job template resolved: templateId=" + template.getLong("id")
                + ", templateType=" + templateType);


            if (jobType != null && template.containsKey("ask_job_type_on_launch") && !template.getBoolean("ask_job_type_on_launch")) {
                logger.println("[WARNING]: Job type defined but prompt for job type on launch is not set in tower job");
            }
            if (expandedExtraVars != null && template.containsKey("ask_variables_on_launch") && !template.getBoolean("ask_variables_on_launch")) {
                logger.println("[WARNING]: Extra variables defined but prompt for variables on launch is not set in tower job");
            }
            if (expandedLimit != null && template.containsKey("ask_limit_on_launch") && !template.getBoolean("ask_limit_on_launch")) {
                logger.println("[WARNING]: Limit defined but prompt for limit on launch is not set in tower job");
            }
            if (expandedJobTags != null && template.containsKey("ask_tags_on_launch") && !template.getBoolean("ask_tags_on_launch")) {
                logger.println("[WARNING]: Job Tags defined but prompt for tags on launch is not set in tower job");
            }
            if (expandedSkipJobTags != null && template.containsKey("ask_skip_tags_on_launch") && !template.getBoolean("ask_skip_tags_on_launch")) {
                logger.println("[WARNING]: Skip Job Tags defined but prompt for tags on launch is not set in tower job");
            }
            if (expandedInventory != null && template.containsKey("ask_inventory_on_launch") && !template.getBoolean("ask_inventory_on_launch")) {
                logger.println("[WARNING]: Inventory defined but prompt for inventory on launch is not set in tower job");
            }
            if (expandedCredential != null && template.containsKey("ask_credential_on_launch") && !template.getBoolean("ask_credential_on_launch")) {
                logger.println("[WARNING]: Credential defined but prompt for credential on launch is not set in tower job");
            }
            if (expandedScmBranch != null) {
                if (template.containsKey("ask_scm_branch_on_launch")) {
                    if (!template.getBoolean("ask_scm_branch_on_launch")) {
                        logger.println("[WARNING]: SCM Branch defined but pompt for SCM back on launch is not set in tower job");
                    }
                } else {
                    logger.println("[WARNING]: SCM Branch defined but job template does not appear to support SCM branch on launch");
                }
            }
            // Here are some more options we may want to use someday
            //    "ask_diff_mode_on_launch": false,
            //    "ask_skip_tags_on_launch": false,
            //    "ask_job_type_on_launch": false,
            //    "ask_verbosity_on_launch": false,

            myTowerConnection.setRemoveColor(removeColor);
            boolean effectiveImportWorkflowChildLogs = shouldImportWorkflowChildLogs(
                templateType, importTowerLogs);
            myTowerConnection.setGetWorkflowChildLogs(effectiveImportWorkflowChildLogs);


            if (verbose) {
                logger.println("Requesting tower to run " + templateType + " template " + expandedJobTemplate);
            }

            milestone(logger, "Launching job template: templateId=" + template.getLong("id"));
            try {
                this.myJob = myTowerConnection.launchTemplate(template.getLong("id"), expandedExtraVars, expandedLimit, expandedJobTags, expandedSkipJobTags, jobType, expandedInventory, expandedCredential, expandedScmBranch, templateType);
                templateType = this.myJob.getTemplateType();
                myTowerConnection.setGetWorkflowChildLogs(shouldImportWorkflowChildLogs(templateType, importTowerLogs));
            } catch (AnsibleTowerException e) {
                return failOperation(logger, "Unable to confirm job launch", e);
            }

            String jobURL = myTowerConnection.getJobURL(this.myJob.getJobID(), templateType);
            milestone(logger, "Job accepted by controller: jobId=" + this.myJob.getJobID());
            logger.println("[Ansible-Tower] Template Job URL: " + jobURL);

            towerResults.put("JOB_ID", Long.toString(this.myJob.getJobID()));
            towerResults.put("JOB_URL", jobURL);
            currentOutcome.setResourceUrl(jobURL);

            if (Thread.currentThread().isInterrupted()) { return this.cancelJob(logger); }
            if (async) {
                towerResults.put("job", this.myJob);
                towerResults.put("LOG_IMPORT_RESULT", JobPollingCoordinator.LOG_IMPORT_DEFERRED);
                return true;
            }

            // Preserve the existing full/vars event parsing behavior.
            if (importTowerLogs.matches("full") || importTowerLogs.matches("vars")) {
                myTowerConnection.setGetFullLogs(true);
            }
            JobPollingCoordinator.Result pollingResult;
            try {
                pollingResult = new JobPollingCoordinator(this.myJob, logger, importTowerLogs)
                    .waitForCompletion();
            } catch (InterruptedException interrupted) {
                return this.cancelJob(logger);
            } catch (AnsibleTowerException e) {
                if (Thread.currentThread().isInterrupted()) { return this.cancelJob(logger); }
                return failOperation(logger, "Failed to poll job status from Tower", e);
            }

            boolean wasSuccessful = pollingResult.isSuccessful();
            towerResults.put("LOG_IMPORT_RESULT", pollingResult.getLogImportResult());

            HashMap<String, String> jenkinsVariables;
            try {
                jenkinsVariables = this.myJob.getExports();
            } catch (AnsibleTowerException e) {
                return failOperation(logger, "Failed to get exported variables", e);
            }
            for (Map.Entry<String, String> entrySet : jenkinsVariables.entrySet()) {
                if (verbose) {
                    logger.println("Receiving exported variable '" + entrySet.getKey() + "' from Tower job");
                }
                envVars.put(entrySet.getKey(), entrySet.getValue());
                towerResults.put(entrySet.getKey(), entrySet.getValue());
            }
            // Captured failure metadata takes precedence over controller exports.
            String failureMessage = wasSuccessful ? "" : this.myJob.getFailureMessage();
            towerResults.put("JOB_FAILURE_MESSAGE", failureMessage);
            envVars.put("TOWER_JOB_FAILURE_MESSAGE", failureMessage);
            if (envVars.size() != 0) {
                Plugin envInjectPlugin = Jenkins.getInstance() != null ? Jenkins.getInstance().getPlugin("envinject") : null;
                if (envInjectPlugin != null) {
                    EnvInjectActionSetter envInjectActionSetter = new EnvInjectActionSetter(ws);
                    try {
                        envInjectActionSetter.addEnvVarsToRun(run, envVars);
                    } catch (Exception e) {
                        return fail(logger, "Unable to inject environment variables: " + e.getMessage());
                    }
                }

            }

            if (wasSuccessful) {
                milestone(logger, "Job completed: jobId=" + this.myJob.getJobID() + ", result=SUCCESS");
            } else {
                failExecution(logger, "Job completed: jobId=" + this.myJob.getJobID() + ", result=FAILED");
            }

            towerResults.put("JOB_RESULT", wasSuccessful ? "SUCCESS" : "FAILED");

            return wasSuccessful;
        } finally { currentOutcome.publish(towerResults); }
    }

    public void getJobLogs(String importTowerLogs, PrintStream logger) throws AnsibleTowerException {
        if (importTowerLogs.matches("false")) {
            return;
        }

        // If we are anything but false we have to pull the logs
        for (String event : this.myJob.getLogs()) {
            // However, if we are doing this for vars only then we don't need to display the logs
            if (!importTowerLogs.matches("vars")) {
                logger.println(event);
            }
        }
    }

    public boolean cancelJob(PrintStream logger) {
        // Cancellation owns a fresh bounded request window. The interrupted request
        // must not prevent its I/O; restore the caller's interruption on every exit.
        Thread.interrupted();
        milestone(logger, "Attempting to cancel launched Tower job");
        try {
            this.myJob.cancelJob();
            return fail(logger, "Tower job cancellation was requested after the Jenkins operation was interrupted");
        } catch (AnsibleTowerException ae) {
            return fail(logger, "Failed to cancel Tower job after interruption: " + ae.getMessage());
        } finally {
            currentOutcome.interrupted();
            if(operationResults != null) { currentOutcome.publish(operationResults); }
            Thread.currentThread().interrupt();
        }
    }

    public boolean cancelProjectSync(PrintStream logger, TowerProjectSync projectSync) {
        Thread.interrupted();
        milestone(logger, "Attempting to cancel project sync");
        try {
            projectSync.cancelSync();
            return fail(logger, "Tower project sync cancellation was requested after the Jenkins operation was interrupted");
        } catch (AnsibleTowerException ae) {
            return fail(logger, "Failed to cancel Tower project sync after interruption: " + ae.getMessage());
        } finally {
            currentOutcome.interrupted();
            if(operationResults != null) { currentOutcome.publish(operationResults); }
            Thread.currentThread().interrupt();
        }
    }

    public boolean projectSync(PrintStream logger, String towerServer, String towerCredentialsId, String projectName,
                               boolean verbose, boolean importTowerLogs, boolean removeColor, EnvVars envVars,
                               FilePath ws, Run<?, ?> run, Properties towerResults, boolean async) {
        return projectSync(logger, towerServer, towerCredentialsId, projectName, verbose, importTowerLogs,
            removeColor, envVars, ws, run, towerResults, async, TowerHttpTimeouts.DEFAULTS);
    }

    public boolean projectSync(PrintStream logger, String towerServer, String towerCredentialsId, String projectName,
                               boolean verbose, boolean importTowerLogs, boolean removeColor, EnvVars envVars,
                               FilePath ws, Run<?, ?> run, Properties towerResults, boolean async, TowerHttpTimeouts httpTimeouts) {

        beginOperation(towerResults);
        milestone(logger, "Starting project sync: server=" + towerServer + ", project=" + projectName);
        // Get our Tower connector
        AnsibleTowerGlobalConfig myConfig = new AnsibleTowerGlobalConfig();
        TowerInstallation towerConfigToRunOn = myConfig.getTowerInstallationByName(towerServer);
        if (towerConfigToRunOn == null) {
            return fail(logger, "Ansible Tower server " + towerServer + " does not exist in Jenkins configuration");
        }

        // Apply credential override if provided
        if (towerCredentialsId != null && !towerCredentialsId.equals("")) {
            towerConfigToRunOn.setTowerCredentialsId(towerCredentialsId);
        }

        towerConfigToRunOn.setRun(run);
        TowerConnector myTowerConnection = towerConfigToRunOn.getTowerConnector(httpTimeouts);
        currentOutcome = myTowerConnection.getOutcome();
        try(myTowerConnection) {
            myTowerConnection.setConsole(logger);

            myTowerConnection.setRemoveColor(removeColor);

            // Expand all of the parameters
            String expandedProject = envVars.expand(projectName);

            if (verbose) {
                if (expandedProject != null && !expandedProject.equals(projectName)) {
                    logger.println("Expanded project to " + expandedProject);
                }
            }

            // Get the project
            milestone(logger, "Resolving project: project=" + expandedProject);
            TowerProject myProject = null;
            try {
                myProject = new TowerProject(expandedProject, myTowerConnection);
            } catch (AnsibleTowerException e) {
                return failOperation(logger, "Project sync was not launched because project lookup failed", e);
            }
            milestone(logger, "Project resolved: project=" + expandedProject);

            // Make sure we can update the project
            try {
                if (!myProject.canUpdate()) {
                    return fail(logger, "The requested project cannot be synced; it may be a manual project");
                }
            } catch (AnsibleTowerException e) {
                return failOperation(logger, "Failed to check whether the project can be synced", e);
            }

            if (verbose) {
                logger.println("Requesting tower to sync " + projectName + " template " + expandedProject);
            }

            // Request a project sync
            milestone(logger, "Requesting project sync: project=" + expandedProject);
            TowerProjectSync projectSync;
            try {
                projectSync = myProject.sync();
            } catch (AnsibleTowerException e) {
                return failOperation(logger, "Unable to confirm project sync launch", e);
            }

            String syncURL = projectSync.getURL();
            milestone(logger, "Project sync accepted: syncId=" + projectSync.getID());
            logger.println("[Ansible-Tower] Project Sync URL: " + syncURL);
            towerResults.put("SYNC_ID", projectSync.getID());
            towerResults.put("SYNC_URL", syncURL);
            currentOutcome.setResourceUrl(syncURL);

            if (Thread.currentThread().isInterrupted()) { return this.cancelProjectSync(logger, projectSync); }
            // If we are async, we can just return the project sync object
            if (async) {
                towerResults.put("sync", projectSync);
                return true;
            }

            // Otherwise we can monitor the project sync
            boolean syncCompleted = false;
            while (!syncCompleted) {
                if (Thread.currentThread().isInterrupted()) {
                    return this.cancelProjectSync(logger, projectSync);
                }

                // First log any events if the user wants them
                if (importTowerLogs) {
                    try {
                        for (String event : projectSync.getLogs()) {
                            logger.println(event);
                        }
                    } catch (AnsibleTowerException e) {
                        if (Thread.currentThread().isInterrupted()) { return this.cancelProjectSync(logger, projectSync); }
                        return fail(logger, "Failed to get project sync events from Tower: " + e.getMessage());
                    }
                }
                try {
                    syncCompleted = projectSync.isComplete();
                } catch (AnsibleTowerException e) {
                    if (Thread.currentThread().isInterrupted()) { return this.cancelProjectSync(logger, projectSync); }
                    return fail(logger, "Failed to get project sync status from Tower: " + e.getMessage());
                }
                if (!syncCompleted) {
                    if (Thread.currentThread().isInterrupted()) {
                        return this.cancelProjectSync(logger, projectSync);
                    } else {
                        try {
                            Thread.sleep(3000);
                        } catch (InterruptedException ie) {
                            return this.cancelProjectSync(logger, projectSync);
                        }
                    }
                }
            }
            // One final log of events (if we want them)
            // Note, that a job can complete long before Tower has finished consuming the logs. This can cause incomplete
            //    logs within Jenkins.
            if (importTowerLogs) {
                try {
                    for (String event : projectSync.getLogs()) {
                        logger.println(event);
                    }
                } catch (AnsibleTowerException e) {
                    if (Thread.currentThread().isInterrupted()) { return this.cancelProjectSync(logger, projectSync); }
                    return fail(logger, "Failed to get final project sync events from Tower: " + e.getMessage());
                }
            }

            boolean wasSuccessful;
            try {
                wasSuccessful = projectSync.wasSuccessful();
            } catch (AnsibleTowerException e) {
                if (Thread.currentThread().isInterrupted()) { return this.cancelProjectSync(logger, projectSync); }
                return fail(logger, "Failed to get project sync completion status: " + e.getMessage());
            }
            towerResults.put("SYNC_RESULT", wasSuccessful ? "SUCCESS" : "FAILED");

            // Project sync can not export jenkins variables so we don't need to check for them here

            if (wasSuccessful) {
                milestone(logger, "Project sync completed: syncId=" + projectSync.getID() + ", result=SUCCESS");
            } else {
                failExecution(logger, "Project sync completed: syncId=" + projectSync.getID() + ", result=FAILED");
            }

            return wasSuccessful;
        } finally { currentOutcome.publish(towerResults); }
    }

    public boolean projectRevision(PrintStream logger,
                                   String towerServer, String towerCredentialsId,
                                   String projectName, String revision,
                                   boolean verbose,
                                   EnvVars envVars, FilePath ws, Run<?, ?> run, Properties towerResults) {
        return projectRevision(logger, towerServer, towerCredentialsId, projectName, revision, verbose,
            envVars, ws, run, towerResults, TowerHttpTimeouts.DEFAULTS);
    }

    public boolean projectRevision(PrintStream logger,
                                   String towerServer, String towerCredentialsId,
                                   String projectName, String revision,
                                   boolean verbose,
                                   EnvVars envVars, FilePath ws, Run<?, ?> run, Properties towerResults, TowerHttpTimeouts httpTimeouts) {

        beginOperation(towerResults);
        milestone(logger, "Starting project revision: server=" + towerServer + ", project=" + projectName);
        // Get our Tower connector
        AnsibleTowerGlobalConfig myConfig = new AnsibleTowerGlobalConfig();
        TowerInstallation towerConfigToRunOn = myConfig.getTowerInstallationByName(towerServer);
        if (towerConfigToRunOn == null) {
            return fail(logger, "Ansible Tower server " + towerServer + " does not exist in Jenkins configuration");
        }

        // Apply credential override if provided
        if (towerCredentialsId != null && !towerCredentialsId.equals("")) {
            towerConfigToRunOn.setTowerCredentialsId(towerCredentialsId);
        }

        towerConfigToRunOn.setRun(run);
        TowerConnector myTowerConnection = towerConfigToRunOn.getTowerConnector(httpTimeouts);
        currentOutcome = myTowerConnection.getOutcome();
        try(myTowerConnection) {
            myTowerConnection.setConsole(logger);

            // Expand all of the parameters
            String expandedProject = envVars.expand(projectName);
            String expandedRevision = envVars.expand(revision);

            if (verbose) {
                if (expandedProject != null && !expandedProject.equals(projectName)) {
                    logger.println("Expanded project to " + expandedProject);
                }
                if (expandedRevision != null && !expandedRevision.equals(revision)) {
                    logger.println("Expanded revision to " + expandedRevision);
                }
            }

            // Get the project (this will also validates the project exists)
            milestone(logger, "Resolving project: project=" + expandedProject);
            TowerProject myProject = null;
            try {
                myProject = new TowerProject(expandedProject, myTowerConnection);
            } catch (AnsibleTowerException e) {
                return failOperation(logger, "Project revision was not updated because project lookup failed", e);
            }
            milestone(logger, "Project resolved: project=" + expandedProject);

            if (verbose) {
                logger.println("Requesting tower to update " + expandedProject + " revision to " + expandedRevision);
            }

            // Update project revision
            milestone(logger, "Updating project revision: project=" + expandedProject);
            try {
                boolean updated = myProject.updateRevision(expandedRevision);
                if(updated) { currentOutcome.completedMutation(); milestone(logger, "Project revision updated: project=" + expandedProject); }
                return updated;
            } catch (AnsibleTowerException e) {
                return failOperation(logger, "Unable to update project revision", e);
            }
        } finally { currentOutcome.publish(towerResults); }
    }
}
