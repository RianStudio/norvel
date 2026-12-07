package app.rianstudio.norvel.ui

internal fun isHostWorkspaceClass(type: Class<*>): Boolean = type in setOf(
    DeviceAccountActivity::class.java,
    DeviceActivity::class.java,
    MemoryActivity::class.java,
    DraftTaskActivity::class.java,
    ChatActivity::class.java,
    LocalVoiceActivity::class.java,
    LocalVisionActivity::class.java,
    BackupActivity::class.java,
    HostDockActivity::class.java,
)

/**
 * Tracks started Norvel host activities in the same task so intra-app workspace
 * navigation (including opening generated drafts from the account screen) keeps
 * the foreground host account session alive until every Norvel workspace screen stops.
 */
internal class HostWorkspaceTracker<T : Any> {
    private val visible = mutableSetOf<T>()
    var active: Boolean = false
        private set

    fun hasOtherVisible(host: T): Boolean = active && visible.any { it !== host }

    fun begin(host: T): Boolean {
        if (active) return false
        visible.add(host)
        active = true
        return true
    }

    fun onStarted(page: T, sameTask: Boolean, allowed: Boolean) {
        if (active && sameTask && allowed) {
            visible.add(page)
        }
    }

    fun onStopped(page: T): Boolean = active && visible.remove(page) && visible.isEmpty()

    fun reset() {
        active = false
        visible.clear()
    }
}
