package looksee.angelll.com.uifiles

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplifyframework.kotlin.core.Amplify
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import looksee.angelll.com.services.AuthService
import looksee.angelll.com.uifiles.LookSeeCard
import looksee.angelll.com.viewmodels.AuthViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignupScreen(
    vm: AuthViewModel,
    initialBusinessAccount: Boolean = false,
    onSignupSuccess: (String, Boolean) -> Unit,
    onNavigate: (String) -> Unit
) {
    var email by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var isBusinessAccount by remember { mutableStateOf(initialBusinessAccount) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var confirmPasswordVisible by remember { mutableStateOf(false) }
    var verificationCode by remember { mutableStateOf("") }


    var showVerification by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    val coroutineScope = rememberCoroutineScope()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    val isValidPassword = { pass: String ->
        val passwordRegex = "^(?=.*[A-Z])(?=.*[a-z])(?=.*[0-9])(?=.*[^A-Za-z0-9]).{8,}$".toRegex()
        passwordRegex.matches(pass)
    }

    val sanitizedEmail = email.trim().lowercase()

    fun friendlySignUpMessage(error: Exception): String {
        val combined = "${error.localizedMessage.orEmpty()} $error ${error.cause}".lowercase()
        return when {
            combined.contains("disposable") || combined.contains("temporary email") ->
                "Temporary or disposable email addresses aren't allowed. Please use a permanent email address."
            combined.contains("valid email") || combined.contains("invalid email") ->
                "Please enter a valid email address."
            combined.contains("usernameexists") || combined.contains("already exists") ->
                "An account with this email already exists. Please sign in instead."
            combined.contains("invalidpassword") || combined.contains("password did not conform") ->
                "Password must be at least 8 characters with uppercase, lowercase, a number, and a special character."
            combined.contains("limitexceeded") || combined.contains("toomanyrequests") ->
                "Too many attempts. Please wait a moment and try again."
            else -> {
                var msg = error.localizedMessage?.trim().orEmpty()
                val marker = "PreSignUp failed with error "
                val idx = msg.indexOf(marker, ignoreCase = true)
                if (idx >= 0) msg = msg.substring(idx + marker.length).trim()
                if (msg.isNotEmpty() && !msg.lowercase().contains("authexception")) {
                    msg
                } else {
                    "Could not create your account right now. Please check your details and try again."
                }
            }
        }
    }

    suspend fun completeSignupAndSignIn() {
        vm.pendingUsernameToSave = username
        try { Amplify.Auth.signOut() } catch (_: Exception) {}
        val signedIn = vm.signInSync(sanitizedEmail, password)
        if (!signedIn) {
            message = vm.errorMessage.ifEmpty { "Account verified. Please sign in from the login screen." }
            return
        }
        message = if (isBusinessAccount) {
            "Account verified! Opening business plans..."
        } else {
            "Account verified! You are signed in."
        }
        delay(650)
        onSignupSuccess(sanitizedEmail, isBusinessAccount)
    }

    val signUp: () -> Unit = {
        if (password != confirmPassword) {
            message = "Passwords do not match."
        } else {
            isLoading = true
            message = ""
            val group = if (isBusinessAccount) "business" else "guest"
            coroutineScope.launch {
                try {
                    val result = AuthService.signUp(username, password, sanitizedEmail, group)
                    if (result.isSignUpComplete) {
                        completeSignupAndSignIn()
                    } else {
                        vm.pendingUsernameToSave = username
                        showVerification = true
                        message = "Code sent! Please check your email."
                    }
                } catch (e: Exception) {
                    message = friendlySignUpMessage(e)
                } finally {
                    isLoading = false
                }
            }
        }
    }

    val verifyCode: () -> Unit = {
        isLoading = true
        message = ""
        coroutineScope.launch {
            try {
                val result = Amplify.Auth.confirmSignUp(sanitizedEmail, verificationCode.trim())
                if (result.isSignUpComplete) {
                    completeSignupAndSignIn()
                } else {
                    message = "Verification incomplete. Please check the code."
                }
            } catch (error: com.amplifyframework.auth.AuthException) {
                if (error.cause is aws.sdk.kotlin.services.cognitoidentityprovider.model.CodeMismatchException) {
                    message = "That verification code is incorrect. Please try again."
                } else if (error.cause is aws.sdk.kotlin.services.cognitoidentityprovider.model.ExpiredCodeException) {
                    message = "Your verification code has expired. Please request a new code."
                } else {
                    message = "Unable to verify your account right now. Please try again."
                }
            } catch (_: Exception) {
                message = "Unable to verify your account. Please try again."
            } finally {
                isLoading = false
            }
        }
    }

    

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F0F1A))
            .systemBarsPadding()
            .imePadding()
            .pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) },
        contentAlignment = Alignment.TopCenter
    ) {
        // Glow effect
        Box(
            modifier = Modifier
                .size(300.dp)
                .offset(y = (-100).dp)
                .background(Brush.radialGradient(listOf(Color(0xFF387DFF).copy(alpha = 0.12f), Color.Transparent)))
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Image(
                    painter = painterResource(id = looksee.angelll.com.R.drawable.looksee_logo),
                    contentDescription = "LookSee Logo",
                    modifier = Modifier
                        .fillMaxWidth(0.85f)
                        .aspectRatio(1f)
                )
                Text(
                    text = if (showVerification) "Check your email" else "Create your account",
                    color = Color.White.copy(alpha = 0.4f),
                    fontSize = 14.sp
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (!showVerification) {
                // SIGNUP FORM
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    VStackLabel(label = "Unique Username") {
                        OutlinedTextField(
                            value = username,
                            onValueChange = { newValue ->
                                username = newValue.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }
                            },
                            placeholder = { Text("username", color = Color.White.copy(alpha = 0.6f)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                disabledTextColor = Color.White.copy(alpha = 0.75f),
                                focusedContainerColor = Color(0xFF2E2E3D),
                                unfocusedContainerColor = Color(0xFF2E2E3D),
                                disabledContainerColor = Color(0xFF2E2E3D).copy(alpha = 0.75f),
                                focusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.5f),
                                unfocusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.3f),
                                disabledBorderColor = Color(0xFF387DFF).copy(alpha = 0.25f)
                            )
                        )
                    }

                    VStackLabel(label = "Email") {
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it },
                            placeholder = { Text("you@example.com", color = Color.White.copy(alpha = 0.6f)) },
                            modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                disabledTextColor = Color.White.copy(alpha = 0.75f),
                                focusedContainerColor = Color(0xFF2E2E3D),
                                unfocusedContainerColor = Color(0xFF2E2E3D),
                                disabledContainerColor = Color(0xFF2E2E3D).copy(alpha = 0.75f),
                                focusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.5f),
                                unfocusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.3f),
                                disabledBorderColor = Color(0xFF387DFF).copy(alpha = 0.25f)
                            )
                        )
                    }

                    VStackLabel(label = "Password") {
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it.trimEnd() },
                            placeholder = { Text("••••••••", color = Color.White.copy(alpha = 0.6f)) },
                            modifier = Modifier.fillMaxWidth(),
                            visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                val image = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff
                                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                    Icon(imageVector = image, contentDescription = if (passwordVisible) "Hide password" else "Show password", tint = Color.White.copy(alpha = 0.6f))
                                }
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                disabledTextColor = Color.White.copy(alpha = 0.75f),
                                focusedContainerColor = Color(0xFF2E2E3D),
                                unfocusedContainerColor = Color(0xFF2E2E3D),
                                disabledContainerColor = Color(0xFF2E2E3D).copy(alpha = 0.75f),
                                focusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.5f),
                                unfocusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.3f),
                                disabledBorderColor = Color(0xFF387DFF).copy(alpha = 0.25f)
                            )
                        )
                        if (password.isNotEmpty() && !isValidPassword(password)) {
                            Text(
                                "Requires 8+ chars, 1 uppercase, 1 lowercase, 1 number, and 1 special char.",
                                color = Color.Red,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                            )
                        }
                    }

                    VStackLabel(label = "Confirm Password") {
                        OutlinedTextField(
                            value = confirmPassword,
                            onValueChange = { confirmPassword = it.trimEnd() },
                            placeholder = { Text("Retype your password", color = Color.White.copy(alpha = 0.6f)) },
                            modifier = Modifier.fillMaxWidth(),
                            visualTransformation = if (confirmPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                val image = if (confirmPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff
                                IconButton(onClick = { confirmPasswordVisible = !confirmPasswordVisible }) {
                                    Icon(imageVector = image, contentDescription = if (confirmPasswordVisible) "Hide password" else "Show password", tint = Color.White.copy(alpha = 0.6f))
                                }
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                disabledTextColor = Color.White.copy(alpha = 0.75f),
                                focusedContainerColor = Color(0xFF2E2E3D),
                                unfocusedContainerColor = Color(0xFF2E2E3D),
                                disabledContainerColor = Color(0xFF2E2E3D).copy(alpha = 0.75f),
                                focusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.5f),
                                unfocusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.3f),
                                disabledBorderColor = Color(0xFF387DFF).copy(alpha = 0.25f)
                            )
                        )
                        if (confirmPassword.isNotEmpty() && password != confirmPassword) {
                            Text(
                                "Passwords do not match.",
                                color = Color.Red,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                            )
                        }
                    }

                    // Business Account Toggle
                    LookSeeCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Business Account", color = Color.White, fontSize = 15.sp)
                                Text("Continue to business plans after verification", color = Color.White.copy(alpha = 0.4f), fontSize = 12.sp)
                            }
                            Switch(
                                checked = isBusinessAccount,
                                onCheckedChange = { isBusinessAccount = it },
                                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF387DFF))
                            )
                        }
                    }
                }
            } else {
                // VERIFICATION FORM
                VStackLabel(label = "Enter 6-Digit Code") {
                    OutlinedTextField(
                        value = verificationCode,
                        onValueChange = { if (it.length <= 6) verificationCode = it },
                        placeholder = { Text("123456", color = Color.White.copy(alpha = 0.6f), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        textStyle = LocalTextStyle.current.copy(textAlign = TextAlign.Center, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color(0xFF2E2E3D),
                            unfocusedContainerColor = Color(0xFF2E2E3D),
                            focusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.5f),
                            unfocusedBorderColor = Color(0xFF387DFF).copy(alpha = 0.3f)
                        )
                    )
                }
            }

            if (message.isNotEmpty()) {
                Text(
                    message,
                    color = if (message.contains("successful", ignoreCase = true) || message.contains("verified", ignoreCase = true) || message.contains("Code sent", ignoreCase = true)) Color.Green else Color.Red,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            val canSubmit = if (showVerification) verificationCode.length >= 6 else (email.isNotEmpty() && username.isNotEmpty() && isValidPassword(password) && confirmPassword.isNotEmpty() && password == confirmPassword)

            Button(
                onClick = { if (showVerification) verifyCode() else signUp() },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF387DFF), disabledContainerColor = Color(0xFF387DFF).copy(alpha = 0.5f)),
                enabled = canSubmit && !isLoading
            ) {
                if (isLoading) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (showVerification) "Verify Account" else "Create Account", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }
            }

            if (!showVerification) {
                TextButton(onClick = { onNavigate("login") }, modifier = Modifier.padding(top = 8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Already have an account?", color = Color.White.copy(alpha = 0.4f), fontSize = 12.sp)
                        Text("Sign in", color = Color(0xFF387DFF), fontSize = 12.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(52.dp))
        }
    }
}

@Composable
fun VStackLabel(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp)
        content()
    }
}
