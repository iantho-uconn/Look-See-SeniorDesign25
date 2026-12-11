//
//  AccountSecurityView.swift
//  LookSeeProto
//
//  Signed-in email and password management backed by Amplify/Cognito.
//

import SwiftUI
import UIKit
import Amplify

struct AccountSecurityView: View {
    @EnvironmentObject private var vm: AuthViewModel
    @EnvironmentObject private var authState: AuthState // 🚀 Added for logout sync
    @Environment(\.dismiss) private var dismiss

    @State private var currentEmail = ""
    @State private var isLoading = true
    @State private var errorMessage: String?
    
    // 🚀 NEW: Deletion state variables
    @State private var showDeleteAlert = false
    @State private var isDeleting = false

    var body: some View {
        Form {
            Section {
                LabeledContent("Current email") {
                    Text(currentEmail.isEmpty ? "Not set" : currentEmail)
                        .foregroundStyle(.secondary)
                }

                NavigationLink {
                    UpdateEmailView(
                        currentEmail: currentEmail,
                        onCompleted: refreshAccount
                    )
                } label: {
                    Label("Change Email", systemImage: "envelope")
                }
            } header: {
                Text("Email")
            } footer: {
                Text("Cognito will send a verification code to the new email address before completing the change.")
            }

            Section {
                NavigationLink {
                    ChangePasswordView()
                } label: {
                    Label("Change Password", systemImage: "key")
                }
            } header: {
                Text("Password")
            } footer: {
                Text("Changing your password requires your current password.")
            }

            if isLoading {
                Section {
                    HStack {
                        Spacer()
                        ProgressView("Loading account…")
                        Spacer()
                    }
                }
            }

            if let errorMessage {
                Section {
                    Label(
                        errorMessage,
                        systemImage: "exclamationmark.triangle.fill"
                    )
                    .foregroundStyle(.orange)
                }
            }
            
            // 🚀 NEW: The Delete Account Button securely injected into your existing form
            Section {
                Button(role: .destructive) {
                    showDeleteAlert = true
                } label: {
                    HStack {
                        Spacer()
                        Text("Delete Account").bold()
                        Spacer()
                    }
                }
            } footer: {
                Text("This action is permanent. All your data and active subscriptions will be lost.")
            }
        }
        .navigationTitle("Account & Security")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            await refreshAccount()
        }
        .alert("Delete Account?", isPresented: $showDeleteAlert) {
            Button("Cancel", role: .cancel) { }
            Button("Delete", role: .destructive) { deleteAccount() }
        } message: {
            Text("Are you sure you want to permanently delete your account? This cannot be undone.")
        }
        .interactiveDismissDisabled(isDeleting)
        .navigationBarBackButtonHidden(isDeleting)
        .overlay {
            if isDeleting {
                ZStack {
                    Color.black.opacity(0.4).ignoresSafeArea()
                    VStack(spacing: 16) {
                        ProgressView().tint(.white).scaleEffect(1.5)
                        Text("Deleting Account...").font(.headline).foregroundStyle(.white)
                    }
                    .padding(32)
                    .background(.ultraThinMaterial)
                    .clipShape(RoundedRectangle(cornerRadius: 16))
                }
            }
        }
    }

    @MainActor
    private func refreshAccount() async {
        isLoading = true
        errorMessage = nil

        defer {
            isLoading = false
        }

        do {
            _ = try? await Amplify.Auth.fetchAuthSession(
                options: .forceRefresh()
            )

            let attributes = try await Amplify.Auth.fetchUserAttributes()

            currentEmail = attributes
                .first(where: { $0.key == .email })?
                .value ?? ""

            await vm.fetchUserEmail()
        } catch {
            errorMessage = error.localizedDescription
        }
    }
    
    private func deleteAccount() {
        guard !isDeleting else { return }
        isDeleting = true
        errorMessage = nil
        Task {
            let (success, message) = await vm.deleteAccount()
            await MainActor.run {
                isDeleting = false
                if success {
                    vm.signOut(authState: authState)
                    dismiss()
                } else {
                    errorMessage = message ?? "Failed to delete account. Please try again."
                }
            }
        }
    }
}

private struct UpdateEmailView: View {
    let currentEmail: String
    let onCompleted: () async -> Void

    @Environment(\.dismiss) private var dismiss

    @State private var newEmail = ""
    @State private var confirmationCode = ""
    @State private var awaitingConfirmation = false
    @State private var isWorking = false
    @State private var statusMessage: String?
    @State private var isError = false

    var body: some View {
        Form {
            if !currentEmail.isEmpty {
                Section {
                    Text(currentEmail)
                        .foregroundStyle(.secondary)
                } header: {
                    Text("Current Email")
                }
            }

            Section {
                if awaitingConfirmation {
                    TextField("Verification code", text: $confirmationCode)
                        .keyboardType(.numberPad)
                        .textContentType(.oneTimeCode)

                    Button {
                        Task {
                            await confirmEmailChange()
                        }
                    } label: {
                        Text("Verify Email")
                            .font(.system(size: 16, weight: .bold, design: .rounded))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 13)
                            .background(
                                (isWorking || confirmationCode.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                                    ? Color.gray.opacity(0.45)
                                    : Color(red: 0.22, green: 0.49, blue: 1.00)
                            )
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                    .buttonStyle(.plain)
                    .padding(.vertical, 4)
                    .disabled(
                        isWorking
                            || confirmationCode
                                .trimmingCharacters(in: .whitespacesAndNewlines)
                                .isEmpty
                    )

                    Button {
                        Task {
                            await resendCode()
                        }
                    } label: {
                        Text("Resend Code")
                            .font(.system(size: 15, weight: .semibold, design: .rounded))
                            .foregroundStyle(Color(red: 0.22, green: 0.49, blue: 1.00))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 6)
                    }
                    .buttonStyle(.plain)
                    .disabled(isWorking)
                } else {
                    TextField("New email address", text: $newEmail)
                        .keyboardType(.emailAddress)
                        .textContentType(.emailAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled(true)

                    Button {
                        Task {
                            await beginEmailChange()
                        }
                    } label: {
                        Text("Send Verification Code")
                            .font(.system(size: 16, weight: .bold, design: .rounded))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 13)
                            .background(
                                (isWorking || newEmail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                                    ? Color.gray.opacity(0.45)
                                    : Color(red: 0.22, green: 0.49, blue: 1.00)
                            )
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                    .buttonStyle(.plain)
                    .padding(.vertical, 4)
                    .disabled(
                        isWorking
                            || newEmail
                                .trimmingCharacters(in: .whitespacesAndNewlines)
                                .isEmpty
                    )
                }
            } header: {
                Text(awaitingConfirmation ? "Verify New Email" : "New Email")
            } footer: {
                if awaitingConfirmation {
                    Text("Enter the code sent to the new email address.")
                } else {
                    Text("Your current account remains signed in while the new address is verified.")
                }
            }

            if isWorking {
                Section {
                    HStack {
                        Spacer()
                        ProgressView()
                        Spacer()
                    }
                }
            }

            if let statusMessage {
                Section {
                    Label(
                        statusMessage,
                        systemImage: isError
                            ? "exclamationmark.triangle.fill"
                            : "checkmark.circle.fill"
                    )
                    .foregroundStyle(isError ? .orange : .green)
                }
            }
        }
        .navigationTitle("Change Email")
        .navigationBarTitleDisplayMode(.inline)
        .interactiveDismissDisabled(isWorking)
    }

    private var cleanedEmail: String {
        newEmail
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
    }

    @MainActor
    private func beginEmailChange() async {
        guard isValidEmail(cleanedEmail) else {
            isError = true
            statusMessage = "Enter a valid email address."
            return
        }

        guard cleanedEmail != currentEmail.lowercased() else {
            isError = true
            statusMessage = "That is already the email address on this account."
            return
        }

        isWorking = true
        isError = false
        statusMessage = nil

        defer {
            isWorking = false
        }

        do {
            let result = try await Amplify.Auth.update(
                userAttribute: AuthUserAttribute(
                    .email,
                    value: cleanedEmail
                )
            )

            switch result.nextStep {
            case .confirmAttributeWithCode:
                awaitingConfirmation = true
                statusMessage = "A verification code was sent to the new email address."

            case .done:
                await onCompleted()
                dismiss()
            }
        } catch {
            isError = true
            statusMessage = friendlyMessage(for: error)
        }
    }

    @MainActor
    private func confirmEmailChange() async {
        isWorking = true
        isError = false
        statusMessage = nil

        defer {
            isWorking = false
        }

        do {
            try await Amplify.Auth.confirm(
                userAttribute: .email,
                confirmationCode: confirmationCode
                    .trimmingCharacters(in: .whitespacesAndNewlines)
            )

            await onCompleted()
            dismiss()
        } catch {
            isError = true
            statusMessage = friendlyMessage(for: error)
        }
    }

    @MainActor
    private func resendCode() async {
        isWorking = true
        isError = false
        statusMessage = nil

        defer {
            isWorking = false
        }

        do {
            _ = try await Amplify.Auth.sendVerificationCode(
                forUserAttributeKey: .email
            )

            statusMessage = "A new verification code was sent."
        } catch {
            isError = true
            statusMessage = friendlyMessage(for: error)
        }
    }

    private func isValidEmail(_ value: String) -> Bool {
        let pattern = #"^[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}$"#

        return value.range(
            of: pattern,
            options: [.regularExpression, .caseInsensitive]
        ) != nil
    }

    private func friendlyMessage(for error: Error) -> String {
        let description = error.localizedDescription
        let fullDescription = String(describing: error)

        if fullDescription.contains("AliasExistsException") {
            return "That email address is already connected to another account."
        }

        if fullDescription.contains("CodeMismatchException") {
            return "That verification code is incorrect."
        }

        if fullDescription.contains("ExpiredCodeException") {
            return "That verification code has expired. Send a new code and try again."
        }

        if fullDescription.contains("LimitExceededException")
            || fullDescription.contains("TooManyRequestsException") {
            return "Too many attempts. Please wait a moment and try again."
        }

        return description
    }
}

private struct SecurityRevealablePasswordField: View {
    let placeholder: String
    @Binding var text: String
    let contentType: UITextContentType
    @State private var isVisible = false
    @FocusState private var activeField: Field?

    private enum Field { case secure, plain }

    var body: some View {
        HStack(spacing: 10) {
            ZStack(alignment: .leading) {
                TextField(placeholder, text: $text)
                    .focused($activeField, equals: .plain)
                    .textContentType(contentType)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled(true)
                    .opacity(isVisible ? 1 : 0)
                    .allowsHitTesting(isVisible)

                SecureField(placeholder, text: $text)
                    .focused($activeField, equals: .secure)
                    .textContentType(contentType)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled(true)
                    .opacity(isVisible ? 0 : 1)
                    .allowsHitTesting(!isVisible)
            }
            .frame(minHeight: 24)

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
                    .foregroundStyle(.secondary)
                    .frame(width: 28, height: 28)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isVisible ? "Hide password" : "Show password")
        }
    }
}

private struct ChangePasswordView: View {
    @Environment(\.dismiss) private var dismiss

    @State private var currentPassword = ""
    @State private var newPassword = ""
    @State private var confirmedPassword = ""
    @State private var isWorking = false
    @State private var statusMessage: String?
    @State private var isError = false
    @State private var passwordChanged = false

    var body: some View {
        Form {
            if passwordChanged {
                Section {
                    Label(
                        "Password updated successfully.",
                        systemImage: "checkmark.circle.fill"
                    )
                    .foregroundStyle(.green)

                    Button("Done") {
                        dismiss()
                    }
                }
            } else {
                Section {
                    SecurityRevealablePasswordField(
                        placeholder: "Current password",
                        text: $currentPassword,
                        contentType: .password
                    )

                    SecurityRevealablePasswordField(
                        placeholder: "New password",
                        text: $newPassword,
                        contentType: .newPassword
                    )

                    SecurityRevealablePasswordField(
                        placeholder: "Confirm new password",
                        text: $confirmedPassword,
                        contentType: .newPassword
                    )

                    Button("Update Password") {
                        Task {
                            await updatePassword()
                        }
                    }
                    .disabled(
                        isWorking
                            || currentPassword.isEmpty
                            || newPassword.isEmpty
                            || confirmedPassword.isEmpty
                    )
                } header: {
                    Text("Password")
                } footer: {
                    Text("Use at least 8 characters with uppercase, lowercase, a number, and a special character.")
                }
            }

            if isWorking {
                Section {
                    HStack {
                        Spacer()
                        ProgressView()
                        Spacer()
                    }
                }
            }

            if let statusMessage, !passwordChanged {
                Section {
                    Label(
                        statusMessage,
                        systemImage: "exclamationmark.triangle.fill"
                    )
                    .foregroundStyle(.orange)
                }
            }
        }
        .navigationTitle("Change Password")
        .navigationBarTitleDisplayMode(.inline)
        .interactiveDismissDisabled(isWorking)
    }

    @MainActor
    private func updatePassword() async {
        guard newPassword == confirmedPassword else {
            isError = true
            statusMessage = "The new passwords do not match."
            return
        }

        guard currentPassword != newPassword else {
            isError = true
            statusMessage = "Your new password must be different from your current password."
            return
        }

        guard currentPassword.trimmingCharacters(in: .whitespacesAndNewlines) == currentPassword,
              currentPassword.count >= 2 else {
            isError = true
            statusMessage = "Your current password is incorrect."
            return
        }

        guard isValidNewPassword(newPassword) else {
            isError = true
            statusMessage = "The new password must be at least 8 characters with uppercase, lowercase, a number, and a special character (no leading or trailing spaces)."
            return
        }

        isWorking = true
        isError = false
        statusMessage = nil

        defer {
            isWorking = false
        }

        do {
            try await Amplify.Auth.update(
                oldPassword: currentPassword,
                to: newPassword
            )

            currentPassword = ""
            newPassword = ""
            confirmedPassword = ""
            passwordChanged = true
        } catch {
            isError = true
            statusMessage = friendlyMessage(for: error)
        }
    }

    private func isValidNewPassword(_ value: String) -> Bool {
        guard value.trimmingCharacters(in: .whitespacesAndNewlines) == value,
              value.count >= 8 else {
            return false
        }
        let hasUpper = value.range(of: "[A-Z]", options: .regularExpression) != nil
        let hasLower = value.range(of: "[a-z]", options: .regularExpression) != nil
        let hasDigit = value.range(of: "[0-9]", options: .regularExpression) != nil
        let hasSpecial = value.range(of: "[^A-Za-z0-9]", options: .regularExpression) != nil
        return hasUpper && hasLower && hasDigit && hasSpecial
    }

    private func friendlyMessage(for error: Error) -> String {
        let combined = "\(error.localizedDescription) \(String(describing: error))".lowercased()

        if combined.contains("notauthorized")
            || combined.contains("incorrect username or password")
            || combined.contains("wrong password")
            || combined.contains("password is incorrect")
            || combined.contains("previouspassword") {
            return "Your current password is incorrect."
        }

        if combined.contains("invalidpassword")
            || combined.contains("password did not conform")
            || combined.contains("proposedpassword") {
            return "The new password must be at least 8 characters with uppercase, lowercase, a number, and a special character."
        }

        if combined.contains("limitexceeded")
            || combined.contains("toomanyrequests")
            || combined.contains("attempt limit exceeded") {
            return "Too many attempts. Please wait a moment and try again."
        }

        return "Could not update your password. Please check your current password and try again."
    }
}
