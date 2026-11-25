package com.meshlink.app.ui.admin.components

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.meshlink.app.R

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

@Composable
fun AdminAuthView(
    isProvisioned: Boolean,
    lockoutRemainingSeconds: Long,
    authError: String?,
    onUnlockWithPin: (String) -> Unit,
    onUnlockWithBiometric: () -> Unit,
    onProvisionPin: (String) -> Unit,
    gloveFriendly: Boolean = false,
    palette: AdminPalette = DarkAdminPalette,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var pinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }

    val isLockedOut = lockoutRemainingSeconds > 0L
    val targetMinHeight = if (gloveFriendly) 56.dp else 48.dp

    val promptTitle = stringResource(R.string.admin_auth_biometric_prompt_title)
    val promptSubtitle = stringResource(R.string.admin_auth_biometric_prompt_subtitle)
    val biometricUnavailableMsg = stringResource(R.string.admin_auth_biometric_unavailable)
    val errorPinLength = stringResource(R.string.admin_auth_error_pin_length)
    val errorPinMismatch = stringResource(R.string.admin_auth_error_pin_mismatch)

    val submitUnlock = {
        val trimmed = pinInput.trim()
        if (trimmed.length !in 4..8 || !trimmed.all { it.isDigit() }) {
            localError = errorPinLength
        } else {
            localError = null
            onUnlockWithPin(trimmed)
        }
    }

    val launchBiometricPrompt = {
        val activity = context.findFragmentActivity()
        val manager = BiometricManager.from(context)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (activity != null && manager.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS) {
            val executor = ContextCompat.getMainExecutor(context)
            val prompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        localError = null
                        onUnlockWithBiometric()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        localError = errString.toString()
                    }
                }
            )
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(promptTitle)
                .setSubtitle(promptSubtitle)
                .setAllowedAuthenticators(authenticators)
                .build()
            prompt.authenticate(info)
        } else {
            localError = biometricUnavailableMsg
        }
    }

    Box(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(if (gloveFriendly) 0.98f else 0.92f)
                .background(palette.surface, RoundedCornerShape(8.dp))
                .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(palette.panel, RoundedCornerShape(8.dp))
                    .border(1.dp, palette.border, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isLockedOut) Icons.Filled.Warning else Icons.Filled.Security,
                    contentDescription = null,
                    tint = if (isLockedOut) palette.criticalFg else palette.accent,
                    modifier = Modifier.size(26.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = stringResource(
                    if (isProvisioned) R.string.admin_auth_title else R.string.admin_auth_setup_title
                ),
                color = palette.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() }
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = stringResource(
                    if (isProvisioned) R.string.admin_auth_subtitle else R.string.admin_auth_setup_subtitle
                ),
                color = palette.textMuted,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                lineHeight = 16.sp
            )

            Spacer(modifier = Modifier.height(16.dp))

            if (isLockedOut) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.criticalBg, RoundedCornerShape(6.dp))
                        .border(1.dp, palette.criticalBorder, RoundedCornerShape(6.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = palette.criticalFg,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.admin_auth_locked_title),
                            color = palette.criticalFg,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.admin_auth_locked_desc, lockoutRemainingSeconds),
                            color = palette.criticalFg,
                            fontSize = 11.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            val displayedError = localError ?: authError
            if (!isLockedOut && displayedError != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.criticalBg, RoundedCornerShape(6.dp))
                        .border(1.dp, palette.criticalBorder, RoundedCornerShape(6.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = palette.criticalFg,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = displayedError,
                        color = palette.criticalFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (isProvisioned) {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(8)
                        pinInput = digits
                        localError = null
                    },
                    label = { Text(stringResource(R.string.admin_auth_pin_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { submitUnlock() }),
                    singleLine = true,
                    enabled = !isLockedOut,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = palette.accent,
                        unfocusedBorderColor = palette.border,
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                        focusedLabelColor = palette.accent,
                        unfocusedLabelColor = palette.textMuted,
                        cursorColor = palette.accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(14.dp))

                Button(
                    onClick = submitUnlock,
                    enabled = !isLockedOut && pinInput.length >= 4,
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryButtonBg,
                        contentColor = palette.primaryButtonFg,
                        disabledContainerColor = palette.panel,
                        disabledContentColor = palette.textMuted
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = targetMinHeight)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.admin_auth_unlock_cta),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        letterSpacing = 0.5.sp
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = launchBiometricPrompt,
                    enabled = !isLockedOut,
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = targetMinHeight)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Fingerprint,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.admin_auth_biometric_cta),
                        color = palette.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        letterSpacing = 0.5.sp
                    )
                }
            } else {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { raw ->
                        pinInput = raw.filter { it.isDigit() }.take(8)
                        localError = null
                    },
                    label = { Text(stringResource(R.string.admin_auth_new_pin_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Next
                    ),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = palette.accent,
                        unfocusedBorderColor = palette.border,
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                        focusedLabelColor = palette.accent,
                        unfocusedLabelColor = palette.textMuted,
                        cursorColor = palette.accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = confirmPinInput,
                    onValueChange = { raw ->
                        confirmPinInput = raw.filter { it.isDigit() }.take(8)
                        localError = null
                    },
                    label = { Text(stringResource(R.string.admin_auth_confirm_pin_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done
                    ),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = palette.accent,
                        unfocusedBorderColor = palette.border,
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                        focusedLabelColor = palette.accent,
                        unfocusedLabelColor = palette.textMuted,
                        cursorColor = palette.accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(14.dp))

                Button(
                    onClick = {
                        when {
                            pinInput.length !in 4..8 || !pinInput.all { it.isDigit() } -> {
                                localError = errorPinLength
                            }
                            pinInput != confirmPinInput -> {
                                localError = errorPinMismatch
                            }
                            else -> {
                                localError = null
                                onProvisionPin(pinInput)
                            }
                        }
                    },
                    shape = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryButtonBg,
                        contentColor = palette.primaryButtonFg
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = targetMinHeight)
                ) {
                    Text(
                        text = stringResource(R.string.admin_auth_set_pin_cta),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        letterSpacing = 0.5.sp
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B0F19)
@Composable
private fun AdminAuthViewLockedPreview() {
    AdminAuthView(
        isProvisioned = true,
        lockoutRemainingSeconds = 24L,
        authError = null,
        onUnlockWithPin = {},
        onUnlockWithBiometric = {},
        onProvisionPin = {},
        palette = DarkAdminPalette
    )
}

@Preview(showBackground = true, backgroundColor = 0xFFF8FAFC)
@Composable
private fun AdminAuthViewSetupSunlightPreview() {
    AdminAuthView(
        isProvisioned = false,
        lockoutRemainingSeconds = 0L,
        authError = null,
        onUnlockWithPin = {},
        onUnlockWithBiometric = {},
        onProvisionPin = {},
        gloveFriendly = true,
        palette = SunlightAdminPalette
    )
}
