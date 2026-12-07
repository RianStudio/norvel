package app.rianstudio.norvel.core.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.rianstudio.designsystem.theme.RianDefaults
import app.rianstudio.norvel.core.ui.NorvelStatusBanner

private val ACCOUNT_USERNAME_REGEX = Regex("^[A-Za-z0-9._-]{3,32}$")
internal const val MIN_ACCOUNT_PASSWORD_LENGTH = 12

internal fun validateSignUpInputs(
    username: String,
    password: String,
    confirmPassword: String,
    inviteRequired: Boolean,
    inviteCode: String,
): String? {
    val cleanUser = username.trim()
    if (!ACCOUNT_USERNAME_REGEX.matches(cleanUser)) {
        return "用户名需为 3–32 位字母、数字、点、下划线或短横线。"
    }
    if (password.length < MIN_ACCOUNT_PASSWORD_LENGTH || password.length > 1024) {
        return "密码至少需要 12 位。"
    }
    if (password != confirmPassword) {
        return "两次输入的密码不一致。"
    }
    if (inviteRequired && inviteCode.trim().isEmpty()) {
        return "请输入邀请码。"
    }
    return null
}

internal fun validatePasswordChangeInputs(
    currentPassword: String,
    newPassword: String,
    confirmPassword: String,
): String? {
    if (currentPassword.isEmpty()) return "请输入当前密码。"
    if (newPassword.length < MIN_ACCOUNT_PASSWORD_LENGTH || newPassword.length > 1024) {
        return "新密码至少需要 12 位。"
    }
    if (newPassword == currentPassword) return "新密码不能与当前密码相同。"
    if (newPassword != confirmPassword) return "两次输入的新密码不一致。"
    return null
}

internal fun accountErrorMessage(
    status: Int,
    errorCode: String?,
    expired: Boolean = false,
    replaced: Boolean = false,
    hasDetail: Boolean = false,
): String = when {
    replaced -> "本次设备会话已结束，请重新登录。"
    expired -> "登录已过期，请重新登录。"
    errorCode == "SIGNUP_DISABLED" -> "当前账号服务器未开放自助注册，请联系管理员创建账号。"
    errorCode == "INVALID_INVITE_CODE" -> "邀请码无效，请核对后重试。"
    errorCode == "INVALID_USERNAME" -> "用户名需为 3–32 位字母、数字、点、下划线或短横线。"
    errorCode == "USERNAME_TAKEN" -> "该用户名已被注册，请更换用户名或直接登录。"
    errorCode == "WEAK_PASSWORD" -> "密码过于简单或不足 12 位，请使用更强的密码。"
    errorCode == "PASSWORD_UNCHANGED" -> "新密码不能与当前密码相同。"
    errorCode == "INVALID_PASSWORD" -> "当前密码不正确，请重新输入。"
    status == 401 -> "用户名或密码错误。"
    status == 404 -> "设备已不在当前账号中，请刷新设备列表。"
    status == 409 && hasDetail -> "设备状态已变化，请刷新后重试。"
    status == 429 -> "尝试过于频繁，请稍后再试。"
    else -> "账号服务器未接受此次操作，请重试。"
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChangePasswordDialog(
    onDismiss: () -> Unit,
    onSubmit: (currentPassword: String, newPassword: String, onDone: (String?) -> Unit) -> Unit,
) {
    val currentField = remember { TextFieldState() }
    val nextField = remember { TextFieldState() }
    val confirmField = remember { TextFieldState() }
    var showSecrets by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("修改账号密码") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "修改密码后，本台设备会保持当前登录状态，账号下的其他已登录设备将自动失效并需重新登录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val obfuscation = if (showSecrets) {
                    TextObfuscationMode.Visible
                } else {
                    TextObfuscationMode.RevealLastTyped
                }
                OutlinedSecureTextField(
                    state = currentField,
                    label = { Text("当前密码") },
                    enabled = !submitting,
                    textObfuscationMode = obfuscation,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = RianDefaults.textFieldColors(),
                )
                OutlinedSecureTextField(
                    state = nextField,
                    label = { Text("新密码（至少 12 位）") },
                    enabled = !submitting,
                    textObfuscationMode = obfuscation,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = RianDefaults.textFieldColors(),
                )
                OutlinedSecureTextField(
                    state = confirmField,
                    label = { Text("确认新密码") },
                    enabled = !submitting,
                    textObfuscationMode = obfuscation,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = RianDefaults.textFieldColors(),
                )
                TextButton(
                    onClick = { showSecrets = !showSecrets },
                    enabled = !submitting,
                    colors = RianDefaults.textButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (showSecrets) "隐藏密码" else "显示密码")
                }
                if (issue.isNotEmpty()) {
                    NorvelStatusBanner(issue, isError = true)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !submitting,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = {
                    val cur = currentField.text.toString()
                    val next = nextField.text.toString()
                    val confirm = confirmField.text.toString()
                    val validation = validatePasswordChangeInputs(cur, next, confirm)
                    if (validation != null) {
                        issue = validation
                        return@Button
                    }
                    submitting = true
                    issue = ""
                    onSubmit(cur, next) { error ->
                        submitting = false
                        if (error == null) {
                            currentField.clearText()
                            nextField.clearText()
                            confirmField.clearText()
                            onDismiss()
                        } else {
                            issue = error
                        }
                    }
                },
            ) {
                Text(if (submitting) "提交中…" else "确认修改")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !submitting,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = onDismiss,
            ) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DeleteAccountDialog(
    username: String,
    onDismiss: () -> Unit,
    onSubmit: (password: String, onDone: (String?) -> Unit) -> Unit,
) {
    val passwordField = remember { TextFieldState() }
    var showPassword by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("永久注销账号") },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "确认永久注销账号${if (username.isNotBlank()) "「$username」" else ""}后，服务端将立即删除你的账号、已登记设备记录、通知订阅及用量配额且不可恢复。请输入当前账号密码以确认操作：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedSecureTextField(
                    state = passwordField,
                    label = { Text("当前密码") },
                    enabled = !submitting,
                    textObfuscationMode = if (showPassword) {
                        TextObfuscationMode.Visible
                    } else {
                        TextObfuscationMode.RevealLastTyped
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = RianDefaults.textFieldColors(),
                )
                TextButton(
                    onClick = { showPassword = !showPassword },
                    enabled = !submitting,
                    colors = RianDefaults.textButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (showPassword) "隐藏密码" else "显示密码")
                }
                if (issue.isNotEmpty()) {
                    NorvelStatusBanner(issue, isError = true)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !submitting,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = {
                    val pw = passwordField.text.toString()
                    if (pw.isEmpty()) {
                        issue = "请输入当前账号密码。"
                        return@Button
                    }
                    submitting = true
                    issue = ""
                    onSubmit(pw) { error ->
                        submitting = false
                        if (error == null) {
                            passwordField.clearText()
                            onDismiss()
                        } else {
                            issue = error
                        }
                    }
                },
            ) {
                Text(if (submitting) "注销中…" else "确认永久注销")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !submitting,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = onDismiss,
            ) { Text("取消") }
        },
    )
}
