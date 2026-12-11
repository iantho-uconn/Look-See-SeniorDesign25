//
//  Login.swift
//  LookSeeProto
//
//  Created by Christian Barbara on 11/17/25.
//


import SwiftUI
import Amplify
import AWSCognitoAuthPlugin

struct Login: View {
    @ObservedObject var vm: AuthViewModel
    @EnvironmentObject var authState: AuthState

    @State private var username = ""
    @State private var password = ""
    @State private var showForgotPassword = false
    
    // NEW: State for the temporary password prompt
    @State private var newPasswordInput = ""
    
    @State private var showVerificationSheet = false
    @State private var verificationCode = ""
    @State private var deliveryMessage = ""
    @State private var verificationError = ""
    @State private var isSigningIn = false
    @State private var isVerifying = false
    @State private var isSendingCode = false

    @FocusState private var IsKeyboard: Bool


    var onSignedIn: () -> Void
    var onGoToSignup: () -> Void
    var onContinueAsGuest: () -> Void
    
    // 🚀 THE FIX: Sanitizes email so iOS AutoFill doesn't cause AWS errors
    private var sanitizedUsername: String {
        username.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    // 🚀 THE FIX: Function to dismiss the keyboard when tapping the background
    private func hideKeyboard() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }

    var body: some View {
        ZStack {
            Color(red: 0.06, green: 0.06, blue: 0.10)
                .ignoresSafeArea()
                .onTapGesture { hideKeyboard() }

            Circle()
                .fill(Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.12))
                .frame(width: 300, height: 300)
                .blur(radius: 60)
                .offset(y: -100)
                .allowsHitTesting(false)

            GeometryReader { geo in
                ScrollView {
                    VStack(spacing: 0) {
                        Spacer()

                        VStack(spacing: 12) {
                            Image("LookSee_Logo")
                                .resizable()
                                .scaledToFit()
                                .frame(width: 350, height: 300)

                            Text("Sign in to continue")
                                .font(.subheadline)
                                .foregroundStyle(Color.white.opacity(0.4))
                        }

                        Spacer().frame(height: 32)

                        VStack(spacing: 14) {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("Email")
                                    .font(.caption)
                                    .foregroundStyle(Color.white.opacity(0.5))

                                TextField("you@example.com", text: $username)
                                    .textContentType(.username)
                                    .autocorrectionDisabled(true)
                                    .textInputAutocapitalization(.never)
                                    .focused($IsKeyboard)
                                    .keyboardType(.emailAddress)
                                    .padding(14)
                                    .background(Color(red: 0.18, green: 0.18, blue: 0.24))
                                    .foregroundStyle(.white)
                                    .cornerRadius(12)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 12)
                                            .stroke(
                                                Color(red: 0.22, green: 0.49, blue: 1.00)
                                                    .opacity(0.3),
                                                lineWidth: 0.5
                                            )
                                    )
                                    .colorScheme(.dark)
                            }

                            VStack(alignment: .leading, spacing: 6) {
                                Text("Password")
                                    .font(.caption)
                                    .foregroundStyle(Color.white.opacity(0.5))

                                LoginRevealablePasswordField(
                                    password: $password,
                                    isKeyboard: $IsKeyboard
                                )

                                HStack {
                                    Spacer()

                                    Button("Forgot password?") {
                                        vm.errorMessage = ""
                                        showForgotPassword = true
                                    }
                                    .font(.footnote.weight(.medium))
                                    .foregroundStyle(Color(red: 0.22, green: 0.49, blue: 1.00))
                                }
                            }

                            if !vm.errorMessage.isEmpty {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(vm.errorMessage)
                                        .font(.caption)
                                        .foregroundStyle(.red)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }

                            if vm.pendingVerificationEmail == sanitizedUsername, !password.isEmpty {
                                Button("Enter verification code") {
                                    hideKeyboard()
                                    showVerificationSheet = true
                                }
                                .font(.caption.bold())
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .disabled(isSigningIn)
                            }

                            if vm.isSignedIn {
                                Text("Signed in successfully!")
                                    .font(.caption)
                                    .foregroundStyle(.green)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }

                            Button {
                                hideKeyboard()
                                startSignIn()
                            } label: {
                                HStack(spacing: 8) {
                                    Text("Sign In")
                                        .font(.system(size: 16, weight: .semibold))

                                    Image(systemName: "arrow.right")
                                        .font(.system(size: 14, weight: .semibold))
                                }
                                .foregroundStyle(.white)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 16)
                                .background(Color(red: 0.22, green: 0.49, blue: 1.00))
                                .cornerRadius(14)
                            }
                            .disabled(sanitizedUsername.isEmpty || password.isEmpty || isSigningIn)
                            .opacity(sanitizedUsername.isEmpty || password.isEmpty ? 0.5 : 1)

                            HStack(spacing: 12) {
                                Rectangle()
                                    .fill(Color.white.opacity(0.1))
                                    .frame(height: 0.5)

                                Text("or")
                                    .font(.caption)
                                    .foregroundStyle(Color.white.opacity(0.3))

                                Rectangle()
                                    .fill(Color.white.opacity(0.1))
                                    .frame(height: 0.5)
                            }

                            Button {
                                hideKeyboard()
                                Task {
                                    _ = await Amplify.Auth.signOut()
                                    
                                    await MainActor.run {
                                        onContinueAsGuest()
                                    }
                                }
                            } label: {
                                HStack(spacing: 8) {
                                    Image(systemName: "person")
                                        .font(.system(size: 14, weight: .medium))

                                    Text("Continue as Guest")
                                        .font(.system(size: 15, weight: .medium))
                                }
                                .foregroundStyle(Color.white.opacity(0.6))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 14)
                                .background(Color.white.opacity(0.07))
                                .cornerRadius(14)
                                .overlay(
                                    RoundedRectangle(cornerRadius: 14)
                                        .stroke(Color.white.opacity(0.1), lineWidth: 0.5)
                                )
                            }

                            Button {
                                hideKeyboard()
                                onGoToSignup()
                            } label: {
                                HStack(spacing: 0) {
                                    Text("Don't have an account? ")
                                        .foregroundStyle(Color.white.opacity(0.4))

                                    Text("Sign up")
                                        .foregroundStyle(Color(red: 0.22, green: 0.49, blue: 1.00))
                                }
                                .font(.footnote)
                            }
                        }
                        .disabled(isSigningIn)
                        .padding(.horizontal, 28)
                        .padding(.bottom, max(geo.safeAreaInsets.bottom + 20, 52))
                    }
                    .frame(minHeight: geo.size.height)
                }
                .contentShape(Rectangle())
                            .onTapGesture {
                                IsKeyboard = false
                            }
                .scrollDismissesKeyboard(.interactively)
            }
        }
        .onChange(of: vm.isSignedIn) { _, newValue in
            if newValue {
                Task { await authState.resolveTier() }
                onSignedIn()
            }
        }
        .sheet(isPresented: $showForgotPassword) {
            ForgotPasswordView(initialUsername: username)
        }
        
        .alert("Update Password", isPresented: $vm.requiresNewPassword) {
            SecureField("New Password", text: $newPasswordInput)
            
            Button("Update & Sign In") {
                vm.confirmNewPassword(newPassword: newPasswordInput)
            }
            
            Button("Cancel", role: .cancel) {
                newPasswordInput = ""
                vm.errorMessage = ""
            }
        } message: {
            Text("Your account has a temporary password. Please create a new permanent password.")
        }
        
        .sheet(isPresented: $showVerificationSheet) {
            if let email = vm.pendingVerificationEmail {
                NavigationStack {
                    Form {
                        Section {
                            Text("Enter the 6-digit verification code for \(email).")
                            TextField("Verification code", text: $verificationCode)
                                .keyboardType(.numberPad)
                                .textContentType(.oneTimeCode)

                            if !deliveryMessage.isEmpty {
                                Text(deliveryMessage)
                                    .foregroundStyle(.secondary)
                            }
                            if !verificationError.isEmpty {
                                Text(verificationError)
                                    .foregroundStyle(.red)
                            }
                        }

                        Section {
                            Button(isVerifying ? "Verifying…" : "Verify Email") {
                                confirmVerification(email: email)
                            }
                            .disabled(isVerifying || isSendingCode || verificationCode.count != 6)

                            Button(isSendingCode ? "Requesting code…" : "Resend Code") {
                                requestVerificationCode(email: email)
                            }
                            .disabled(isVerifying || isSendingCode)
                        }
                    }
                    .navigationTitle("Verify Email")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Close") {
                                showVerificationSheet = false
                                verificationCode = ""
                            }
                            .disabled(isSendingCode || isVerifying)
                        }
                    }
                }
                .interactiveDismissDisabled(isSendingCode || isVerifying)
            }
        }
    }

    private func startSignIn() {
        guard !isSigningIn else { return }
        let email = sanitizedUsername
        let submittedPassword = password
        isSigningIn = true
        vm.errorMessage = ""
        Task {
            defer { isSigningIn = false }
            _ = await Amplify.Auth.signOut()
            await vm.signInAndLoad(username: email, password: submittedPassword)

            guard vm.pendingVerificationEmail == email, sanitizedUsername == email else { return }
            verificationCode = ""
            deliveryMessage = ""
            showVerificationSheet = true
            requestVerificationCode(email: email)
        }
    }

    private func confirmVerification(email: String) {
        let code = verificationCode.trimmingCharacters(in: .whitespacesAndNewlines)
        let submittedPassword = password
        guard !isVerifying, !isSendingCode, code.count == 6 else { return }
        isVerifying = true
        verificationError = ""
        Task {
            defer { isVerifying = false }
            do {
                let result = try await AuthService.shared.confirm(username: email, code: code)
                guard result.isSignUpComplete else {
                    verificationError = "Verification incomplete. Please check the code."
                    return
                }

                verificationCode = ""
                showVerificationSheet = false
                isSigningIn = true
                await vm.signInAndLoad(username: email, password: submittedPassword)
                isSigningIn = false
            } catch let error as AuthError {
                switch error.underlyingError as? AWSCognitoAuthError {
                case .codeMismatch?:
                    verificationError = "That verification code is incorrect. Please try again."
                case .codeExpired?:
                    verificationError = "That verification code has expired. Tap Resend Code to get a new one."
                default:
                    verificationError = "Unable to verify your account. Please try again."
                }
            } catch {
                verificationError = "Unable to verify your account. Please try again."
            }
        }
    }

    private func requestVerificationCode(email: String) {
        guard !isSendingCode, !isVerifying else { return }
        isSendingCode = true
        deliveryMessage = ""
        verificationError = ""
        Task {
            defer { isSendingCode = false }
            do {
                let delivery = try await Amplify.Auth.resendSignUpCode(for: email)
                switch delivery.destination {
                case .email(let address):
                    deliveryMessage = address.map { "Code requested. Check your email at \($0)." }
                        ?? "Code requested. Check your email."
                case .sms(let number), .phone(let number):
                    deliveryMessage = number.map { "Code requested. Check your phone at \($0)." }
                        ?? "Code requested. Check your phone."
                default:
                    deliveryMessage = "Code requested. Check for a new message."
                }
            } catch let error as AuthError {
                verificationError = "Couldn’t request a new code. You can enter a code you already received or try again."
                print("[Account verification] Resend failed: \(error.errorDescription)")
            } catch {
                verificationError = "Couldn’t request a new code. You can enter a code you already received or try again."
            }
        }
    }
}


private struct LoginRevealablePasswordField: View {
    @Binding var password: String
    var isKeyboard: FocusState<Bool>.Binding
    @State private var isPasswordVisible = false
    @FocusState private var activeField: Field?

    private enum Field { case secure, plain }

    var body: some View {
        HStack(spacing: 10) {
            ZStack(alignment: .leading) {
                TextField(
                    "Password",
                    text: $password,
                    prompt: Text("Enter your password").foregroundStyle(Color.white.opacity(0.5))
                )
                .focused($activeField, equals: .plain)
                .textContentType(.password)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled(true)
                .opacity(isPasswordVisible ? 1 : 0)
                .allowsHitTesting(isPasswordVisible)

                SecureField(
                    "Password",
                    text: $password,
                    prompt: Text("••••••••").foregroundStyle(Color.white.opacity(0.5))
                )
                .focused($activeField, equals: .secure)
                .textContentType(.password)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled(true)
                .opacity(isPasswordVisible ? 0 : 1)
                .allowsHitTesting(!isPasswordVisible)
            }
            .frame(height: 22)

            Button {
                let wasFocused = (activeField != nil)
                var tx = Transaction()
                tx.disablesAnimations = true
                withTransaction(tx) {
                    isPasswordVisible.toggle()
                    if wasFocused {
                        activeField = isPasswordVisible ? .plain : .secure
                    }
                }
            } label: {
                Image(systemName: isPasswordVisible ? "eye.slash.fill" : "eye.fill")
                    .foregroundStyle(Color.white.opacity(0.75))
                    .frame(width: 24, height: 24)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isPasswordVisible ? "Hide password" : "Show password")
        }
        .padding(14)
        .background(Color(red: 0.18, green: 0.18, blue: 0.24))
        .foregroundStyle(.white)
        .cornerRadius(12)
        .overlay(
            RoundedRectangle(cornerRadius: 12)
                .stroke(
                    Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.3),
                    lineWidth: 0.5
                )
        )
        .colorScheme(.dark)
        .onChange(of: isKeyboard.wrappedValue) { _, newValue in
            if !newValue {
                activeField = nil
            }
        }
    }
}
