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
            controls += label("登录 Norvel 账号")
            controls += label("用户名").apply { labelFor = username }
            controls += username
            controls += label("密码").apply { labelFor = password }
            controls += password
            controls += button("登录", ::signIn).apply {
                background = primary
                foreground = Color.WHITE
                isEnabled = isEnabled && origin.isNotEmpty()
            }
            if (origin.isEmpty()) controls += label("此构建尚未配置账号服务器。")
        } else {
            controls += label(username.text)
            val detail = selected
            if (detail == null) {
                controls += label("我的设备")
                if (devices.isEmpty() && worker == null && feedback.text.isNullOrEmpty()) controls += label("此账号尚未登记设备")
                devices.forEach { device -> controls += button("${device.name} · ${status(device)}") { showDevice(device) } }
                controls += button("刷新设备列表", ::refresh)
            } else if (memory != null) {
                controls += label(detail.device.name)
                controls += memoryControls(checkNotNull(memory))
                controls += button("返回设备状态") { clearMemory(); render() }
            } else {
                controls += label(detail.device.name)
                controls += label(status(detail.device))
                detail.lastSeen?.let { controls += label("最近联系  " + DateFormat.getDateTimeInstance().format(Date.from(it))) }
                controls += label("设备编号  ${detail.device.id}")
                detail.confirmation?.let { controls += label(it.description()) }
                if (detail.device.online) controls += button("查看设备记忆") { openMemory(detail.device) }
                if (detail.canRequestConfirmation) {
                    controls += button("请求设备确认") { showDevice(detail.device, confirm = true) }
                }
                controls += button("刷新设备状态") { showDevice(detail.device) }
                controls += button("返回设备列表") { selected = null; feedback.text = ""; render() }
            }
            controls += button("退出账号") {
                val current = checkNotNull(api)
                run({ current.logout() }) { reset() }
            }
        }
        if (worker != null) controls += label("正在访问账号服务…")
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
        receipt?.let { controls += label("设备回执 · 版本 " + it.revision) }
        if (pending != null) {
            controls += button("使用原请求确认", ::submitPending)
            return controls
        }
        val item = record
        if (item != null) {
            controls += JTextArea(item.content).apply { isEditable = false; lineWrap = true; wrapStyleWord = true }
            controls += label("版本 " + item.revision)
            controls += label("记录 ID  " + item.id)
            if (confirmingDelete) {
                controls += label("删除这条设备记忆？")
                controls += button("取消删除") { confirmingDelete = false; render() }
                controls += button("确认删除") { changeMemory(MemoryMutation.Delete(item.id)) }
            } else if (!marker.isRequired()) {
                controls += button("删除记忆") { confirmingDelete = true; render() }
            }
            controls += button("返回记忆列表") { listMemories(cursor) }
        } else {
            val result = page ?: return controls
            if (result.records.isEmpty()) controls += label("设备暂无记忆")
            result.records.forEach { row -> controls += button(row.content.take(100)) { readMemory(row.id) } }
            result.next?.let { token -> controls += button("下一页") { listMemories(token) } }
            controls += button(if (cursor == null) "刷新记忆列表" else "返回首页") { listMemories(null) }
            if (marker.isRequired()) {
                controls += label("请先在原设备上核对上一次变更。")
                controls += button("我已在原设备上核对") { run({ marker.open().use { it.clear() } }) {} }
            } else {
                controls += label("新记忆正文").apply { labelFor = draft }
                controls += draft
                controls += button("保存到设备") {
                    val text = validMemoryDraft(draft.text)
                    if (text == null) feedback.text = "请输入 1 至 4096 字节的记忆正文。"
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
                feedback.text = "请核对上一次变更，并检查本机存储或其他窗口。"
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
                feedback.text = "设备已回执，请在原设备上核对结果并检查本机存储。"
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
                    feedback.text = "无法确认当前授权，请重新打开设备记忆。"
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

    private fun status(device: AccountDevice) = if (device.online) "在线" else "离线"

    private fun signIn() {
        if (worker != null || origin.isEmpty()) return
        val input = password.password
        val name = username.text.trim()
        val secret = try { String(input) } finally { input.fill('\u0000'); password.text = "" }
        if (name.isEmpty() || secret.isEmpty()) {
            feedback.text = "请输入用户名和密码。"
            return
        }
        val current = try { AccountApi(origin) } catch (_: IllegalArgumentException) {
            feedback.text = "此构建的账号服务器地址无效。"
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
                        feedback.text = "尚未确认设备回执，可使用原请求再次核对。"
                        render()
                        return
                    }
                    clearMemory()
                    when ((failure.cause as? AccountFailure)?.status) {
                        401 -> {
                            val message = if (signedIn) "登录已过期，请重新登录。" else "用户名或密码错误。"
                            reset()
                            feedback.text = message
                        }
                        404 -> { selected = null; devices = emptyList(); feedback.text = "当前账号中找不到这台设备。请刷新列表。" }
                        409 -> feedback.text = "设备状态已变化，请刷新后重试。"
                        429 -> feedback.text = "尝试过于频繁，请稍后再试。"
                        else -> feedback.text = "操作未完成，请检查账号服务后重试。"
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
