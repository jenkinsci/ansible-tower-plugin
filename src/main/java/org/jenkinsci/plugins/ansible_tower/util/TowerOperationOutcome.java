package org.jenkinsci.plugins.ansible_tower.util;

import java.time.Instant;
import java.util.Properties;

/** AAP execution state is independent of whether Jenkins can currently observe it. */
public final class TowerOperationOutcome implements java.io.Serializable {
    private static final long serialVersionUID = 1L;
    public enum State { NOT_LAUNCHED, ACCEPTED, COMPLETED, UNKNOWN }
    public enum Error { NONE, TRANSPORT, HTTP, AUTH, VALIDATION, INTEGRATION, INTERRUPTED }

    private State state = State.NOT_LAUNCHED;
    private Error error = Error.NONE;
    private String status = "";
    private String observedAt = "";
    private String resourceType = "";
    private long resourceId;
    private String resourceUrl = "";

    synchronized void accepted(long id, String type) {
        resourceId = id;
        resourceType = type;
        state = State.ACCEPTED;
        error = Error.NONE;
    }

    synchronized void observed(String value, boolean terminal) {
        status = value;
        observedAt = Instant.now().toString();
        state = terminal ? State.COMPLETED : State.ACCEPTED;
        error = Error.NONE;
    }

    synchronized void failure(Error value, boolean uncertainMutation) {
        error = value;
        if(state == State.ACCEPTED || uncertainMutation) { state = State.UNKNOWN; }
    }

    public synchronized void setResourceUrl(String value) { resourceUrl = value; }

    public synchronized void interrupted() { failure(Error.INTERRUPTED, false); }

    public synchronized void completedMutation() { state = State.COMPLETED; error = Error.NONE; }

    public synchronized void integrationFailure() {
        if(error == Error.NONE) { failure(Error.INTEGRATION, false); }
    }

    public synchronized void publish(Properties result) {
        result.setProperty("OPERATION_STATE", state.name());
        result.setProperty("ERROR_TYPE", error.name());
        result.setProperty("AAP_STATUS", status);
        result.setProperty("LAST_STATUS_AT", observedAt);
        if(resourceId > 0) {
            if("project_sync".equals(resourceType)) { result.put("SYNC_ID", Long.valueOf(resourceId)); }
            else { result.setProperty("JOB_ID", Long.toString(resourceId)); }
            result.setProperty("RESOURCE_TYPE", resourceType);
            if(!resourceUrl.isEmpty()) { result.setProperty("project_sync".equals(resourceType) ? "SYNC_URL" : "JOB_URL", resourceUrl); }
        }
    }
}
