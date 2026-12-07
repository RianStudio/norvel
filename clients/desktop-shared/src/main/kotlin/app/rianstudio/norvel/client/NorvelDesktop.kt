package app.rianstudio.norvel.client

import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.WindowConstants
import javax.swing.plaf.FontUIResource
import javax.swing.text.JTextComponent

fun main(args: Array<String>) = SwingUtilities.invokeLater {
    if (args.contentEquals(arrayOf("--legacy-workspace"))) NorvelWindow().show() else AccountWindow().show()
}

internal class NorvelWindow {
    init { useReadableDesktopFonts() }

    private val frame = JFrame("Norvel")
    private val address = JTextField(30).apply { name = "address" }
    private val code = JPasswordField(30).apply { name = "pairingCode" }
    private val fingerprint = JTextArea(2, 0).apply {
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        isEditable = false
        isOpaque = false
    }
    private val verified = JCheckBox("I have verified the SHA-256 fingerprint shown on the device")
    private val certificateButton = JButton("Import Device Certificate…")
    private val pair = JButton("Request Pairing").apply {
        background = primary
        foreground = Color.WHITE
    }
    private val verification = JLabel().apply { font = Font(Font.MONOSPACED, Font.BOLD, 30) }
    private val pairingStatus = JLabel()
    private val device = JLabel().apply {
        val fixedWidth = Font(Font.MONOSPACED, Font.PLAIN, 13)
        font = if (fixedWidth.canDisplayUpTo("Device") < 0) fixedWidth else font.deriveFont(13f)
    }
    private val status = JLabel().apply {
        foreground = accentText
        font = font.deriveFont(Font.BOLD, 15f)
    }
    private val error = JLabel().apply { foreground = errorInk }
    private val entries = DefaultListModel<MemoryRecord>()
    private val memories = JList(entries).apply {
        name = "memories"
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        background = panel
        selectionBackground = selection
        selectionForeground = ink
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(list: JList<*>, value: Any?, index: Int,
                                                      selected: Boolean, focused: Boolean): Component {
                val row = super.getListCellRendererComponent(list, "", index, selected, focused) as JLabel
                row.putClientProperty("html.disable", true)
                if (value is MemoryRecord) row.text = value.content.lineSequence().first().take(90)
                row.border = BorderFactory.createEmptyBorder(8, 12, 8, 12)
                return row
            }
        }
    }
    private val body = JTextArea().apply {
        name = "memoryBody"
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        background = panel
        foreground = ink
        font = font.deriveFont(15f)
        border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
    }
    private val metadata = JLabel()
    private val open = JButton("View Details")
    private val next = JButton("Next Page")
    private val refresh = JButton("Refresh")
    private val refreshBar = actions(refresh)
    private val back = JButton("Back to Memories")
    private val draft = JTextArea(2, 0).apply {
        name = "memoryDraft"
        lineWrap = true
        wrapStyleWord = true
    }
    private val save = JButton("Save to Device").apply {
        background = primary
        foreground = Color.WHITE
    }
    private val receipt = JLabel().apply { foreground = accentText }
    private val compose = column(JLabel("New Memory").apply { labelFor = draft }, JScrollPane(draft), actions(save))
    private val reviewMessage = JLabel()
    private val retry = JButton("Retry Original Request")
    private val reviewed = JButton("I Have Reviewed on Source Device")
    private val review = column(reviewMessage, actions(retry, reviewed))
    private val delete = JButton("Delete Memory…")
    private val confirm = JButton("Confirm Delete").apply { foreground = errorInk }
    private val cancelDelete = JButton("Cancel")
    private val deleteConfirmation = column(JLabel("Delete this device memory?"), actions(confirm, cancelDelete))
    private val flow = JPanel(CardLayout()).apply { isOpaque = false }
    private val readFlow = JPanel(CardLayout()).apply { isOpaque = false }
    private val readSection = JPanel(BorderLayout(0, 8))
    private val session = DesktopSession(render = ::render)
    private var choosingCertificate = false
    private var visiblePage: MemoryPage? = null
    private var deletionTarget: String? = null

    init {
        frame.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        frame.minimumSize = Dimension(560, 420)
        frame.size = Dimension(740, 560)
        frame.setLocationByPlatform(true)

        val heading = JLabel("Norvel").apply {
            font = font.deriveFont(Font.BOLD, 26f)
            foreground = primary
        }
        val header = column(heading, error)
        frame.contentPane = JPanel(BorderLayout(0, 18)).apply {
            background = Color.WHITE
            border = BorderFactory.createEmptyBorder(24, 28, 24, 28)
            add(header, BorderLayout.NORTH)
            add(flow, BorderLayout.CENTER)
        }
        flow.add(setupPanel(), "setup")
        flow.add(column(pairingStatus, verification, JButton("Cancel").apply { addActionListener { clear() } }), "pairing")
        flow.add(connectedPanel(), "connected")
        render(session.state)

        val lifecycle = object : WindowAdapter() {
            override fun windowLostFocus(event: WindowEvent) { if (!choosingCertificate) clear() }
            override fun windowIconified(event: WindowEvent) = clear()
            override fun windowClosed(event: WindowEvent) {
                clearInputs()
                session.close()
            }
        }
        frame.addWindowFocusListener(lifecycle)
        frame.addWindowListener(lifecycle)
    }

    fun show() { frame.isVisible = true }

    private fun setupPanel(): JPanel {
        val addressLabel = JLabel("Device HTTPS Address").apply { labelFor = address }
        val codeLabel = JLabel("One-Time Pairing Code").apply { labelFor = code }
        certificateButton.addActionListener {
            code.text = ""
            choosingCertificate = true
            try {
                val chooser = JFileChooser().apply {
                    dialogTitle = "Select Device Public Leaf Certificate"
                    fileSelectionMode = JFileChooser.FILES_ONLY
                }
                if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
                    verified.isSelected = false
                    session.importCertificate(chooser.selectedFile.toPath())
                }
            } finally {
                choosingCertificate = false
            }
        }
        verified.addActionListener { pair.isEnabled = verified.isSelected && session.state.fingerprint != null }
        pair.addActionListener {
            val input = code.password
            try {
                session.connect(address.text, String(input), verified.isSelected)
            } finally {
                input.fill('\u0000')
                code.text = ""
            }
        }
        return column(JLabel("Connect Android Device"), addressLabel, address, certificateButton, fingerprint, verified, codeLabel, code, pair)
    }

    private fun connectedPanel(): JPanel {
        val connection = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(status, BorderLayout.WEST)
            add(JButton("Disconnect").apply { addActionListener { clear() } }, BorderLayout.EAST)
        }
        val list = JPanel(BorderLayout(0, 8)).apply {
            isOpaque = false
            add(JScrollPane(memories), BorderLayout.CENTER)
            add(actions(open, next), BorderLayout.SOUTH)
        }
        val detail = JPanel(BorderLayout(0, 8)).apply {
            isOpaque = false
            add(metadata, BorderLayout.NORTH)
            add(JScrollPane(body), BorderLayout.CENTER)
            add(column(actions(back, delete), deleteConfirmation), BorderLayout.SOUTH)
        }
        readFlow.add(list, "list")
        readFlow.add(detail, "detail")
        readSection.isOpaque = false
        readSection.add(readFlow, BorderLayout.CENTER)
        readSection.add(refreshBar, BorderLayout.NORTH)

        memories.addListSelectionListener { open.isEnabled = memories.selectedValue != null && !session.state.busy }
        open.addActionListener { memories.selectedValue?.let { session.openMemory(it.id) } }
        next.addActionListener { session.nextPage() }
        refresh.addActionListener { session.refresh() }
        back.addActionListener { session.closeMemory() }
        save.addActionListener { session.submitDraft(draft.text) }
        retry.addActionListener { session.retryMutation() }
        reviewed.addActionListener { session.completeReview() }
        delete.addActionListener {
            if (session.state.canConfirmDelete) {
                deletionTarget = session.state.detail?.id
                render(session.state)
            }
        }
        confirm.addActionListener {
            val target = deletionTarget
            deletionTarget = null
            if (target != null) session.deleteMemory(target)
            render(session.state)
        }
        cancelDelete.addActionListener {
            deletionTarget = null
            render(session.state)
        }
        return JPanel(BorderLayout(0, 12)).apply {
            isOpaque = false
            add(column(connection, device, receipt, compose, review), BorderLayout.NORTH)
            add(readSection, BorderLayout.CENTER)
        }
    }

    private fun render(state: DesktopState) {
        error.text = state.message.orEmpty()
        error.isVisible = state.message != null
        val certificate = state.fingerprint
        fingerprint.text = certificate?.split(':')?.chunked(16)?.joinToString("\n") { it.joinToString(":") }.orEmpty()
        fingerprint.isVisible = certificate != null
        verified.isVisible = certificate != null
        if (certificate == null) verified.isSelected = false
        certificateButton.isEnabled = !state.loading
        pair.isEnabled = certificate != null && verified.isSelected && !state.loading
        verification.text = state.verification.orEmpty()
        verification.isVisible = state.verification != null
        pairingStatus.text = if (state.verification == null) "Connecting to device…" else "Verify the code on your Android device and approve."
        device.text = state.deviceId?.let { "Device ID  $it" }.orEmpty()
        status.text = when {
            state.submitting -> "Submitting change to device…"
            state.loading -> "Loading device memories…"
            state.canWrite && !state.canRead -> "Device Connected · Write Authorized"
            !state.canRead -> "Device Connected · Status Only"
            state.page?.records?.isEmpty() == true -> "Device Connected · No Memories"
            else -> "Device Connected · Device Memories"
        }

        if (state.page !== visiblePage) {
            entries.clear()
            state.page?.records?.forEach(entries::addElement)
            visiblePage = state.page
        }
        val detail = state.detail
        body.text = detail?.content.orEmpty()
        body.caretPosition = 0
        metadata.text = detail?.let {
            val source = if (it.source == "device") "device" else "client"
            "From $source · Revision ${it.revision} · ${updatedAt.format(Instant.ofEpochMilli(it.updatedAt))}"
        }.orEmpty()
        readSection.isVisible = state.canRead
        refreshBar.isVisible = detail == null
        refresh.isEnabled = !state.busy
        next.isEnabled = !state.busy && state.page?.next != null
        open.isEnabled = !state.busy && memories.selectedValue != null
        renderMutation(state)
        (readFlow.layout as CardLayout).show(readFlow, if (detail == null) "list" else "detail")
        (flow.layout as CardLayout).show(flow, when (state.stage) {
            DesktopStage.SETUP -> "setup"
            DesktopStage.CONNECTING, DesktopStage.VERIFY -> "pairing"
            DesktopStage.CONNECTED -> "connected"
        })
    }

    private fun renderMutation(state: DesktopState) {
        if (state.stage != DesktopStage.CONNECTED || state.requiresReview) draft.text = ""
        compose.isVisible = state.canWrite && !state.requiresReview && state.detail == null
        draft.isEnabled = !state.submitting
        save.isEnabled = state.canSubmitDraft
        receipt.text = state.receipt?.let {
            if (it.deleted) "Device confirmed memory deleted" else "Device saved memory · Revision ${it.revision}"
        }.orEmpty()
        receipt.isVisible = state.receipt != null
        review.isVisible = state.requiresReview && !state.submitting && (state.canRead || state.canWrite || state.canDelete)
        reviewMessage.text = if (state.hasPendingMutation) "Device receipt not yet received. You can retry the original request."
                             else "Verify the previous change on the source Android device before continuing."
        retry.isVisible = state.hasPendingMutation
        retry.isEnabled = state.canRetry
        reviewed.isVisible = !state.hasPendingMutation
        reviewed.isEnabled = state.canCompleteReview
        if (!state.canConfirmDelete || deletionTarget != state.detail?.id) deletionTarget = null
        delete.isVisible = state.canDelete && deletionTarget == null
        delete.isEnabled = state.canConfirmDelete
        deleteConfirmation.isVisible = deletionTarget != null
        back.isEnabled = !state.submitting
    }

    private fun clearInputs() {
        address.text = ""
        code.text = ""
        verified.isSelected = false
    }

    private fun clear() {
        clearInputs()
        session.reset()
    }
}

internal val primary = Color(0x69506D)
private val accentText = Color(0x376934)
internal val errorInk = Color(0xBA1A1A)
private val panel = Color(0xF3F3F5)
private val selection = Color(0xECDFF0)
private val ink = Color(0x1A1C1D)
private val updatedAt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

internal fun useReadableDesktopFonts() {
    val standard = UIManager.getFont("Label.font") ?: return
    val sample = "Device Connection Memory Pairing"
    if (standard.canDisplayUpTo(sample) < 0) return

    val fallback = GraphicsEnvironment.getLocalGraphicsEnvironment().availableFontFamilyNames.asSequence()
        .map { Font(it, Font.PLAIN, standard.size) }
        .firstOrNull { it.canDisplayUpTo(sample) < 0 } ?: return
    for (key in listOf("Label.font", "Button.font", "CheckBox.font", "TextField.font",
                       "PasswordField.font", "List.font", "TextArea.font")) {
        val original = UIManager.getFont(key) ?: continue
        UIManager.put(key, FontUIResource(fallback.deriveFont(original.style, original.size2D)))
    }
}

internal fun column(vararg components: javax.swing.JComponent) = JPanel().apply {
    isOpaque = false
    layout = BoxLayout(this, BoxLayout.Y_AXIS)
    components.forEachIndexed { index, component ->
        if (index > 0) add(Box.createVerticalStrut(8))
        component.alignmentX = Component.LEFT_ALIGNMENT
        if (component is JTextComponent) component.maximumSize = Dimension(Int.MAX_VALUE, component.preferredSize.height)
        add(component)
    }
}

internal fun actions(vararg buttons: JButton) = JPanel(FlowLayout(FlowLayout.LEADING, 8, 0)).apply {
    isOpaque = false
    buttons.forEach(::add)
}
