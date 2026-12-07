package app.rianstudio.norvel.ui

import android.app.Activity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostWorkspaceTrackerTest {
    private class FakePage

    @Test fun openingGeneratedDraftKeepsHostSessionAliveAndTearsDownWhenLeavingApp() {
        val tracker = HostWorkspaceTracker<FakePage>()
        val host = FakePage()
        val draftTask = FakePage()

        assertFalse(tracker.hasOtherVisible(host))
        assertTrue(tracker.begin(host))
        assertFalse("re-entering must not re-register callbacks", tracker.begin(host))

        tracker.onStarted(draftTask, sameTask = true, allowed = isHostWorkspaceClass(DraftTaskActivity::class.java))
        assertTrue(tracker.hasOtherVisible(host))
        assertFalse("host stop while DraftTaskActivity is visible must keep session", tracker.onStopped(host))
        assertTrue(tracker.hasOtherVisible(host))

        tracker.onStarted(host, sameTask = true, allowed = isHostWorkspaceClass(DeviceAccountActivity::class.java))
        assertFalse("backing from DraftTaskActivity to host must keep session", tracker.onStopped(draftTask))
        assertFalse(tracker.hasOtherVisible(host))

        assertTrue("leaving host to Home or lockscreen must stop tracking", tracker.onStopped(host))
        tracker.reset()
        assertFalse(tracker.active)
    }

    @Test fun leavingDraftTaskForExternalOrDifferentTaskTriggersTeardown() {
        val tracker = HostWorkspaceTracker<FakePage>()
        val host = FakePage()
        val draftTask = FakePage()
        val externalApp = FakePage()
        val otherTaskPage = FakePage()

        assertTrue(tracker.begin(host))
        tracker.onStarted(draftTask, sameTask = true, allowed = isHostWorkspaceClass(DraftTaskActivity::class.java))
        assertFalse(tracker.onStopped(host))

        tracker.onStarted(externalApp, sameTask = true, allowed = isHostWorkspaceClass(Activity::class.java))
        tracker.onStarted(otherTaskPage, sameTask = false, allowed = isHostWorkspaceClass(MemoryActivity::class.java))
        assertTrue("stopping last allowed host page must tear down foreground session", tracker.onStopped(draftTask))
    }

    @Test fun inactiveTrackerIgnoresStrayLifecycleEventsAndAllowlistMatchesHostPages() {
        val tracker = HostWorkspaceTracker<FakePage>()
        val page = FakePage()
        tracker.onStarted(page, sameTask = true, allowed = true)
        assertFalse(tracker.active)
        assertFalse(tracker.onStopped(page))

        for (allowed in listOf(
            DeviceAccountActivity::class.java,
            DeviceActivity::class.java,
            MemoryActivity::class.java,
            DraftTaskActivity::class.java,
            ChatActivity::class.java,
            LocalVoiceActivity::class.java,
            LocalVisionActivity::class.java,
            BackupActivity::class.java,
        )) {
            assertTrue("expected allowed host class ${allowed.simpleName}", isHostWorkspaceClass(allowed))
        }
        assertFalse(isHostWorkspaceClass(Activity::class.java))
    }
}
