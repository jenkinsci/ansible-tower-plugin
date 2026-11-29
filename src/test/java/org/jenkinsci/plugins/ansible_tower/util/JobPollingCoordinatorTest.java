package org.jenkinsci.plugins.ansible_tower.util;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Vector;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerException;
import org.jenkinsci.plugins.ansible_tower.exceptions.AnsibleTowerTransientException;
import org.junit.jupiter.api.Test;

class JobPollingCoordinatorTest {

    @Test
    void transientLogsDoNotBlockStatusAndRecoverDuringFinalImport() throws Exception {
        FakeOperations operations = new FakeOperations(
            Arrays.asList(running(), running(), completed(false)), 2);

        JobPollingCoordinator.Result result = coordinator(operations, "full").waitForCompletion();

        assertThat(result.isSuccessful(), is(true));
        assertThat(result.getLogImportResult(), is(JobPollingCoordinator.LOG_IMPORT_SUCCESS));
        assertThat(operations.statusCalls, is(3));
        assertThat(operations.logCalls, is(3));
    }

    @Test
    void exhaustedLogImportDoesNotChangeSuccessfulAapResult() throws Exception {
        FakeOperations operations = new FakeOperations(
            Arrays.asList(running(), completed(false)), Integer.MAX_VALUE);

        JobPollingCoordinator.Result result = coordinator(operations, "full").waitForCompletion();

        assertThat(result.isSuccessful(), is(true));
        assertThat(result.getLogImportResult(), is(JobPollingCoordinator.LOG_IMPORT_PARTIAL));
        assertThat(operations.statusCalls, is(2));
        assertThat(operations.logCalls, is(4));
    }

    @Test
    void varsModeAlsoReturnsPartialWhenFinalEventsAreUnavailable() throws Exception {
        FakeOperations operations = new FakeOperations(
            Arrays.asList(completed(false)), Integer.MAX_VALUE);

        JobPollingCoordinator.Result result = coordinator(operations, "vars").waitForCompletion();

        assertThat(result.isSuccessful(), is(true));
        assertThat(result.getLogImportResult(), is(JobPollingCoordinator.LOG_IMPORT_PARTIAL));
    }

    @Test
    void disabledLogsAreSkippedWithoutCallingLogEndpoint() throws Exception {
        FakeOperations operations = new FakeOperations(
            Arrays.asList(running(), completed(false)), 0);

        JobPollingCoordinator.Result result = coordinator(operations, "false").waitForCompletion();

        assertThat(result.getLogImportResult(), is(JobPollingCoordinator.LOG_IMPORT_SKIPPED));
        assertThat(operations.logCalls, is(0));
    }

    @Test
    void aapFailureIsReturnedAsJobFailure() throws Exception {
        FakeOperations operations = new FakeOperations(Arrays.asList(completed(true)), 0);

        JobPollingCoordinator.Result result = coordinator(operations, "false").waitForCompletion();

        assertThat(result.isSuccessful(), is(false));
    }

    @Test
    void exhaustedTransportBudgetIsNotRetriedByTheCoordinator() {
        FakeOperations operations = new FakeOperations(new ArrayList<TowerJobStatus>(), 0);
        operations.statusFailures = Integer.MAX_VALUE;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        JobPollingCoordinator coordinator = coordinator(operations, "false", output);

        assertThrows(AnsibleTowerTransientException.class, coordinator::waitForCompletion);
        assertThat(operations.statusCalls, is(1));
        assertThat(output.toString(), containsString("HTTP recovery could not confirm job status"));
    }

    @Test
    void validStatusContinuesPollingWithoutConsumingARecoveryBudget() throws Exception {
        FakeOperations operations = new FakeOperations(Arrays.asList(running(), running(), completed(false)), 0);
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        JobPollingCoordinator.Result result = coordinator(operations, "false", output).waitForCompletion();

        assertThat(result.isSuccessful(), is(true));
        assertThat(operations.statusCalls, is(3));

    }

    @Test
    void seventySecondJobStaysWithinExpectedRequestBudget() throws Exception {
        List<TowerJobStatus> statuses = new ArrayList<TowerJobStatus>();
        for(int i = 0; i < 14; i++) { statuses.add(running()); }
        statuses.add(completed(false));
        FakeOperations operations = new FakeOperations(statuses, 0);

        JobPollingCoordinator.Result result = coordinator(operations, "full").waitForCompletion();

        assertThat(result.isSuccessful(), is(true));
        assertThat(operations.statusCalls, is(15));
        assertThat(operations.logCalls, is(8));
    }

    @Test
    void slowExhaustedTransportDoesNotReceiveANewDeadlineFromTheCoordinator() {
        FakeClock clock = new FakeClock();
        List<Long> requests = new ArrayList<>();
        JobPollingCoordinator.JobOperations operations = new JobPollingCoordinator.JobOperations() {
            @Override public TowerJobStatus pollStatus() throws AnsibleTowerException {
                requests.add(clock.currentTimeMillis());
                clock.sleep(120000L);
                throw new AnsibleTowerTransientException("HTTP deadline exhausted", new java.net.SocketTimeoutException());
            }
            @Override public Vector<String> pollLogs() { throw new AssertionError("Logs disabled"); }
        };
        JobPollingCoordinator coordinator = new JobPollingCoordinator(operations,
            new PrintStream(new ByteArrayOutputStream()), "false", clock, new TowerLogger());
        assertThrows(AnsibleTowerTransientException.class, coordinator::waitForCompletion);
        assertThat(requests, is(Arrays.asList(0L)));
        assertThat(clock.currentTimeMillis(), is(120000L));
    }

    @Test
    void logBackoffStartsAfterSlowFailuresWhileStatusPollingContinues() throws Exception {
        FakeClock clock = new FakeClock();
        List<Long> logRequests = new ArrayList<>();
        JobPollingCoordinator.JobOperations operations = new JobPollingCoordinator.JobOperations() {
            @Override
            public TowerJobStatus pollStatus() {
                return clock.currentTimeMillis() >= 150000L ? completed(false) : running();
            }

            @Override
            public Vector<String> pollLogs() throws AnsibleTowerException {
                logRequests.add(clock.currentTimeMillis());
                if(logRequests.size() <= 3) {
                    clock.sleep(30000L);
                    throw new AnsibleTowerTransientException("read timed out", new java.net.SocketTimeoutException());
                }
                return new Vector<>();
            }
        };
        JobPollingCoordinator.Result result = new JobPollingCoordinator(operations,
            new PrintStream(new ByteArrayOutputStream()), "full", clock, new TowerLogger()).waitForCompletion();

        assertThat(result.isSuccessful(), is(true));
        assertThat(result.getLogImportResult(), is(JobPollingCoordinator.LOG_IMPORT_SUCCESS));
        assertThat(logRequests.subList(0, 3), is(Arrays.asList(0L, 40000L, 90000L)));
        assertThat(logRequests.get(3), is(150000L));
    }

    private static JobPollingCoordinator coordinator(FakeOperations operations, String mode) {
        return coordinator(operations, mode, new ByteArrayOutputStream());
    }

    private static JobPollingCoordinator coordinator(FakeOperations operations, String mode,
            ByteArrayOutputStream output) {
        return new JobPollingCoordinator(operations, new PrintStream(output), mode,
            new FakeClock(), new TowerLogger());
    }

    private static TowerJobStatus running() {
        return new TowerJobStatus(false, false);
    }

    private static TowerJobStatus completed(boolean failed) {
        return new TowerJobStatus(true, failed);
    }

    private static final class FakeClock implements JobPollingCoordinator.Clock {
        private long now;

        @Override
        public long currentTimeMillis() {
            return now;
        }

        @Override
        public void sleep(long milliseconds) {
            now += milliseconds;
        }
    }

    private static final class FakeOperations implements JobPollingCoordinator.JobOperations {
        private final List<TowerJobStatus> statuses;
        private final int transientLogFailures;
        private int statusFailures;
        private int statusCalls;
        private int logCalls;

        FakeOperations(List<TowerJobStatus> statuses, int transientLogFailures) {
            this.statuses = statuses;
            this.transientLogFailures = transientLogFailures;
        }

        @Override
        public TowerJobStatus pollStatus() throws AnsibleTowerException {
            statusCalls++;
            if(statusCalls <= statusFailures) {
                throw new AnsibleTowerTransientException("gateway unavailable", 503);
            }
            return statuses.get(Math.min(statusCalls - statusFailures - 1, statuses.size() - 1));
        }

        @Override
        public Vector<String> pollLogs() throws AnsibleTowerException {
            logCalls++;
            if(logCalls <= transientLogFailures) {
                throw new AnsibleTowerTransientException("gateway unavailable", 502);
            }
            Vector<String> events = new Vector<String>();
            events.add("event " + logCalls);
            return events;
        }
    }
}
