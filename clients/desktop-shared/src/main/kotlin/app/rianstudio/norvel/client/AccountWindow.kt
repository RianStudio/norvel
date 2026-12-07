package app.rianstudio.norvel.client

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ExecutionException
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingWorker
import javax.swing.Timer
import javax.swing.WindowConstants
import kotlinx.coroutines.runBlocking
import app.rianstudio.norvel.core.account.AccountMemoryKeys
import app.rianstudio.norvel.core.account.AccountApi
import app.rianstudio.norvel.core.account.AccountDevice
import app.rianstudio.norvel.core.account.AccountFailure
import app.rianstudio.norvel.core.account.DeviceConfirmation
import app.rianstudio.norvel.core.account.DeviceDetail

internal class AccountWindow {
    init { useReadableDesktopFonts() }

    private val frame = JFrame("Norvel")
    private val origin = AccountWindow::class.java.getResourceAsStream("/norvel/account-origin.txt")
        ?.bufferedReader()?.use { it.readText().trim() }.orEmpty()
    private val username = JTextField(24).apply { name = "username" }
    private val password = JPasswordField(24).apply { name = "password" }
    private val content = JPanel(BorderLayout())
    private val feedback = JLabel().apply { foreground = errorInk }
    private var api: AccountApi? = null
    private var worker: SwingWorker<*, *>? = null
    private var signedIn = false
    private var devices = emptyList<AccountDevice>()
    private var selected: DeviceDetail? = null
    private var keys: AccountMemoryKeys? = null
    private var memory: AccountMemoryCommands? = null
    private var page: MemoryPage? = null
    private var record: MemoryRecord? = null
    private var cursor: String? = null
    private data class Pending(val mutation: MemoryMutation, val id: String, val marker: DesktopReview.Handle)
    private val draft = JTextArea(2, 24).apply { name = "memoryDraft"; lineWrap = true; wrapStyleWord = true }
    private var pending: Pending? = null
    private var confirmingDelete = false
    private var receipt: MutationReceipt? = null
    private val memoryTimer = Timer(4_000) { verifyMemory() }.apply { isRepeats = false }
    private val confirmationTimer = Timer(4_000) {
        selected?.let { if (it.confirmation == DeviceConfirmation.Pending && worker == null) showDevice(it.device) }
    }.apply { isRepeats = false }

    init {
        frame.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        frame.minimumSize = Dimension(470, 390)
        frame.size = Dimension(640, 500)
        frame.setLocationByPlatform(true)
        content.isOpaque = false
        frame.contentPane = JPanel(BorderLayout(0, 16)).apply {
            background = Color.WHITE
            border = BorderFactory.createEmptyBorder(24, 28, 24, 28)
            add(column(JLabel("Norvel").apply { font = font.deriveFont(Font.BOLD, 26f) }, feedback), BorderLayout.NORTH)
            add(JScrollPane(content).apply { border = null; viewport.background = Color.WHITE }, BorderLayout.CENTER)
        }
        password.addActionListener { signIn() }
        val lifecycle = object : WindowAdapter() {
            override fun windowLostFocus(e: WindowEvent) = reset()
            override fun windowClosed(e: WindowEvent) = reset()
        }
        frame.addWindowFocusListener(lifecycle)
        frame.addWindowListener(lifecycle)
        render()
    }

    fun show() { frame.isVisible = true }

    private fun label(text: String) = JLabel(text).apply { putClientProperty("html.disable", true) }

    private fun button(text: String, action: () -> Unit) = JButton().apply {
        putClientProperty("html.disable", true)
        this.text = text
        isEnabled = worker == null
        addActionListener { action() }
    }

    private fun render() {
        val controls = mutableListOf<JComponent>()
        if (!signedIn) {
            username.isEnabled = worker == null
            password.isEnabled = worker == null
            controls += label("Sign in to Norvel")
            controls += label("Username").apply { labelFor = username }
            controls += username
            controls += label("Password").apply { labelFor = password }
            controls += password
            controls += button("Sign In", ::signIn).apply {
                background = primary
                foreground = Color.WHITE
                isEnabled = isEnabled && origin.isNotEmpty()
            }
            if (origin.isEmpty()) controls += label("Account server is not configured in this build.")
        } else {
            controls += label(username.text)
            val detail = selected
            if (detail == null) {
                controls += label("My Devices")
                if (devices.isEmpty() && worker == null && feedback.text.isNullOrEmpty()) controls += label("No devices registered to this account")
                devices.forEach { device -> controls += button("${device.name} · ${status(device)}") { showDevice(device) } }
                controls += button("Refresh Devices", ::refresh)
            } else if (memory != null) {
                controls += label(detail.device.name)
                controls += memoryControls(checkNotNull(memory))
                controls += button("Back to Device Status") { clearMemory(); render() }
            } else {
                controls += label(detail.device.name)
                controls += label(status(detail.device))
                detail.lastSeen?.let { controls += label("Last seen  " + DateFormat.getDateTimeInstance().format(Date.from(it))) }
                controls += label("Device ID  ${detail.device.id}")
                detail.confirmation?.let { controls += label(it.description()) }
                if (detail.device.online) controls += button("View Device Memories") { openMemory(detail.device) }
                if (detail.canRequestConfirmation) {
                    controls += button("Request Device Confirmation") { showDevice(detail.device, confirm = true) }
                }
                controls += button("Refresh Device Status") { showDevice(detail.device) }
                controls += button("Back to Devices") { selected = null; feedback.text = ""; render() }
            }
            controls += button("Sign Out") {
                val current = checkNotNull(api)
                run({ current.logout() }) { reset() }
            }
        }
        if (worker != null) controls += label("Contacting account service…")
        content.removeAll()
        content.add(column(*controls.toTypedArray()), BorderLayout.NORTH)
        content.revalidate()
        content.repaint()
        if (memory == null && selected?.confirmation == DeviceConfirmation.Pending && worker == null && feedback.text.isNullOrEmpty()) {
            confirmationTimer.restart()
        } else {
            confirmationTimer.stop()
        }
    }

    private fun memoryControls(commands: AccountMemoryCommands): List<JComponent> {
        val controls = mutableListOf<JComponent>()
        val marker = DesktopReview.accountDevice(commands.access.deviceId)
        receipt?.let { controls += label("Device receipt · Revision " + it.revision) }
        if (pending != null) {
            controls += button("Confirm with Original Request", ::submitPending)
            return controls
        }
        val item = record
        if (item != null) {
            controls += JTextArea(item.content).apply { isEditable = false; lineWrap = true; wrapStyleWord = true }
            controls += label("Revision " + item.revision)
            controls += label("Record ID  " + item.id)
            if (confirmingDelete) {
                controls += label("Delete this device memory?")
                controls += button("Cancel") { confirmingDelete = false; render() }
                controls += button("Confirm Delete") { changeMemory(MemoryMutation.Delete(item.id)) }
            } else if (!marker.isRequired()) {
                controls += button("Delete Memory") { confirmingDelete = true; render() }
            }
            controls += button("Back to Memories") { listMemories(cursor) }
        } else {
            val result = page ?: return controls
            if (result.records.isEmpty()) controls += label("No memories on this device")
            result.records.forEach { row -> controls += button(row.content.take(100)) { readMemory(row.id) } }
            result.next?.let { token -> controls += button("Next Page") { listMemories(token) } }
            controls += button(if (cursor == null) "Refresh Memories" else "Back to First Page") { listMemories(null) }
            if (marker.isRequired()) {
                controls += label("Please review the previous change on the source device first.")
                controls += button("I Have Reviewed on Source Device") { run({ marker.open().use { it.clear() } }) {} }
            } else {
                controls += label("New memory content").apply { labelFor = draft }
                controls += draft
                controls += button("Save to Device") {
                    val text = validMemoryDraft(draft.text)
                    if (text == null) feedback.text = "Enter 1 to 4,096 bytes of memory content."
                    else changeMemory(MemoryMutation.Create(text))
                }
            }
        }
        return controls
    }

    private fun changeMemory(mutation: MemoryMutation) {
        val commands = checkNotNull(memory)
        val review = DesktopReview.accountDevice(commands.access.deviceId)
        draft.text = ""
        confirmingDelete = false
        receipt = null
        run({ runBlocking { commands.prepare(mutation) } }) { id ->
            try {
                val marker = review.open()
                try {
                    check(!marker.isRequired())
                    marker.record()
                    pending = Pending(mutation, id, marker)
                } finally {
                    if (pending?.marker !== marker) marker.close()
                }
                page = null
                record = null
                submitPending()
            } catch (_: Exception) {
                feedback.text = "Please review the previous change and check local storage or another window."
            }
        }
    }

    private fun submitPending() {
        val request = pending ?: return
        val commands = checkNotNull(memory)
        val current = checkNotNull(api)
        run({
            check(current.currentMemory(commands.access.id) == commands.access)
            runBlocking { commands.commit(request.mutation, request.id) }
        }) { result ->
            try {
                request.marker.clear()
                receipt = result
            } catch (_: Exception) {
                clearMemory()
                feedback.text = "Device acknowledged the change. Please verify the result on the source device and check local storage."
                return@run
            }
            releasePending()
            listMemories(null)
        }
    }

    private fun releasePending() {
        val marker = pending?.marker
        pending = null
        runCatching { marker?.close() }
    }

    private fun openMemory(device: AccountDevice) {
        val current = checkNotNull(api)
        val identity = checkNotNull(keys)
        run({
            val access = current.openMemory(device.id, identity.publicKey)
            val commands = AccountMemoryCommands(current, identity, access)
            commands to runBlocking { commands.list(null) }
        }) { (commands, result) ->
            memory = commands
            page = result
            memoryTimer.restart()
        }
    }

    private fun listMemories(next: String?) {
        confirmingDelete = false
        draft.text = ""
        val commands = checkNotNull(memory)
        record = null
        page = null
        run({ runBlocking { commands.list(next) } }) { page = it; cursor = next }
    }

    private fun readMemory(id: String) {
        receipt = null
        draft.text = ""
        val commands = checkNotNull(memory)
        page = null
        run({ runBlocking { commands.get(id) } }) { record = it }
    }

    private fun verifyMemory() {
        val commands = memory ?: return
        val current = api ?: return
        object : SwingWorker<Boolean, Void>() {
            override fun doInBackground() = current.currentMemory(commands.access.id) == commands.access
            override fun done() {
                if (memory !== commands) return
                val valid = try { get() } catch (failure: ExecutionException) {
                    if (pending != null && transient(failure.cause)) {
                        memoryTimer.restart()
                        return
                    }
                    false
                }
                if (valid) {
                    memoryTimer.restart()
                } else {
                    val previous = worker
                    worker = null
                    previous?.cancel(true)
                    clearMemory()
                    feedback.text = "Unable to confirm the current authorization. Please reopen device memories."
                    render()
                }
            }
        }.execute()
    }

    private fun clearMemory() {
        memoryTimer.stop()
        releasePending()
        draft.text = ""
        confirmingDelete = false
        receipt = null
        memory = null
        record = null
        page = null
        cursor = null
    }

    private fun status(device: AccountDevice) = if (device.online) "Online" else "Offline"

    private fun signIn() {
        if (worker != null || origin.isEmpty()) return
        val input = password.password
        val name = username.text.trim()
        val secret = try { String(input) } finally { input.fill('\u0000'); password.text = "" }
        if (name.isEmpty() || secret.isEmpty()) {
            feedback.text = "Please enter both username and password."
            return
        }
        val current = try { AccountApi(origin) } catch (_: IllegalArgumentException) {
            feedback.text = "The account server URL in this build is invalid."
            return
        }
        api?.close()
        api = current
        run({ current.login(name, secret); AccountMemoryKeys() }) { keys = it; signedIn = true; refresh() }
    }

    private fun refresh() {
        val current = checkNotNull(api)
        run(current::devices) { devices = it }
    }

    private fun showDevice(device: AccountDevice, confirm: Boolean = false) {
        val current = checkNotNull(api)
        run({ if (confirm) current.requestConfirmation(device.id) else current.detail(device.id) }) { detail ->
            selected = detail
            devices = devices.map { if (it.id == device.id) detail.device else it }
        }
    }

    private fun transient(failure: Throwable?): Boolean =
        failure is java.io.IOException && (failure !is AccountFailure || failure.status >= 500 || failure.status == 429)

    private fun <T> run(action: () -> T, success: (T) -> Unit) {
        if (worker != null) return
        feedback.text = ""
        val task = object : SwingWorker<T, Void>() {
            override fun doInBackground() = action()
            override fun done() {
                if (worker !== this) return
                worker = null
                try {
                    success(get())
                } catch (failure: ExecutionException) {
                    if (pending != null && transient(failure.cause)) {
                        feedback.text = "Device receipt not yet confirmed. You can retry with the original request."
                        render()
                        return
                    }
                    clearMemory()
                    when ((failure.cause as? AccountFailure)?.status) {
                        401 -> {
                            val message = if (signedIn) "Session expired. Please sign in again." else "Incorrect username or password."
                            reset()
                            feedback.text = message
                        }
                        404 -> { selected = null; devices = emptyList(); feedback.text = "Device not found in this account. Please refresh the list." }
                        409 -> feedback.text = "Device state changed. Please refresh and try again."
                        429 -> feedback.text = "Too many attempts. Please try again later."
                        else -> feedback.text = "Operation did not complete. Please check the account service and try again."
                    }
                }
                render()
            }
        }
        worker = task
        render()
        task.execute()
    }

    private fun reset() {
        val previous = worker
        worker = null
        previous?.cancel(true)
        api?.close()
        api = null
        keys = null
        clearMemory()
        signedIn = false
        devices = emptyList()
        selected = null
        username.text = ""
        password.text = ""
        feedback.text = ""
        render()
    }
}
