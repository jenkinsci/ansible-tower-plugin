package org.jenkinsci.plugins.ansible_tower.util;

/*
    This class represents a Tower installation
 */

import static com.cloudbees.plugins.credentials.CredentialsMatchers.instanceOf;

import com.cloudbees.plugins.credentials.common.IdCredentials;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.common.UsernamePasswordCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;

import hudson.model.Run;
import jenkins.model.Jenkins;
import jenkins.security.stapler.StaplerNotDispatchable;
import org.jenkinsci.plugins.plaincredentials.StringCredentials;
import hudson.Extension;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.model.Project;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardUsernameCredentials;
import org.kohsuke.stapler.verb.POST;

import java.util.List;
import java.util.Collections;

public class TowerInstallation extends AbstractDescribableImpl<TowerInstallation> {
    private static final long getSerialVersionUID = 1L;

    private final String towerDisplayName;
    private final String towerURL;
    private String towerApiBasePath;
    private String towerCredentialsId;
    private Integer towerReadTimeoutSeconds;
    private Integer towerRequestTimeoutSeconds;
    private boolean skipTlsVerification;
    /**
     * Retained only so Jenkins can load configuration written by older plugin versions.
     * This legacy flag is ignored. A new explicit opt-in prevents silent TLS downgrades on upgrade.
     */
    @Deprecated
    private final boolean towerTrustCert;
    private final boolean enableDebugging;
    private Run run;

    @DataBoundConstructor
    public TowerInstallation(String towerDisplayName, String towerURL, String towerApiBasePath, String towerCredentialsId, boolean towerTrustCert, boolean enableDebugging) {
        this.towerDisplayName = towerDisplayName;
        this.towerCredentialsId = towerCredentialsId;
        this.towerURL = towerURL;
        this.towerApiBasePath = TowerConnector.normalizeApiBasePath(towerApiBasePath);
        this.towerTrustCert = towerTrustCert;
        this.enableDebugging = enableDebugging;
    }

    public TowerInstallation(String towerDisplayName, String towerURL, String towerCredentialsId, boolean towerTrustCert, boolean enableDebugging) {
        this(towerDisplayName, towerURL, TowerConnector.API_BASE_PATH_LEGACY, towerCredentialsId, towerTrustCert, enableDebugging);
    }

    public String getTowerDisplayName() {
        return this.towerDisplayName;
    }

    public String getTowerURL() {
        return this.towerURL;
    }

    public String getTowerApiBasePath() {
        return TowerConnector.normalizeApiBasePath(this.towerApiBasePath);
    }

    public String getTowerCredentialsId() {
        return this.towerCredentialsId;
    }

    public int getTowerReadTimeoutSeconds() {
        return towerReadTimeoutSeconds == null ? TowerConnector.DEFAULT_READ_TIMEOUT_SECONDS : towerReadTimeoutSeconds;
    }

    @DataBoundSetter
    public void setTowerReadTimeoutSeconds(int towerReadTimeoutSeconds) {
        this.towerReadTimeoutSeconds = TowerConnector.validateReadTimeoutSeconds(towerReadTimeoutSeconds);
    }

    public Integer getTowerRequestTimeoutSeconds() { return towerRequestTimeoutSeconds; }
    @DataBoundSetter
    public void setTowerRequestTimeoutSeconds(Object value) {
        towerRequestTimeoutSeconds = TowerHttpTimeouts.validateSeconds("towerRequestTimeoutSeconds", value);
    }

    @Deprecated
    public boolean getTowerTrustCert() {
        return this.towerTrustCert;
    }

    public boolean getEnableDebugging() {
        return this.enableDebugging;
    }

    public boolean getSkipTlsVerification() { return skipTlsVerification; }

    @DataBoundSetter
    public void setSkipTlsVerification(boolean skipTlsVerification) {
        this.skipTlsVerification = skipTlsVerification;
    }

    public void setTowerCredentialsId(String towerCredentialsId) {
        this.towerCredentialsId = towerCredentialsId;
    }

    public void setRun(Run run) {
        this.run = run;
    }

    public TowerConnector getTowerConnector() {
        return TowerInstallation.getTowerConnectorStatic(this.towerURL, this.towerCredentialsId, this.towerTrustCert,
                this.enableDebugging, this.run, this.getTowerApiBasePath(), new TowerHttpTimeouts(null, null, getTowerReadTimeoutSeconds(), towerRequestTimeoutSeconds), skipTlsVerification);
    }

    public TowerConnector getTowerConnector(TowerHttpTimeouts httpTimeouts) {
        return getTowerConnectorStatic(towerURL, towerCredentialsId, towerTrustCert, enableDebugging,
            run, getTowerApiBasePath(), (httpTimeouts == null ? TowerHttpTimeouts.DEFAULTS : httpTimeouts)
                .withReadTimeoutDefault(getTowerReadTimeoutSeconds()).withRequestTimeoutDefault(towerRequestTimeoutSeconds), skipTlsVerification);
    }

    public static TowerConnector getTowerConnectorStatic(String towerURL, String towerCredentialsId, boolean trustCert,
                                                         boolean enableDebugging, Run run) {
        return getTowerConnectorStatic(towerURL, towerCredentialsId, trustCert, enableDebugging, run, TowerConnector.API_BASE_PATH_LEGACY);
    }

    public static TowerConnector getTowerConnectorStatic(String towerURL, String towerCredentialsId, boolean trustCert,
                                                         boolean enableDebugging, Run run, String towerApiBasePath) {
        return getTowerConnectorStatic(towerURL, towerCredentialsId, trustCert, enableDebugging, run,
            towerApiBasePath, TowerConnector.DEFAULT_READ_TIMEOUT_SECONDS);
    }

    public static TowerConnector getTowerConnectorStatic(String towerURL, String towerCredentialsId, boolean trustCert,
                                                         boolean enableDebugging, Run run, String towerApiBasePath,
                                                         int towerReadTimeoutSeconds) {
        return getTowerConnectorStatic(towerURL, towerCredentialsId, trustCert, enableDebugging, run,
            towerApiBasePath, new TowerHttpTimeouts(null, null,
                TowerConnector.validateReadTimeoutSeconds(towerReadTimeoutSeconds)));
    }

    public static TowerConnector getTowerConnectorStatic(String towerURL, String towerCredentialsId, boolean trustCert,
            boolean enableDebugging, Run run, String towerApiBasePath, TowerHttpTimeouts httpTimeouts) {
        return getTowerConnectorStatic(towerURL, towerCredentialsId, trustCert, enableDebugging, run,
            towerApiBasePath, httpTimeouts, false);
    }

    private static TowerConnector getTowerConnectorStatic(String towerURL, String towerCredentialsId, boolean trustCert,
            boolean enableDebugging, Run run, String towerApiBasePath, TowerHttpTimeouts httpTimeouts,
            boolean skipTlsVerification) {
        String username = null;
        String password = null;
        String oauth_token = null;
        if (towerCredentialsId != null && !towerCredentialsId.trim().isEmpty()) {
            StandardUsernamePasswordCredentials credentials = findCredential(
                towerCredentialsId, StandardUsernamePasswordCredentials.class, run);
            if(credentials != null) {
                username = credentials.getUsername();
                password = credentials.getPassword().getPlainText();
            }
            StringCredentials secret = findCredential(towerCredentialsId, StringCredentials.class, run);
            if(secret != null) {
                oauth_token = secret.getSecret().getPlainText();
            }
        }
        TowerConnector testConnector = new TowerConnector(towerURL, username, password, oauth_token, trustCert, enableDebugging, towerApiBasePath, httpTimeouts, skipTlsVerification);
        return testConnector;
    }
    
    private static <C extends IdCredentials> C findCredential(String id, Class<C> type, Run run) {
        if(run != null) {
            // The credentials plugin resolves credential parameters and enforces USE_OWN/USE_ITEM.
            return CredentialsProvider.findCredentialById(id, type, run, Collections.emptyList());
        }
        // Global configuration and Test Connection have no build parameter context.
        for(C credential : CredentialsProvider.lookupCredentials(type)) {
            if(credential.getId().equals(id)) {
                return credential;
            }
        }
        return null;
    }

    @Extension
    public static class TowerInstallationDescriptor extends Descriptor<TowerInstallation> {

        /** Retained for callers compiled before configurable read timeouts were added. */
        @Deprecated
        @StaplerNotDispatchable
        public FormValidation doTestTowerConnection(String towerURL, String towerApiBasePath,
                String towerCredentialsId, boolean enableDebugging) {
            return doTestTowerConnection(towerURL, towerApiBasePath, towerCredentialsId, null, enableDebugging);
        }

        @Deprecated
        @StaplerNotDispatchable
        public FormValidation doTestTowerConnection(String towerURL, String towerApiBasePath,
                String towerCredentialsId, String towerReadTimeoutSeconds, boolean enableDebugging) {
            return doTestTowerConnection(towerURL, towerApiBasePath, towerCredentialsId, towerReadTimeoutSeconds,
                null, enableDebugging);
        }

        @Deprecated
        @StaplerNotDispatchable
        public FormValidation doTestTowerConnection(String towerURL, String towerApiBasePath,
                String towerCredentialsId, String towerReadTimeoutSeconds, String towerRequestTimeoutSeconds,
                boolean enableDebugging) {
            return doTestTowerConnection(towerURL, towerApiBasePath, towerCredentialsId, towerReadTimeoutSeconds,
                towerRequestTimeoutSeconds, enableDebugging, false);
        }

        // This requires a POST method to protect from CSFR
        @POST
        public FormValidation doTestTowerConnection(
                @QueryParameter("towerURL") final String towerURL,
                @QueryParameter("towerApiBasePath") final String towerApiBasePath,
                @QueryParameter("towerCredentialsId") final String towerCredentialsId,
                @QueryParameter("towerReadTimeoutSeconds") final String towerReadTimeoutSeconds,
                @QueryParameter("towerRequestTimeoutSeconds") final String towerRequestTimeoutSeconds,
                @QueryParameter("enableDebugging") final boolean enableDebugging,
                @QueryParameter("skipTlsVerification") final boolean skipTlsVerification
        ) {
            // Also, validate that we are an Administrator
            Jenkins.getInstance().checkPermission(Jenkins.ADMINISTER);
            TowerLogger.writeMessage("Testing Tower connection: url=" + towerURL
                + ", debugging=" + enableDebugging);
            try {
                int readTimeout = parseReadTimeoutSeconds(towerReadTimeoutSeconds);
                TowerConnector testConnector = TowerInstallation.getTowerConnectorStatic(towerURL, towerCredentialsId,
                    false, enableDebugging, null, towerApiBasePath, new TowerHttpTimeouts(null, null, readTimeout,
                        TowerHttpTimeouts.validateSeconds("towerRequestTimeoutSeconds", towerRequestTimeoutSeconds)), skipTlsVerification);
                testConnector.testConnection();
                return skipTlsVerification
                    ? FormValidation.warning("Connection succeeded with Force Trust Cert enabled: HTTPS certificate and hostname verification is disabled")
                    : FormValidation.ok("Success");
            } catch (Exception e) {
                return FormValidation.error(e.getMessage());
            }
        }

        public FormValidation doCheckTowerReadTimeoutSeconds(@QueryParameter String value) {
            try {
                parseReadTimeoutSeconds(value);
                return FormValidation.ok();
            } catch(IllegalArgumentException invalidTimeout) {
                return FormValidation.error(invalidTimeout.getMessage());
            }
        }

        private static int parseReadTimeoutSeconds(String value) {
            if(value == null || value.trim().isEmpty()) {
                return TowerConnector.DEFAULT_READ_TIMEOUT_SECONDS;
            }
            try {
                return TowerConnector.validateReadTimeoutSeconds(Integer.parseInt(value.trim()));
            } catch(NumberFormatException invalidNumber) {
                throw new IllegalArgumentException("HTTP read timeout must be a whole number between 1 and "
                    + TowerConnector.MAX_READ_TIMEOUT_SECONDS + " seconds", invalidNumber);
            }
        }

        // This requires a POST method to protect from CSFR
        @POST
        public ListBoxModel doFillTowerCredentialsIdItems(@AncestorInPath Project project) {
            // Also, validate that we are an Administrator
            Jenkins.getInstance().checkPermission(Jenkins.ADMINISTER);
            return new StandardListBoxModel().withEmptySelection().withMatching(
                    instanceOf(UsernamePasswordCredentials.class),
                    CredentialsProvider.lookupCredentials(StandardUsernameCredentials.class, project)
            ).withMatching(
                    instanceOf(StringCredentials.class),
                    CredentialsProvider.lookupCredentials(StringCredentials.class, project)
            );
        }

        public ListBoxModel doFillTowerApiBasePathItems() {
            ListBoxModel items = new ListBoxModel();
            items.add("Tower/AWX Legacy (/api/v2)", TowerConnector.API_BASE_PATH_LEGACY);
            items.add("AAP 2.5+ Controller (/api/controller/v2)", TowerConnector.API_BASE_PATH_AAP_CONTROLLER);
            return items;
        }

        @Override
        public String getDisplayName() {
            return "Tower Installation";
        }
    }
}
