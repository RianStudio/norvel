package app.rianstudio.norvel.ui

import android.content.Context

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rianstudio.designsystem.theme.Product
import com.rianstudio.designsystem.theme.RianDefaults
import com.rianstudio.designsystem.theme.RianMargin
import com.rianstudio.designsystem.theme.RianTheme
import com.rianstudio.designsystem.theme.RianType
import app.rianstudio.norvel.core.ui.rememberThemeMode
import app.rianstudio.norvel.core.ui.withNorvelLocale
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.rianstudio.norvel.R
import app.rianstudio.norvel.storage.BackupFailure
import app.rianstudio.norvel.storage.BackupIssue
import app.rianstudio.norvel.storage.BackupReport
import app.rianstudio.norvel.storage.DeviceStore
import app.rianstudio.norvel.storage.MemoryBackup
import app.rianstudio.norvel.storage.PreparedBackup
import app.rianstudio.norvel.storage.RECOVERY_CODE_LENGTH
import app.rianstudio.norvel.storage.StoreFailure
import app.rianstudio.norvel.storage.readBackupDocument
import app.rianstudio.norvel.storage.writeBackupDocument

private sealed interface BackupPage {
    data object Home : BackupPage
    data object Working : BackupPage
    data class Prepared(val backup: PreparedBackup) : BackupPage
    data class Saving(val encrypted: ByteArray) : BackupPage
    data object Opening : BackupPage
    data class Restore(val uri: Uri, val error: Int? = null) : BackupPage
    data object Exported : BackupPage
    data class Rehearsed(val report: BackupReport) : BackupPage
    data class Failed(val error: Int) : BackupPage
}

class BackupActivity : ComponentActivity() {
    private val store by lazy { DeviceStore(applicationContext) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recoveryCode = TextFieldState()
    private var operation: Job? = null
    private var page by mutableStateOf<BackupPage>(BackupPage.Home)
    private val createDocument = registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::created)
    private val openDocument = registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::opened)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withNorvelLocale())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        enableEdgeToEdge()
        val canExport = intent.getBooleanExtra(EXTRA_CAN_EXPORT, false)
        setContent {
            val (themeMode, _) = rememberThemeMode()
            RianTheme(product = Product.Norvel, darkTheme = themeMode.isDark(isSystemInDarkTheme())) {
                BackupLayout(::finish) {
                    when (val current = page) {
                        BackupPage.Home -> {
                            Text(stringResource(R.string.backup_home))
                            if (canExport) BackupAction(R.string.backup_prepare, ::prepare)
                            OutlinedButton(
                                onClick = ::chooseRestore,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                colors = RianDefaults.outlinedButtonColors(),
                            ) { Text(stringResource(R.string.backup_open)) }
                        }
                        BackupPage.Working, is BackupPage.Saving, BackupPage.Opening ->
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        is BackupPage.Prepared -> {
                            Text(stringResource(R.string.backup_keep_key))
                            Text(
                                current.backup.recoveryCode,
                                modifier = Modifier.semantics { isSensitiveData = true },
                                style = RianType.mono,
                            )
                            BackupAction(R.string.backup_save_location, ::chooseDestination)
                            BackupCancel(::reset)
                        }
                        is BackupPage.Restore -> {
                            Text(stringResource(R.string.backup_restore_scope))
                            RecoveryField(recoveryCode)
                            current.error?.let { BackupError(it) }
                            BackupAction(
                                R.string.backup_rehearse, { rehearse(current.uri) },
                                enabled = recoveryCode.text.trim().length == RECOVERY_CODE_LENGTH,
                            )
                            BackupCancel(::reset)
                        }
                        BackupPage.Exported -> {
                            BackupStatus(stringResource(R.string.backup_export_success))
                            BackupAction(R.string.backup_done, ::reset)
                        }
                        is BackupPage.Rehearsed -> {
                            BackupStatus(stringResource(R.string.backup_restore_success, current.report.recordCount))
                            Text(
                                if (current.report.hasCompanion) {
                                    stringResource(
                                        R.string.backup_restore_companion,
                                        current.report.companionRevision ?: 0L,
                                        current.report.companionRecentCount,
                                    )
                                } else {
                                    stringResource(R.string.backup_restore_no_companion)
                                },
                            )
                            Text(stringResource(R.string.backup_snapshot_date, DateFormat.getDateTimeInstance()
                                .format(Date(current.report.createdAt))))
                            BackupAction(R.string.backup_done, ::reset)
                        }
                        is BackupPage.Failed -> {
                            BackupError(current.error)
                            BackupAction(R.string.backup_done, ::reset)
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        if (page !is BackupPage.Saving && page != BackupPage.Opening) reset()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun prepare() = submit {
        val snapshot = store.snapshotForBackup()
        BackupPage.Prepared(withContext(Dispatchers.Default) { MemoryBackup.prepare(snapshot) })
    }

    private fun chooseDestination() {
        val prepared = page as? BackupPage.Prepared ?: return
        page = BackupPage.Saving(prepared.backup.encrypted)
        try {
            createDocument.launch(documentIntent(Intent.ACTION_CREATE_DOCUMENT, "application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, "norvel-memory.smbak"))
        } catch (_: ActivityNotFoundException) {
            page = BackupPage.Failed(R.string.backup_file_error)
        }
    }

    private fun chooseRestore() {
        if (page != BackupPage.Home) return
        page = BackupPage.Opening
        try {
            openDocument.launch(documentIntent(Intent.ACTION_OPEN_DOCUMENT, "*/*"))
        } catch (_: ActivityNotFoundException) {
            page = BackupPage.Failed(R.string.backup_file_error)
        }
    }

    private fun created(result: ActivityResult) {
        val saving = page as? BackupPage.Saving
        val uri = document(result)
        if (uri == null || saving == null) {
            page = if (result.resultCode == RESULT_OK) BackupPage.Failed(R.string.backup_export_file_error) else BackupPage.Home
            return
        }
        submit(onError = { message ->
            BackupPage.Failed(if (message == R.string.backup_file_error) R.string.backup_export_file_error else message)
        }) {
            writeBackupDocument(applicationContext, uri, saving.encrypted)
            BackupPage.Exported
        }
    }

    private fun opened(result: ActivityResult) {
        val uri = document(result)
        page = when {
            uri != null -> BackupPage.Restore(uri)
            result.resultCode == RESULT_OK -> BackupPage.Failed(R.string.backup_file_error)
            else -> BackupPage.Home
        }
    }

    private fun document(result: ActivityResult): Uri? =
        result.data?.data?.takeIf {
            result.resultCode == RESULT_OK && it.scheme == "content" && DocumentsContract.isDocumentUri(this, it)
        }

    private fun rehearse(uri: Uri) {
        val code = recoveryCode.text.toString()
        recoveryCode.clearText()
        submit(onError = { BackupPage.Restore(uri, it) }) {
            val backup = readBackupDocument(applicationContext, uri, code)
            BackupPage.Rehearsed(store.rehearseBackup(backup))
        }
    }

    private fun submit(onError: (Int) -> BackupPage = { BackupPage.Failed(it) }, action: suspend () -> BackupPage) {
        if (operation?.isActive == true) return
        page = BackupPage.Working
        operation = scope.launch {
            page = try {
                action()
            } catch (failure: BackupFailure) {
                onError(failure.issue.messageResource())
            } catch (failure: StoreFailure) {
                onError(failure.issue.messageResource())
            }
        }
    }

    private fun reset() {
        operation?.cancel()
        operation = null
        recoveryCode.clearText()
        page = BackupPage.Home
    }

    companion object {
        internal const val EXTRA_CAN_EXPORT = "app.rianstudio.norvel.CAN_EXPORT"
    }
}

private fun documentIntent(action: String, mime: String) = Intent(action).apply {
    addCategory(Intent.CATEGORY_OPENABLE)
    type = mime
    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun BackupIssue.messageResource(): Int = when (this) {
    BackupIssue.INVALID_KEY -> R.string.backup_invalid_key
    BackupIssue.INVALID_FILE -> R.string.backup_invalid_file
    BackupIssue.VERSION -> R.string.backup_version
    BackupIssue.AUTHENTICATION -> R.string.backup_authentication
    BackupIssue.LIMIT -> R.string.backup_limit
    BackupIssue.FILE_ACCESS -> R.string.backup_file_error
    BackupIssue.STORAGE -> R.string.backup_storage_error
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupLayout(back: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.backup_entry), Modifier.semantics { heading() }) },
                navigationIcon = {
                    TextButton(onClick = back, colors = RianDefaults.textButtonColors()) {
                        Text(stringResource(R.string.memory_back))
                    }
                },
                colors = RianDefaults.topAppBarColors(),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(RianMargin),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) { content() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecoveryField(state: TextFieldState) {
    OutlinedSecureTextField(
        state = state,
        label = { Text(stringResource(R.string.backup_key)) },
        modifier = Modifier.fillMaxWidth().semantics {
            val masked = AnnotatedString("•".repeat(state.text.length))
            editableText = masked
            inputText = masked
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        textObfuscationMode = TextObfuscationMode.Hidden,
        colors = RianDefaults.textFieldColors(),
        inputTransformation = InputTransformation {
            if (length > RECOVERY_CODE_LENGTH + 16) revertAllChanges()
        },
    )
}

@Composable
private fun BackupAction(label: Int, action: () -> Unit, enabled: Boolean = true) {
    Button(onClick = action, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}

@Composable
private fun BackupCancel(cancel: () -> Unit) {
    TextButton(
        onClick = cancel,
        colors = RianDefaults.textButtonColors(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.memory_cancel)) }
}

@Composable
private fun BackupError(label: Int) {
    Text(
        stringResource(label),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun BackupStatus(text: String) {
    Text(
        text,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = RianTheme.colors.success,
    )
}
