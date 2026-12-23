package looksee.angelll.com.uifiles

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import aws.sdk.kotlin.services.cognitoidentityprovider.model.CodeMismatchException
import aws.sdk.kotlin.services.cognitoidentityprovider.model.ExpiredCodeException
import aws.sdk.kotlin.services.cognitoidentityprovider.model.LimitExceededException
import com.amplifyframework.auth.AuthException
import com.amplifyframework.kotlin.core.Amplify
import kotlinx.coroutines.launch
import looksee.angelll.com.viewmodels.*

private val LoginBg = Color(0xFF0F0F1A)
private val LoginFieldBg = Color(0xFF2E2E3D)
private val LoginAccent = Color(0xFF387DFF)

@Composable
fun LoginScreen(
    vm: AuthViewModel,
    authState: AuthState,
    onNavigate: (String) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var isLoggingIn by remember { mutableStateOf(false) }

    var showVerificationDialog by remember { mutableStateOf(false) }
    var verificationCode by remember { mutableStateOf("") }
    var deliveryMessage by remember { mutableStateOf("") }
    var verificationError by remember { mutableStateOf("") }
    var isVerifying by remember { mutableStateOf(false) }
    var isSendingCode by remember { mutableStateOf(false) }

    var newPasswordInput by remember { mutableStateOf("") }
    var newPasswordVisible by remember { mutableStateOf(false) }

    val focusManager = LocalFocusManager.current
    val coroutineScope = rememberCoroutineScope()
    val sanitizedEmail = email.trim().lowercase()

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = LoginFieldBg,
        unfocusedContainerColor = LoginFieldBg,
        disabledContainerColor = LoginFieldBg.copy(alpha = 0.75f),
        focusedBorderColor = LoginAccent.copy(alpha = 0.6f),
        unfocusedBorderColor = LoginAccent.copy(alpha = 0.3f),
        disabledBorderColor = LoginAccent.copy(alpha = 0.25f),
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        disabledTextColor = Color.White.copy(alpha = 0.75f),
        disabledPlaceholderColor = Color.White.copy(alpha = 0.45f),
        disabledTrailingIconColor = Color.White.copy(alpha = 0.5f)
    )

    LaunchedEffect(vm.errorMessage) {
        if (vm.errorMessage.contains("already signed in", ignoreCase = true)) {
            vm.signOut()
        }
    }

    LaunchedEffect(vm.isSignedIn) {
        if (vm.isSignedIn) {
            authState.resolveTierSync(hasActiveSubscription = vm.hasActiveSubscription)
            onNavigate("main")
        }
    }

    fun requestVerificationCode(targetEmail: String) {
        if (isSendingCode || targetEmail.isEmpty()) return
        isSendingCode = true
        verificationError = ""
        deliveryMessage = ""
        coroutineScope.launch {
            try {
                Amplify.Auth.resendSignUpCode(targetEmail)
                deliveryMessage = "A new verification code was sent to $targetEmail."
            } catch (e: AuthException) {
                verificationError = when (e.cause) {
                    is LimitExceededException -> "Too many attempts. Please wait a moment and try again."
                    else -> e.localizedMessage ?: "Failed to resend code."
                }
            } catch (e: Exception) {
                verificationError = e.localizedMessage ?: "Failed to resend code."
            } finally {
                isSendingCode = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LoginBg)
            .systemBarsPadding()
            .imePadding()
            .pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(300.dp)
                .offset(y = (-100).dp)
                .background(Brush.radialGradient(listOf(LoginAccent.copy(alpha = 0.12f), Color.Transparent)))
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 28.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painter = painterResource(id = looksee.angelll.com.R.drawable.looksee_logo),
                contentDescription = "LookSee Logo",
                modifier = Modifier
                    .fillMaxWidth(0.85f)
                    .aspectRatio(1f)
            )

            Text(
                "Sign in to continue",
                color = Color.White.copy(alpha = 0.4f),
                fontSize = 14.sp
            )

            Spacer(modifier = Modifier.height(32.dp))

            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Email", color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp)
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        placeholder = { Text("you@example.com", color = Color.White.copy(alpha = 0.5f)) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                        colors = fieldColors,
                        enabled = !isLoggingIn,
                        singleLine = true
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Password", color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp)
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it.trimEnd() },
                        placeholder = { Text("••••••••", color = Color.White.copy(alpha = 0.5f)) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            val image = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = image,
                                    contentDescription = if (passwordVisible) "Hide password" else "Show password",
                                    tint = Color.Gray
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = fieldColors,
                        enabled = !isLoggingIn,
                        singleLine = true
                    )
                }

                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    Text(
                        "Forgot password?",
                        color = LoginAccent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable(enabled = !isLoggingIn) {
                            vm.errorMessage = ""
                            onNavigate("forgot_password")
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (vm.errorMessage.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(vm.errorMessage, color = Color.Red, fontSize = 12.sp)

                    if (vm.errorMessage.contains("verif", ignoreCase = true) && sanitizedEmail.isNotEmpty() && password.isNotEmpty()) {
                        Text(
                            text = "Enter verification code",
                            color = LoginAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable(enabled = !isLoggingIn) {
                                focusManager.clearFocus()
                                showVerificationDialog = true
                            }
                        )
                    }
                }
            }

            if (vm.isSignedIn) {
                Text(
                    "Signed in successfully!",
                    color = Color.Green,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Button(
                onClick = {
                    if (isLoggingIn) return@Button
                    focusManager.clearFocus()
                    isLoggingIn = true
                    vm.errorMessage = ""
                    coroutineScope.launch {
                        try {
                            try { if (Amplify.Auth.fetchAuthSession().isSignedIn) Amplify.Auth.signOut() } catch (_: Exception) {}
                            val success = vm.signInSync(sanitizedEmail, password)
                            if (success) {
                                authState.resolveTierSync(hasActiveSubscription = vm.hasActiveSubscription)
                                onNavigate("main")
                            } else if (vm.errorMessage.contains("verif", ignoreCase = true) && sanitizedEmail.isNotEmpty()) {
                                verificationCode = ""
                                deliveryMessage = ""
                                verificationError = ""
                                showVerificationDialog = true
                                requestVerificationCode(sanitizedEmail)
                            }
                        } finally {
                            isLoggingIn = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LoginAccent,
                    disabledContainerColor = LoginAccent.copy(alpha = 0.5f)
                ),
                enabled = sanitizedEmail.isNotEmpty() && password.isNotEmpty() && !isLoggingIn
            ) {
                if (isLoggingIn) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Sign In", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(14.dp), tint = Color.White)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HorizontalDivider(modifier = Modifier.weight(1f), color = Color.White.copy(alpha = 0.1f))
                Text("or", color = Color.White.copy(alpha = 0.3f), fontSize = 12.sp)
                HorizontalDivider(modifier = Modifier.weight(1f), color = Color.White.copy(alpha = 0.1f))
            }

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = {
                    focusManager.clearFocus()
                    coroutineScope.launch {
                        try { Amplify.Auth.signOut() } catch (_: Exception) {}
                        onNavigate("main")
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.07f)),
                border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.1f)),
                enabled = !isLoggingIn
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Person, contentDescription = null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(14.dp))
                    Text("Continue as Guest", color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Don't have an account? ", color = Color.White.copy(alpha = 0.4f), fontSize = 13.sp)
                Text(
                    "Sign up",
                    color = LoginAccent,
                    fontSize = 13.sp,
                    modifier = Modifier.clickable(enabled = !isLoggingIn) {
                        focusManager.clearFocus()
                        onNavigate("signup")
                    }
                )
            }

            Spacer(modifier = Modifier.height(52.dp))
        }
    }

    // Force-change temporary password dialog (matches iOS Login.swift)
    if (vm.requiresNewPassword) {
        AlertDialog(
            onDismissRequest = {
                newPasswordInput = ""
                vm.requiresNewPassword = false
                vm.errorMessage = ""
            },
            title = { Text("Update Password", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Your account has a temporary password. Please create a new permanent password.",
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.75f)
                    )
                    OutlinedTextField(
                        value = newPasswordInput,
                        onValueChange = { newPasswordInput = it.trimEnd() },
                        placeholder = { Text("New Password", color = Color.White.copy(alpha = 0.5f)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        visualTransformation = if (newPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            val icon = if (newPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff
                            IconButton(onClick = { newPasswordVisible = !newPasswordVisible }) {
                                Icon(icon, contentDescription = if (newPasswordVisible) "Hide password" else "Show password", tint = Color.Gray)
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = fieldColors
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { vm.confirmNewPassword(newPasswordInput) },
                    enabled = newPasswordInput.isNotEmpty()
                ) {
                    Text("Update & Sign In", color = LoginAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        newPasswordInput = ""
                        vm.requiresNewPassword = false
                        vm.errorMessage = ""
                    }
                ) {
                    Text("Cancel", color = Color.Gray)
                }
            },
            containerColor = LoginFieldBg
        )
    }

    // Email Verification Dialog (matches iOS Login.swift verification sheet)
    if (showVerificationDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!isVerifying && !isSendingCode) {
                    showVerificationDialog = false
                    verificationCode = ""
                }
            },
            title = { Text("Verify Email", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Enter the 6-digit verification code for $sanitizedEmail.",
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.75f)
                    )
                    OutlinedTextField(
                        value = verificationCode,
                        onValueChange = { input ->
                            verificationCode = input.filter { it.isDigit() }.take(6)
                        },
                        placeholder = { Text("Verification code", color = Color.White.copy(alpha = 0.5f)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = fieldColors,
                        enabled = !isVerifying && !isSendingCode
                    )
                    if (deliveryMessage.isNotEmpty()) {
                        Text(deliveryMessage, fontSize = 12.sp, color = Color.White.copy(alpha = 0.7f))
                    }
                    if (verificationError.isNotEmpty()) {
                        Text(verificationError, fontSize = 12.sp, color = Color.Red)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isVerifying && !isSendingCode && verificationCode.trim().length == 6,
                    onClick = {
                        val code = verificationCode.trim()
                        if (isVerifying || isSendingCode || code.length != 6) return@TextButton
                        isVerifying = true
                        verificationError = ""
                        coroutineScope.launch {
                            try {
                                val result = Amplify.Auth.confirmSignUp(sanitizedEmail, code)
                                if (result.isSignUpComplete) {
                                    verificationCode = ""
                                    showVerificationDialog = false
                                    vm.errorMessage = ""
                                    isLoggingIn = true
                                    val ok = vm.signInSync(sanitizedEmail, password)
                                    isLoggingIn = false
                                    if (ok) {
                                        authState.resolveTierSync(hasActiveSubscription = vm.hasActiveSubscription)
                                        onNavigate("main")
                                    }
                                } else {
                                    verificationError = "Verification incomplete. Please check the code."
                                }
                            } catch (e: AuthException) {
                                verificationError = when (e.cause) {
                                    is CodeMismatchException -> "That verification code is incorrect. Please try again."
                                    is ExpiredCodeException -> "Your verification code has expired. Please request a new code."
                                    else -> e.localizedMessage ?: "Unable to verify your account right now. Please try again."
                                }
                            } catch (e: Exception) {
                                verificationError = e.localizedMessage ?: "Verification failed."
                            } finally {
                                isVerifying = false
                            }
                        }
                    }
                ) {
                    Text(
                        if (isVerifying) "Verifying…" else "Verify Email",
                        color = LoginAccent,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        enabled = !isVerifying && !isSendingCode,
                        onClick = { requestVerificationCode(sanitizedEmail) }
                    ) {
                        Text(if (isSendingCode) "Requesting code…" else "Resend Code", color = Color.White.copy(alpha = 0.75f))
                    }
                    TextButton(
                        enabled = !isVerifying && !isSendingCode,
                        onClick = {
                            showVerificationDialog = false
                            verificationCode = ""
                        }
                    ) {
                        Text("Close", color = Color.Gray)
                    }
                }
            },
            containerColor = LoginFieldBg
        )
    }
}
