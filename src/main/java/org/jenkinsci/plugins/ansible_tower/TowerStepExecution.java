package org.jenkinsci.plugins.ansible_tower;

import java.util.Properties;
import org.jenkinsci.plugins.workflow.steps.AbstractSynchronousNonBlockingStepExecution;

/** Preserve Pipeline interruption after the operation finishes bounded cancellation and cleanup. */
abstract class TowerStepExecution extends AbstractSynchronousNonBlockingStepExecution<Properties> {
    private static final long serialVersionUID = 1L;
    private transient volatile Throwable stopCause;

    @Override
    public void stop(Throwable cause) throws Exception {
        stopCause = cause;
        super.stop(cause);
    }

    @Override
    protected final Properties run() throws Exception {
        checkInterruption();
        try {
            return runOperation();
        } finally {
            // An operation may return false or wrap an I/O exception after cancellation.
            // Neither outcome may replace the original timeout or user-abort cause.
            checkInterruption();
        }
    }

    protected abstract Properties runOperation() throws Exception;

    private void checkInterruption() throws Exception {
        Throwable cause = stopCause;
        boolean interrupted = Thread.interrupted();
        if(cause instanceof Exception) { throw (Exception) cause; }
        if(cause instanceof Error) { throw (Error) cause; }
        if(cause != null) { throw new Exception("Ansible Tower step was stopped", cause); }
        if(interrupted) { throw new InterruptedException("Ansible Tower operation was interrupted"); }
    }
}
