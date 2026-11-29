package org.jenkinsci.plugins.ansible_tower;

import static org.junit.jupiter.api.Assertions.*;

import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.Result;
import hudson.tasks.Builder;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jenkinsci.plugins.structs.describable.DescribableModel;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class FreestyleInterruptionTest {
    @Test void workflowAbortStopsFollowingBuilders(JenkinsRule j) throws Exception { abort(j, "workflow"); }
    @Test void syncAbortStopsFollowingBuilders(JenkinsRule j) throws Exception { abort(j, "sync"); }
    @Test void revisionAbortStopsFollowingBuilders(JenkinsRule j) throws Exception { abort(j, "revision"); }

    private void abort(JenkinsRule j, String operation) throws Exception {
        try(var f = new PipelineInterruptionTest.Fixture(j, operation, 202)) {
            var p = j.createFreeStyleProject();
            Builder step;
            if(operation.equals("sync")) {
                step = new DescribableModel<>(AnsibleTowerProjectSyncFreestyle.class)
                    .instantiate(Map.of("towerServer", "tower", "project", "12"));
            } else if(operation.equals("revision")) {
                step = new DescribableModel<>(AnsibleTowerProjectRevisionFreestyle.class)
                    .instantiate(Map.of("towerServer", "tower", "project", "12", "revision", "main"));
            } else {
                step = new DescribableModel<>(AnsibleTower.class).instantiate(Map.of(
                    "towerServer", "tower", "jobTemplate", "1", "jobType", "run", "templateType", "workflow"));
            }
            AtomicBoolean downstream = new AtomicBoolean();
            p.getBuildersList().add(step);
            p.getBuildersList().add(new TestBuilder() {
                @Override public boolean perform(AbstractBuild<?,?> build, Launcher launcher, BuildListener listener) {
                    downstream.set(true);
                    return true;
                }
            });
            var b = p.scheduleBuild2(0).waitForStart();
            assertTrue(f.entered.await(30, TimeUnit.SECONDS));
            assertNotNull(b.getExecutor());
            b.getExecutor().interrupt(Result.ABORTED);
            j.waitForCompletion(b);
            j.assertBuildStatus(Result.ABORTED, b);
            assertFalse(downstream.get());
            assertEquals(operation.equals("revision") ? 0 : 1, f.cancelPosts.get());
            assertEquals(1, f.mutations.get());
        }
    }
}
