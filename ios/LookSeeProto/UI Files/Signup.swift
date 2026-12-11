//
//  Signup.swift
//  LookSeeProto
//
//  Created by Sheenan Ahsan on 2/27/26.
//


import SwiftUI
import Amplify
import AWSCognitoAuthPlugin

struct Signup: View {
    @Environment(\.dismiss) private var dismiss

    @State private var username = ""
    @State private var email = ""
    @State private var password = ""
    @State private var confirmPassword = ""
    @State private var verificationCode = ""
    @State private var isPasswordVisible = false
    @State private var isConfirmPasswordVisible = false
    
    @State private var message = ""
    @State private var isLoading = false
    @State private var showVerification = false
    @State private var isBusinessAccount: Bool
    
    @EnvironmentObject var vm: AuthViewModel
    @EnvironmentObject var authState: AuthState

    var onSignupSuccess: (String, Bool) -> Void
    var onGoToLogin: () -> Void

    init(
        initialBusinessAccount: Bool = false,
        onSignupSuccess: @escaping (String, Bool) -> Void,
        onGoToLogin: @escaping () -> Void
    ) {
        _isBusinessAccount = State(initialValue: initialBusinessAccount)
        self.onSignupSuccess = onSignupSuccess
        self.onGoToLogin = onGoToLogin
    }

    private var sanitizedEmail: String {
        email.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }
    
    private func isValidPassword(_ pass: String) -> Bool {
        let passwordRegex = "^(?=.*[A-Z])(?=.*[a-z])(?=.*[0-9])(?=.*[^A-Za-z0-9]).{8,}$"
        return NSPredicate(format: "SELF MATCHES %@", passwordRegex).evaluate(with: pass)
    }
    
    private func hideKeyboard() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }

    var body: some View {
        ZStack {
            Color(red: 0.06, green: 0.06, blue: 0.10).ignoresSafeArea()
                .onTapGesture { hideKeyboard() }
            
            Circle().fill(Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.12)).frame(width: 300, height: 300).blur(radius: 60).offset(y: -100)

            ScrollView {
                VStack(spacing: 0) {
                    VStack(spacing: 2) {
                        Image("LookSee_Logo").resizable().scaledToFit().frame(width: 350, height: 300)
                        Text(showVerification ? "Check your email" : "Create your account").font(.subheadline).foregroundStyle(Color.white.opacity(0.4))
                    }
                    .padding(.top, 20)

                    VStack(spacing: 14) {
                        if !showVerification {
                            // MARK: - SIGNUP FORM
                            VStack(alignment: .leading, spacing: 6) {
                                Text("Unique Username").font(.caption).foregroundStyle(Color.white.opacity(0.9))
                                TextField(
                                    "username",
                                    text: $username,
                                    prompt: Text("username").foregroundStyle(Color.white.opacity(0.6))
                                )
                                    .textInputAutocapitalization(.never)
                                    .autocorrectionDisabled(true)
                                    .padding(14).background(Color(red: 0.18, green: 0.18, blue: 0.24)).foregroundStyle(.white).cornerRadius(12)
                                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.3), lineWidth: 0.5)).colorScheme(.dark)
                                    .onChange(of: username) { _, newValue in
                                        username = newValue.lowercased().filter { "abcdefghijklmnopqrstuvwxyz0123456789_".contains($0) }
                                    }
                            }
                            
                            VStack(alignment: .leading, spacing: 6) {
                                Text("Email").font(.caption).foregroundStyle(Color.white.opacity(0.9))
                                TextField(
                                    "Email",
                                    text: $email,
                                    prompt: Text("you@example.com").foregroundStyle(Color.white.opacity(0.6))
                                )
                                    .keyboardType(.emailAddress).autocorrectionDisabled(true).textInputAutocapitalization(.never)
                                    .padding(14).background(Color(red: 0.18, green: 0.18, blue: 0.24)).foregroundStyle(.white).cornerRadius(12)
                                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.3), lineWidth: 0.5)).colorScheme(.dark)
                            }

                            VStack(alignment: .leading, spacing: 6) {
                                Text("Password").font(.caption).foregroundStyle(Color.white.opacity(0.9))
                                SignupRevealablePasswordField(
                                    title: "Password",
                                    plainPrompt: "Enter your password",
                                    securePrompt: "••••••••",
                                    text: $password,
                                    isVisible: $isPasswordVisible,
                                    hideLabel: "Hide password",
                                    showLabel: "Show password"
                                )
                                
                                if !password.isEmpty && !isValidPassword(password) {
                                    Text("Requires 8+ chars, 1 uppercase, 1 lowercase, 1 number, and 1 special char.")
                                        .font(.system(size: 11)).foregroundStyle(.red).padding(.leading, 4)
                                }
                            }

                            VStack(alignment: .leading, spacing: 6) {
                                Text("Confirm Password").font(.caption).foregroundStyle(Color.white.opacity(0.9))
                                SignupRevealablePasswordField(
                                    title: "Confirm Password",
                                    plainPrompt: "Retype your password",
                                    securePrompt: "Retype your password",
                                    text: $confirmPassword,
                                    isVisible: $isConfirmPasswordVisible,
                                    hideLabel: "Hide confirmation password",
                                    showLabel: "Show confirmation password"
                                )

                                if !confirmPassword.isEmpty && password != confirmPassword {
                                    Text("Passwords do not match.")
                                        .font(.system(size: 11)).foregroundStyle(.red).padding(.leading, 4)
                                }
                            }

                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Business Account").font(.subheadline).foregroundStyle(.white)
                                    Text("Continue to business plans after verification").font(.caption).foregroundStyle(Color.white.opacity(0.4))
                                }
                                Spacer()
                                Toggle("", isOn: $isBusinessAccount).tint(Color(red: 0.22, green: 0.49, blue: 1.00))
                            }
                            .padding(14).background(Color(red: 0.18, green: 0.18, blue: 0.24)).cornerRadius(12).overlay(RoundedRectangle(cornerRadius: 12).stroke(Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.3), lineWidth: 0.5))
                            
                        } else {
                            // MARK: - VERIFICATION FORM
                            VStack(alignment: .leading, spacing: 6) {
                                Text("Enter 6-Digit Code").font(.caption).foregroundStyle(Color.white.opacity(0.9))
                                TextField(
                                    "Verification Code",
                                    text: $verificationCode,
                                    prompt: Text("123456").foregroundStyle(Color.white.opacity(0.6))
                                )
                                    .keyboardType(.numberPad)
                                    .font(.system(size: 24, weight: .bold, design: .monospaced))
                                    .multilineTextAlignment(.center)
                                    .padding(14).background(Color(red: 0.18, green: 0.18, blue: 0.24)).foregroundStyle(.white).cornerRadius(12)
                                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.3), lineWidth: 0.5)).colorScheme(.dark)
                            }
                        }

                        if !message.isEmpty {
                            Text(message).font(.caption).foregroundStyle(message.contains("successful") || message.contains("verified") ? .green : .red).frame(maxWidth: .infinity, alignment: .leading)
                        }

                        Button {
                            if showVerification { verifyCode() } else { signUp() }
                        } label: {
                            HStack(spacing: 8) {
                                if isLoading {
                                    ProgressView().tint(.white)
                                } else {
                                    Text(showVerification ? "Verify Account" : "Create Account").font(.system(size: 16, weight: .semibold))
                                    Image(systemName: "arrow.right").font(.system(size: 14, weight: .semibold))
                                }
                            }
                            .foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 16).background(Color(red: 0.22, green: 0.49, blue: 1.00)).cornerRadius(14)
                            .opacity(isLoading || (showVerification ? verificationCode.count < 6 : (sanitizedEmail.isEmpty || username.isEmpty || !isValidPassword(password) || confirmPassword.isEmpty || password != confirmPassword)) ? 0.5 : 1)
                        }
                        .disabled(isLoading || (showVerification ? verificationCode.count < 6 : (sanitizedEmail.isEmpty || username.isEmpty || !isValidPassword(password) || confirmPassword.isEmpty || password != confirmPassword)))
                        .padding(.top, 16)

                        if !showVerification {
                            Button { onGoToLogin() } label: {
                                HStack(spacing: 0) {
                                    Text("Already have an account? ").foregroundStyle(Color.white.opacity(0.4))
                                    Text("Sign in").foregroundStyle(Color(red: 0.22, green: 0.49, blue: 1.00))
                                }.font(.footnote)
                            }
                            .padding(.top, 8)
                        }
                    }
                    .padding(.horizontal, 28).padding(.bottom, 52)
                }
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button { dismiss() } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 24))
                        .foregroundStyle(.gray.opacity(0.8))
                }
            }
        }
    }

    // MARK: - AWS Logic
    func signUp() {
        guard password == confirmPassword else {
            message = "Passwords do not match."
            return
        }

        isLoading = true
        message = ""
        Task {
            do {
                let result = try await AuthService.shared.signUp(
                    username: sanitizedEmail,
                    password: password,
                    email: sanitizedEmail
                )
                
                if result.isSignUpComplete {
                    await completeSignupAndSignIn()
                } else {
                    withAnimation { showVerification = true }
                    message = "Code sent! Please check your email."
                }
            } catch {
                message = friendlySignUpMessage(for: error)
            }
            isLoading = false
        }
    }

    private func friendlySignUpMessage(for error: Error) -> String {
        let combined = "\(error.localizedDescription) \(String(describing: error))".lowercased()

        if combined.contains("disposable") || combined.contains("temporary email") {
            return "Temporary or disposable email addresses aren't allowed. Please use a permanent email address."
        }

        if combined.contains("valid email") || combined.contains("invalid email") {
            return "Please enter a valid email address."
        }

        if combined.contains("usernameexists") || combined.contains("already exists") {
            return "An account with this email already exists. Please sign in instead."
        }

        if combined.contains("invalidpassword") || combined.contains("password did not conform") {
            return "Password must be at least 8 characters with uppercase, lowercase, a number, and a special character."
        }

        if combined.contains("limitexceeded") || combined.contains("toomanyrequests") {
            return "Too many attempts. Please wait a moment and try again."
        }

        if let authError = error as? AuthError {
            var msg = authError.errorDescription.trimmingCharacters(in: .whitespacesAndNewlines)
            if let range = msg.range(of: "PreSignUp failed with error ", options: .caseInsensitive) {
                msg = String(msg[range.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
            }
            if !msg.isEmpty && !msg.lowercased().contains("autherror") && !msg.lowercased().contains("operation couldn") {
                return msg
            }
        }

        return "Could not create your account right now. Please check your details and try again."
    }
    
    func verifyCode() {
        isLoading = true
        message = ""
        Task {
            do {
                let result = try await Amplify.Auth.confirmSignUp(
                    for: sanitizedEmail,
                    confirmationCode: verificationCode.trimmingCharacters(in: .whitespacesAndNewlines)
                )
                if result.isSignUpComplete {
                    await completeSignupAndSignIn()
                } else {
                    message = "Verification incomplete. Please check the code."
                }
            } catch let error as AuthError {
                if let cognitoError = error.underlyingError as? AWSCognitoAuthError {
                    switch cognitoError {
                    case .codeMismatch:
                        message = "That verification code is incorrect. Please try again."

                    case .codeExpired:
                        message = "Your verification code has expired. Please request a new code."

                    default:
                        message = "Unable to verify your account right now. Please try again."
                    }
                } else {
                    message = "Unable to verify your account. Check your connection and try again."
                }
            } catch {
                message = "Unable to verify your account. Please try again."
            }
            isLoading = false
        }
    }

    private func completeSignupAndSignIn() async {
        vm.pendingUsernameToSave = username
        _ = await Amplify.Auth.signOut()

        let signedIn = await vm.signInAndLoad(
            username: sanitizedEmail,
            password: password
        )

        guard signedIn else {
            message = vm.errorMessage.isEmpty
                ? "Account verified. Please sign in from the login screen."
                : vm.errorMessage
            return
        }

        await authState.resolveTier()

        message = isBusinessAccount
            ? "Account verified! Opening business plans..."
            : "Account verified! You are signed in."

        try? await Task.sleep(nanoseconds: 650_000_000)
        onSignupSuccess(sanitizedEmail, isBusinessAccount)
    }
}


private struct SignupRevealablePasswordField: View {
    let title: String
    let plainPrompt: String
    let securePrompt: String
    @Binding var text: String
    @Binding var isVisible: Bool
    let hideLabel: String
    let showLabel: String
    @FocusState private var activeField: Field?

    private enum Field { case secure, plain }

    var body: some View {
        HStack(spacing: 10) {
            ZStack(alignment: .leading) {
                TextField(
                    title,
                    text: $text,
                    prompt: Text(plainPrompt).foregroundStyle(Color.white.opacity(0.6))
                )
                .focused($activeField, equals: .plain)
                .textContentType(.newPassword)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled(true)
                .opacity(isVisible ? 1 : 0)
                .allowsHitTesting(isVisible)

                SecureField(
                    title,
                    text: $text,
                    prompt: Text(securePrompt).foregroundStyle(Color.white.opacity(0.6))
                )
                .focused($activeField, equals: .secure)
                .textContentType(.newPassword)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled(true)
                .opacity(isVisible ? 0 : 1)
                .allowsHitTesting(!isVisible)
            }
            .frame(height: 22)

            Button {
                let wasFocused = (activeField != nil)
                var tx = Transaction()
                tx.disablesAnimations = true
                withTransaction(tx) {
                    isVisible.toggle()
                    if wasFocused {
                        activeField = isVisible ? .plain : .secure
                    }
                }
            } label: {
                Image(systemName: isVisible ? "eye.slash.fill" : "eye.fill")
                    .foregroundStyle(Color.white.opacity(0.75))
                    .frame(width: 24, height: 24)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isVisible ? hideLabel : showLabel)
        }
        .padding(14)
        .background(Color(red: 0.18, green: 0.18, blue: 0.24))
        .foregroundStyle(.white)
        .cornerRadius(12)
        .overlay(
            RoundedRectangle(cornerRadius: 12)
                .stroke(Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.3), lineWidth: 0.5)
        )
        .colorScheme(.dark)
    }
}
