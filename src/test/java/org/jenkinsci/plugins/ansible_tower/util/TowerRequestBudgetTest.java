package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TowerRequestBudgetTest {
    @Test void cancellationBudgetCannotExtendItsParentDeadline() {
        AtomicLong clock=new AtomicLong();
        TowerRequestBudget parent=new TowerRequestBudget(4,clock::get);
        TowerRequestBudget child=parent.limitToMillis(10000);
        assertEquals(4000,child.remainingMillis());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(4));
        assertEquals(0,child.remainingMillis());
        TowerRequestBudget stopped=new TowerRequestBudget(120,clock::get);
        stopped.expire();
        assertEquals(0,stopped.remainingMillis());
    }
    @Test void attemptsAndBackoffConsumeTheSameMonotonicDeadline() {
        AtomicLong clock = new AtomicLong(10);
        TowerRequestBudget budget = new TowerRequestBudget(120, clock::get);
        assertEquals(120000, budget.remainingMillis());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(69));
        assertEquals(51000, budget.remainingMillis());
        assertEquals(51000, budget.timeoutMillis(120));
        clock.addAndGet(TimeUnit.SECONDS.toNanos(51));
        assertEquals(0, budget.remainingMillis());
    }

    @Test void backoffHasJitterAndAGrowingBoundWithoutAFiveAttemptCutoff() {
        TowerRequestBudget budget = new TowerRequestBudget(120);
        long[] ceilings = {2000, 4000, 8000, 16000, 30000, 30000, 30000, 30000};
        for(long ceiling : ceilings) {
            long delay = budget.nextDelayMillis();
            assertTrue(delay >= ceiling / 2 && delay <= ceiling);
        }
    }

    @Test void retryAfterSupportsSecondsDatesAndInvalidValuesWithoutOverflow() {
        assertEquals(120000, TowerRequestBudget.retryAfterMillis("120", 0));
        assertEquals(1000, TowerRequestBudget.retryAfterMillis("Thu, 01 Jan 1970 00:00:01 GMT", 0));
        assertEquals(Long.MAX_VALUE, TowerRequestBudget.retryAfterMillis(Long.toString(Long.MAX_VALUE), 0));
        assertEquals(0, TowerRequestBudget.retryAfterMillis("-1", 0));
        assertEquals(0, TowerRequestBudget.retryAfterMillis("untrusted", 0));
    }
}
