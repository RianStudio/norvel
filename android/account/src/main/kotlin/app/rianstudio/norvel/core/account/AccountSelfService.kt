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
import app.rianstudio.norvel.design.R as DesignR
import app.rianstudio.norvel.core.ui.NorvelStatusBanner
import app.rianstudio.norvel.core.ui.norvelString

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
        return "Username must be 3–32 characters (letters, digits, '.', '_', or '-')."
    }
    if (password.length < MIN_ACCOUNT_PASSWORD_LENGTH || password.length > 1024) {
        return "Password must be at least 12 characters."
    }
    if (password != confirmPassword) {
        return "Passwords do not match."
    }
    if (inviteRequired && inviteCode.trim().isEmpty()) {
        return "Please enter an invite code."
    }
    return null
}

internal fun validatePasswordChangeInputs(
    currentPassword: String,
    newPassword: String,
    confirmPassword: String,
): String? {
    if (currentPassword.isEmpty()) return "Please enter your current password."
    if (newPassword.length < MIN_ACCOUNT_PASSWORD_LENGTH || newPassword.length > 1024) {
        return "New password must be at least 12 characters."
    }
    if (newPassword == currentPassword) return "New password cannot be the same as your current password."
    if (newPassword != confirmPassword) return "New passwords do not match."
    return null
}

internal fun accountErrorMessage(
    status: Int,
    errorCode: String?,
    expired: Boolean = false,
    replaced: Boolean = false,
    hasDetail: Boolean = false,
): String = when {
    replaced -> "This device session has ended. Please sign in again."
    expired -> "Session expired. Please sign in again."
    errorCode == "SIGNUP_DISABLED" -> "Self-service sign-up is disabled on this server. Contact an administrator to create an account."
    errorCode == "INVALID_INVITE_CODE" -> "Invalid invite code. Check it and try again."
    errorCode == "INVALID_USERNAME" -> "Username must be 3–32 characters (letters, digits, '.', '_', or '-')."
    errorCode == "USERNAME_TAKEN" -> "That username is already taken. Choose another or sign in."
    errorCode == "WEAK_PASSWORD" -> "Password is too weak or shorter than 12 characters. Choose a stronger password."
    errorCode == "PASSWORD_UNCHANGED" -> "New password cannot be the same as your current password."
    errorCode == "INVALID_PASSWORD" -> "Current password is incorrect. Please try again."
    status == 401 -> "Incorrect username or password."
    status == 404 -> "Device is no longer registered to this account. Refresh the device list."
    status == 409 && hasDetail -> "Device status changed. Refresh and try again."
    status == 429 -> "Too many attempts. Please try again later."
    else -> "The account server rejected this request. Please try again."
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
        title = { Text(norvelString(DesignR.string.norvel_change_password)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "After changing your password, this device stays signed in while all other signed-in devices on this account will be signed out.",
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
                    label = { Text(norvelString(DesignR.string.norvel_account_current_pw)) },
                    enabled = !submitting,
                    textObfuscationMode = obfuscation,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = RianDefaults.textFieldColors(),
                )
                OutlinedSecureTextField(
                    state = nextField,
                    label = { Text(norvelString(DesignR.string.norvel_account_new_pw)) },
                    enabled = !submitting,
                    textObfuscationMode = obfuscation,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = RianDefaults.textFieldColors(),
                )
                OutlinedSecureTextField(
                    state = confirmField,
                    label = { Text(norvelString(DesignR.string.norvel_account_confirm_new_pw)) },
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
                    Text(if (showSecrets) norvelString(DesignR.string.norvel_account_hide_pws) else norvelString(DesignR.string.norvel_account_show_pws))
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
                Text(if (submitting) norvelString(DesignR.string.norvel_account_updating) else norvelString(DesignR.string.norvel_account_update_pw))
            }
        },
        dismissButton = {
            TextButton(
                enabled = !submitting,
                colors = RianDefaults.textButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = onDismiss,
            ) { Text(norvelString(DesignR.string.norvel_action_cancel)) }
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
        title = { Text(norvelString(DesignR.string.norvel_delete_account)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Permanently deleting your account${if (username.isNotBlank()) " \"$username\"" else ""} immediately removes your account, registered device records, notification subscriptions, and usage quotas on the server. This cannot be undone. Enter your current password to confirm:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedSecureTextField(
                    state = passwordField,
                    label = { Text(norvelString(DesignR.string.norvel_account_current_pw)) },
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
                    Text(if (showPassword) norvelString(DesignR.string.norvel_account_hide_pw) else norvelString(DesignR.string.norvel_account_show_pw))
                }
                if (issue.isNotEmpty()) {
                    NorvelStatusBanner(issue, isError = true)
                }
            }
        },
        confirmButton = {
                val missingPwErr = norvelString(DesignR.string.norvel_account_enter_current_pw)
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
                            issue = missingPwErr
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
                    Text(if (submitting) norvelString(DesignR.string.norvel_account_deleting) else norvelString(DesignR.string.norvel_delete_account))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !submitting,
                    colors = RianDefaults.textButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = onDismiss,
                ) { Text(norvelString(DesignR.string.norvel_action_cancel)) }
        },
    )
}
