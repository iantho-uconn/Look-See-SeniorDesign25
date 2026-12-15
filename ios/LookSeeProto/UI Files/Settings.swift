//
//  Settings.swift
//  LookSeeProto
//

import SwiftUI
import Foundation
import Combine
import PhotosUI
import UIKit

class SettingsPresenter: ObservableObject {
    @Published var showSubscriptionFlow = false
    @Published var subscriptionStartingTab = 0
    @Published var showLoginSheet = false
    @Published var showSignUpSheet = false
    @Published var showUserProfileEditor = false
    @Published var signupStartsAsBusiness = false
    
    @Published var resumeCheckoutAction: String? = nil
    @Published var savedAddOnIndex: Int = 0
    @Published var savedTokenCount: Int = 0
    @Published var savedTokenCents: Int = 0
    
    @Published var justPurchased: Bool = false
}

struct Settings: View {
    @Environment(\.dismiss) var dismiss
    @EnvironmentObject var vm: AuthViewModel
    @EnvironmentObject var authState: AuthState
    @EnvironmentObject private var adConsentManager: AdConsentManager

    @StateObject private var presenter = SettingsPresenter()
    @State private var showCancelAlert = false
    @State private var isOpeningPrivacyOptions = false
    @State private var showPrivacyOptionsError = false
    
    @State private var showReportSheet = false

    private let primaryColor = Color(red: 0.22, green: 0.49, blue: 1.00)

    private var isFullyLoggedIn: Bool {
        return vm.isSignedIn && !vm.userEmail.isEmpty
    }

    private var dynamicPlanTitle: LocalizedStringKey {
        if !vm.hasActiveSubscription { return "Free Account" }
        if UserDefaults.standard.bool(forKey: "isFreeTrial_\(vm.userEmail)") {
            return "14-Day Free Trial"
        }
        return "Verified Subscriber"
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {
                
                // 1. PROFILE HEADER
                VStack(spacing: 0) {
                    if !isFullyLoggedIn {
                        HStack(spacing: 16) {
                            Image(systemName: "person.crop.circle.badge.questionmark").font(.system(size: 48, weight: .light)).foregroundStyle(.gray)
                            VStack(alignment: .leading, spacing: 4) {
                                Text("Guest User").font(.system(size: 20, weight: .bold, design: .rounded)).foregroundStyle(.primary)
                                Text("Browsing anonymously").font(.system(size: 14, weight: .medium)).foregroundStyle(.secondary)
                            }
                            Spacer()
                        }
                        .task { if !presenter.justPurchased { await vm.checkSession() } }
                    } else {
                        Button {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                            presenter.showUserProfileEditor = true
                        } label: {
                            HStack(spacing: 16) {
                                ZStack {
                                    Circle().fill(primaryColor.opacity(0.15))
                                    if let url = URL(string: vm.profileImageUrl.replacingOccurrences(of: "looksee-app-uploads.s3.us-east-1.amazonaws.com", with: "d1fjsmhmay9z6x.cloudfront.net").replacingOccurrences(of: "looksee-app-uploads.s3.amazonaws.com", with: "d1fjsmhmay9z6x.cloudfront.net")), !vm.profileImageUrl.isEmpty {
                                        AsyncImage(url: url) { phase in
                                            switch phase {
                                            case .empty:
                                                ProgressView()
                                            case .success(let image):
                                                image.resizable().scaledToFill().clipShape(Circle())
                                            case .failure:
                                                Image(systemName: "person.crop.circle.fill").font(.system(size: 48, weight: .light)).foregroundStyle(primaryColor)
                                            @unknown default:
                                                Image(systemName: "person.crop.circle.fill").font(.system(size: 48, weight: .light)).foregroundStyle(primaryColor)
                                            }
                                        }
                                    } else {
                                        Image(systemName: "person.crop.circle.fill").font(.system(size: 48, weight: .light)).foregroundStyle(primaryColor)
                                    }
                                }
                                .frame(width: 52, height: 52)
                                .clipShape(Circle())
                                
                                VStack(alignment: .leading, spacing: 4) {
                                    HStack(spacing: 4) {
                                        Text(vm.username.isEmpty ? "Set Username" : "@\(vm.username)")
                                            .font(.system(size: 20, weight: .bold, design: .rounded))
                                            .foregroundStyle(.primary)
                                        
                                        if vm.hasActiveSubscription {
                                            Image(systemName: "checkmark.seal.fill")
                                                .font(.system(size: 14))
                                                .foregroundStyle(primaryColor)
                                        }
                                    }
                                    
                                    Text(dynamicPlanTitle)
                                        .font(.system(size: 14, weight: .medium))
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                Image(systemName: "chevron.right").font(.system(size: 14, weight: .bold)).foregroundStyle(Color(uiColor: .tertiaryLabel))
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .task {
                            if !presenter.justPurchased {
                                await vm.fetchUserDetails()
                                await vm.fetchUserUsageStats()
                            }
                        }
                    }
                }
                .padding(20)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color(uiColor: .secondarySystemGroupedBackground))
                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .shadow(color: .black.opacity(0.05), radius: 10, x: 0, y: 4)
                .padding(.horizontal)

                // 2. BUSINESS MANAGEMENT
                if isFullyLoggedIn && vm.hasActiveSubscription {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Business Management").font(.system(size: 13, weight: .bold, design: .rounded)).foregroundStyle(.secondary).textCase(.uppercase).padding(.horizontal, 20)
                        
                        if UserDefaults.standard.bool(forKey: "isFreeTrial_\(vm.userEmail)") {
                            HStack(alignment: .top, spacing: 12) {
                                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange).font(.title3)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text("Free Trial Active").font(.system(size: 14, weight: .bold)).foregroundStyle(.primary)
                                    Text("Please subscribe before your 14-day trial ends to prevent your landmarks from being deactivated.").font(.system(size: 13)).foregroundStyle(.secondary)
                                }
                            }
                            .padding(16).background(Color.orange.opacity(0.1)).clipShape(RoundedRectangle(cornerRadius: 16)).padding(.horizontal)
                        }
                        
                        VStack(spacing: 0) {
                            NavigationLink { BusinessLandmarksView() } label: {
                                settingsRow(icon: "building.2.crop.circle.fill", iconBg: .blue, title: "Manage My Landmarks", subtitle: "View the landmarks assigned to your account.")
                            }
                            .buttonStyle(.plain)
                            
                            Divider().padding(.leading, 68)
                            
                            NavigationLink { HistoryView().environmentObject(vm) } label: {
                                settingsRow(icon: "clock.arrow.circlepath", iconBg: .blue, title: "Scan History", subtitle: "View your scanned landmarks.")
                            }
                            .buttonStyle(.plain)
                            
                            Divider().padding(.leading, 68)
                            
                            NavigationLink { BusinessAnalyticsView().environmentObject(vm) } label: {
                                settingsRow(icon: "chart.bar.fill", iconBg: .indigo, title: "Analytics", subtitle: "Track daily views and engagement.")
                            }
                            .buttonStyle(.plain)
                            
                            Divider().padding(.leading, 68)
                            
                            Button {
                                presenter.subscriptionStartingTab = 1
                                presenter.showSubscriptionFlow = true
                            } label: {
                                settingsRow(icon: "circle.hexagongrid.fill", iconBg: .orange, title: "Tokens (\(vm.tokenBalance))", subtitle: "Buy tokens to update your inventory.", showDivider: false)
                            }
                            .buttonStyle(.plain)
                        }
                        .background(Color(uiColor: .secondarySystemGroupedBackground)).clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                        .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2).padding(.horizontal)
                    }
                } else {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Business Management").font(.system(size: 13, weight: .bold, design: .rounded)).foregroundStyle(.secondary).textCase(.uppercase).padding(.horizontal, 20)
                        VStack(spacing: 0) {
                            Button {
                                presenter.subscriptionStartingTab = 0
                                presenter.showSubscriptionFlow = true
                            } label: {
                                settingsRow(icon: "lock.fill", iconBg: .gray, title: "Business Tools Locked", subtitle: "Subscribe to a plan to unlock landmarks and tokens.", showDivider: false)
                            }
                            .buttonStyle(.plain)
                        }
                        .background(Color(uiColor: .secondarySystemGroupedBackground)).clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                        .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2).padding(.horizontal)
                    }
                }

                // 3. ACCOUNT (BUSINESS PROFILE & SECURITY)
                if isFullyLoggedIn {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Account").font(.system(size: 13, weight: .bold, design: .rounded)).foregroundStyle(.secondary).textCase(.uppercase).padding(.horizontal, 20)
                        
                        VStack(spacing: 0) {
                            if vm.hasActiveSubscription {
                                NavigationLink { BusinessProfileView().environmentObject(vm) } label: {
                                    if vm.storeName.isEmpty {
                                        settingsRow(icon: "storefront.fill", iconBg: .blue, title: "Business Profile", subtitle: "Update store name and phone number.")
                                    } else {
                                        settingsRow(icon: "storefront.fill", iconBg: .blue, title: "Business Profile", subtitle: LocalizedStringKey(vm.storeName))
                                    }
                                }
                                .buttonStyle(.plain)
                            } else {
                                Button {
                                    presenter.subscriptionStartingTab = 0
                                    presenter.showSubscriptionFlow = true
                                } label: {
                                    settingsRow(icon: "lock.fill", iconBg: .gray, title: "Business Profile Locked", subtitle: "Subscribe to edit your public store info.", showDivider: false)
                                }
                                .buttonStyle(.plain)
                            }
                            
                            Divider().padding(.leading, 68)
                            NavigationLink { TransactionHistoryView().environmentObject(vm) } label: {
                                settingsRow(icon: "receipt.fill", iconBg: .green, title: "Transaction History", subtitle: "View payments, plans, and receipts.", showDivider: true)
                            }
                            .buttonStyle(.plain)

                            NavigationLink { AccountSecurityView().environmentObject(vm) } label: {
                                settingsRow(icon: "person.badge.key.fill", iconBg: .gray, title: "Account & Security", subtitle: "Change your email or password.", showDivider: false)
                            }
                            .buttonStyle(.plain)
                        }
                        .background(Color(uiColor: .secondarySystemGroupedBackground))
                        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                        .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                        .padding(.horizontal)
                    }
                }

                // 4. SUBSCRIPTION POPUP / MEMBERSHIP
                if !vm.hasActiveSubscription || !isFullyLoggedIn {
                    guestPromoCard
                } else if isFullyLoggedIn && vm.hasActiveSubscription {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Membership").font(.system(size: 13, weight: .bold, design: .rounded)).foregroundStyle(.secondary).textCase(.uppercase).padding(.horizontal, 20)
                        
                        VStack(spacing: 16) {
                            HStack {
                                Text("Current Plan").font(.system(size: 16, weight: .semibold))
                                Spacer()
                                Text(dynamicPlanTitle).foregroundStyle(primaryColor).font(.system(size: 16, weight: .bold, design: .rounded))
                            }
                            
                            HStack {
                                Text("Status").font(.system(size: 16, weight: .semibold))
                                Spacer()
                                if !vm.hasActiveSubscription {
                                    Text("Inactive").foregroundStyle(.red).font(.system(size: 15, weight: .bold))
                                } else {
                                    Text("Active").foregroundStyle(.green).font(.system(size: 15, weight: .bold))
                                }
                            }
                            
                            Divider()
                            
                            HStack(spacing: 12) {
                                Button {
                                    presenter.subscriptionStartingTab = 0
                                    presenter.showSubscriptionFlow = true
                                } label: {
                                    if !vm.hasActiveSubscription {
                                        Text("Sign Up").font(.system(size: 15, weight: .bold, design: .rounded)).frame(maxWidth: .infinity).padding(.vertical, 12).background(primaryColor.opacity(0.1)).foregroundStyle(primaryColor).clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    } else {
                                        Text("Manage Plan").font(.system(size: 15, weight: .bold, design: .rounded)).frame(maxWidth: .infinity).padding(.vertical, 12).background(primaryColor.opacity(0.1)).foregroundStyle(primaryColor).clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    }
                                }
                                
                                Button { showCancelAlert = true } label: {
                                    Text("Cancel").font(.system(size: 15, weight: .bold, design: .rounded)).frame(maxWidth: .infinity).foregroundStyle(.red).padding(.vertical, 12).background(Color(.systemBackground)).clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous)).overlay(
                                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                                            .stroke(.red.opacity(0.8), lineWidth: 2)
                                    )
                                }
                            }

                            NavigationLink {
                                TransactionHistoryView().environmentObject(vm)
                            } label: {
                                HStack(spacing: 8) {
                                    Image(systemName: "doc.text.magnifyingglass")
                                        .font(.system(size: 14, weight: .semibold))
                                    Text("View Billing & Receipts")
                                        .font(.system(size: 14, weight: .semibold, design: .rounded))
                                    Spacer()
                                    Image(systemName: "chevron.right")
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundStyle(.secondary)
                                }
                                .foregroundStyle(primaryColor)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 10)
                                .background(primaryColor.opacity(0.08))
                                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                            }
                            .buttonStyle(.plain)
                        }
                        .padding(20).background(Color(uiColor: .secondarySystemGroupedBackground)).clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                        .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2).padding(.horizontal)

                    }
                }

                // 5. OTHER SETTINGS
                VStack(spacing: 0) {
                    
                    Button {
                        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                        showReportSheet = true
                    } label: {
                        settingsRow(icon: "ladybug.fill", iconBg: .blue, title: "Report a Bug", showDivider: true)
                    }
                    .buttonStyle(.plain)

                    #if DEBUG
                    NavigationLink { LookSeeErrorSimulator() } label: {
                        settingsRow(icon: "testtube.2", iconBg: .indigo, title: "Error Simulator", showDivider: true)
                    }
                    .buttonStyle(.plain)
                    #endif

                    NavigationLink { Help() } label: { settingsRow(icon: "questionmark.circle.fill", iconBg: .orange, title: "Help & Support", showDivider: true) }
                    .buttonStyle(.plain)
                    
                    NavigationLink { PrivacyPolicyView() } label: { settingsRow(icon: "hand.raised.fill", iconBg: .purple, title: "Privacy Policy", showDivider: true) }
                    .buttonStyle(.plain)
                    
                    if adConsentManager.isPrivacyOptionsRequired {
                        adPrivacyOptionsRow
                    }
                    
                    NavigationLink { TermsOfServiceView() } label: { settingsRow(icon: "doc.text.fill", iconBg: .green, title: "Terms of Service", showDivider: true) }
                    .buttonStyle(.plain)
                    
                    NavigationLink { DeepSettingsView(isFullyLoggedIn: isFullyLoggedIn).environmentObject(vm) } label: { settingsRow(icon: "gearshape.fill", iconBg: .gray, title: "Settings & Preferences", showDivider: false) }
                    .buttonStyle(.plain)
                }
                .background(Color(uiColor: .secondarySystemGroupedBackground)).clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2).padding(.horizontal)
                
                Text(verbatim: "Copyright © 1999-2026 Information Outpost, LLC.  All rights reserved.")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, 24)
                    .padding(.top, 8)

                Spacer(minLength: 40)
            }
            .padding(.top, 16)
        }
        .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
        .navigationTitle("Menu")
        .alert("Privacy Options Unavailable", isPresented: $showPrivacyOptionsError) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("We couldn't open your ad privacy options. Please check your connection and try again.")
        }
        .onChange(of: authState.didSignOut) { _, didSignOut in if didSignOut { dismiss() } }
        .sheet(isPresented: $showReportSheet) { ReportIssueView(initialScreenshot: nil) }
        .sheet(isPresented: $presenter.showSubscriptionFlow) { SubscriptionPlans(presenter: presenter) }
        .sheet(isPresented: $presenter.showUserProfileEditor) { UserProfileEditSheet().environmentObject(vm) }
        .sheet(isPresented: $presenter.showLoginSheet) {
            NavigationStack {
                Login(vm: vm, onSignedIn: {
                    presenter.showLoginSheet = false; dismiss()
                }, onGoToSignup: {
                    presenter.showLoginSheet = false
                    presenter.signupStartsAsBusiness = false
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
                        presenter.showSignUpSheet = true
                    }
                }, onContinueAsGuest: { presenter.showLoginSheet = false })
            }
        }
        .sheet(isPresented: $presenter.showSignUpSheet) {
            GuestSignUpView(
                initialBusinessAccount: presenter.signupStartsAsBusiness,
                onSignupSuccess: { _, wantsBusiness in
                    presenter.showSignUpSheet = false
                    presenter.signupStartsAsBusiness = false

                    if wantsBusiness && presenter.resumeCheckoutAction == nil {
                        presenter.subscriptionStartingTab = 0
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
                            presenter.showSubscriptionFlow = true
                        }
                    }
                },
                onGoToLogin: {
                    presenter.showSignUpSheet = false
                    presenter.signupStartsAsBusiness = false
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
                        presenter.showLoginSheet = true
                    }
                }
            )
        }
        .onChange(of: isFullyLoggedIn) { _, loggedIn in
            if loggedIn && presenter.resumeCheckoutAction != nil {
                presenter.showLoginSheet = false
                presenter.showSignUpSheet = false
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) {
                    presenter.showSubscriptionFlow = true
                }
            }
        }
        .fullScreenCover(isPresented: $showCancelAlert) {
            SubscriptionCancellationScreen().environmentObject(vm).environmentObject(authState)
        }
        .onChange(of: vm.hasActiveSubscription) { _, _ in
            syncVerifiedTier()
        }
        .onChange(of: vm.hasVerifiedSubscriptionStatus) { _, _ in
            syncVerifiedTier()
        }

    }
    
    private func syncVerifiedTier() {
        guard vm.hasVerifiedSubscriptionStatus else { return }
        authState.tier = vm.currentTier
        authState.didSignOut = false
        authState.isReady = true
    }

    private var adPrivacyOptionsRow: some View {
        Button {
            guard !isOpeningPrivacyOptions else { return }
            isOpeningPrivacyOptions = true
            showPrivacyOptionsError = false

            Task { @MainActor in
                defer { isOpeningPrivacyOptions = false }
                await adConsentManager.showPrivacyOptions()
                if adConsentManager.lastError != nil {
                    showPrivacyOptionsError = true
                }
            }
        } label: {
            settingsRow(
                icon: "slider.horizontal.3",
                iconBg: .indigo,
                title: "Privacy Options",
                subtitle: isOpeningPrivacyOptions
                    ? "Opening privacy options…"
                    : "Manage your ad privacy choices.",
                showDivider: true
            )
        }
        .buttonStyle(.plain)
        .disabled(isOpeningPrivacyOptions)
    }

    private func settingsRow(icon: String, iconBg: Color, title: LocalizedStringKey, subtitle: LocalizedStringKey? = nil, showDivider: Bool = false) -> some View {
        VStack(spacing: 0) {
            HStack(spacing: 16) {
                Image(systemName: icon).font(.system(size: 18)).foregroundStyle(.white).frame(width: 36, height: 36).background(iconBg).clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.system(size: 16, weight: .semibold)).foregroundStyle(.primary) // 🚀 White text
                    if let subtitle {
                        Text(subtitle).font(.system(size: 13, weight: .regular)).foregroundStyle(.secondary) // 🚀 Gray text
                    }
                }
                Spacer()
                Image(systemName: "chevron.right").font(.system(size: 14, weight: .bold)).foregroundStyle(Color.gray.opacity(0.5))
            }
            .padding(16)
            .contentShape(Rectangle())
            if showDivider { Divider().padding(.leading, 68) }
        }
    }
    
    private var guestPromoCard: some View {
        VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 16) {
                    ZStack {
                        Circle().fill(primaryColor)
                        Image(systemName: "crown.fill").foregroundStyle(.white).font(.system(size: 20))
                    }.frame(width: 48, height: 48).shadow(color: primaryColor.opacity(0.5), radius: 8, x: 0, y: 4)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(isFullyLoggedIn ? "Upgrade to Business" : "Join LookSee")
                            .font(.system(size: 18, weight: .bold, design: .rounded))
                            .foregroundStyle(.white)
                        Text(
                            isFullyLoggedIn
                                ? "Unlock landmark management, uploads, promotions, and tokens."
                                : "Create a free account to save your profile and future progress."
                        )
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.white.opacity(0.7))
                    }
                }
                HStack(spacing: 12) {
                    Button {
                        if isFullyLoggedIn {
                            presenter.subscriptionStartingTab = 0
                            presenter.showSubscriptionFlow = true
                        } else {
                            presenter.signupStartsAsBusiness = false
                            presenter.showSignUpSheet = true
                        }
                    } label: {
                        Text(isFullyLoggedIn ? "View Business Plans" : "Create Free Account")
                            .font(.system(size: 15, weight: .bold, design: .rounded))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .frame(height: 64)
                            .background(primaryColor)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    }.buttonStyle(.plain)
                    
                    if !isFullyLoggedIn {
                        Button { presenter.showLoginSheet = true } label: {
                            Text("Log In")
                                .font(.system(size: 15, weight: .bold, design: .rounded))
                                .foregroundStyle(.white)
                                .frame(maxWidth: .infinity)
                                .frame(height: 64)
                                .background(Color.white.opacity(0.15))
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }.buttonStyle(.plain)
                    }
                }
        }
        .padding(20)
        .background {
            ZStack(alignment: .leading) {
                LinearGradient(colors: [Color(red: 0.08, green: 0.15, blue: 0.35), Color(red: 0.05, green: 0.05, blue: 0.12)], startPoint: .topLeading, endPoint: .bottomTrailing)
                Image(systemName: "waveform.path.ecg")
                    .resizable()
                    .scaledToFill()
                    .foregroundStyle(primaryColor.opacity(0.1))
                    .frame(height: 140)
                    .clipped()
            }
            .allowsHitTesting(false)
        }
        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .contentShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).stroke(LinearGradient(colors: [primaryColor.opacity(0.5), .clear], startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 1))
        .shadow(color: .black.opacity(0.1), radius: 15, x: 0, y: 5)
        .padding(.horizontal)
    }
}

// MARK: - DeepSettingsView
struct DeepSettingsView: View {
    @EnvironmentObject var vm: AuthViewModel
    @EnvironmentObject var authState: AuthState
    @ObservedObject private var modelSelector = ModelSelector.shared
    
    var isFullyLoggedIn: Bool
    
    @State private var showAlertSignOut = false
    @State private var isReloading = false
    @State private var showReloadSuccess = false
    
    @State private var showGlobalNegativeCamera = false
    @State private var isUploadingGlobalNegative = false
    
    private let primaryColor = Color(red: 0.22, green: 0.49, blue: 1.00)

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {
                
                VStack(alignment: .leading, spacing: 8) {
                    Text("App Language").font(.system(size: 13, weight: .bold, design: .rounded)).foregroundStyle(.secondary).textCase(.uppercase).padding(.horizontal, 20)
                    
                    Button {
                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    } label: {
                        HStack {
                            Text("App Language").font(.system(size: 16, weight: .semibold)).foregroundStyle(.primary)
                            Spacer()
                            Text("System Settings").font(.system(size: 15)).foregroundStyle(.secondary)
                            Image(systemName: "arrow.up.forward.app").font(.system(size: 14, weight: .semibold)).foregroundStyle(.tertiary)
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Color(uiColor: .secondarySystemGroupedBackground))
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                    }
                    .padding(.horizontal)
                }

                if ModelTestingConfiguration.isEnabled {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Testing")
                            .font(.system(size: 13, weight: .bold, design: .rounded))
                            .foregroundStyle(.secondary)
                            .textCase(.uppercase)
                            .padding(.horizontal, 20)

                        NavigationLink {
                            ModelSelectionView()
                        } label: {
                            HStack(spacing: 14) {
                                Image(systemName: "cpu.fill")
                                    .font(.system(size: 17, weight: .semibold))
                                    .foregroundStyle(.white)
                                    .frame(width: 36, height: 36)
                                    .background(.indigo)
                                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))

                                VStack(alignment: .leading, spacing: 3) {
                                    Text("Model Select")
                                        .font(.system(size: 16, weight: .semibold))
                                        .foregroundStyle(.primary)
                                    Text(modelSelector.activeDisplayName)
                                        .font(.system(size: 13))
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                }

                                Spacer()
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundStyle(.tertiary)
                            }
                            .padding(16)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Color(uiColor: .secondarySystemGroupedBackground))
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                        }
                        .padding(.horizontal)
                    }
                }
                
                let adminEmails = ["angelgabriel2828@icloud.com", "angelgabriel0846@gmail.com", "nisargdpatel04@gmail.com", "matt@informationoutpost.com"]
                if adminEmails.contains(vm.userEmail.lowercased()) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Admin Tools")
                            .font(.system(size: 13, weight: .bold, design: .rounded))
                            .foregroundStyle(.secondary)
                            .textCase(.uppercase)
                            .padding(.horizontal, 20)
                        
                        Button {
                            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                            showGlobalNegativeCamera = true
                        } label: {
                            HStack(spacing: 14) {
                                Image(systemName: "camera.filters")
                                    .font(.system(size: 17, weight: .semibold))
                                    .foregroundStyle(.white)
                                    .frame(width: 36, height: 36)
                                    .background(Color.orange)
                                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                                
                                VStack(alignment: .leading, spacing: 3) {
                                    Text("Record Global Negatives")
                                        .font(.system(size: 16, weight: .semibold))
                                        .foregroundStyle(.primary)
                                    Text("Capture empty spaces for the AI dataset")
                                        .font(.system(size: 13))
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                }
                                Spacer()
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundStyle(.tertiary)
                            }
                            .padding(16)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Color(uiColor: .secondarySystemGroupedBackground))
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                        }
                        .padding(.horizontal)
                    }
                }

                VStack(spacing: 6) {
                    Button {
                        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                        isReloading = true
                        Task {
                            try? await Task.sleep(nanoseconds: 1_500_000_000)
                            await MainActor.run {
                                isReloading = false
                                withAnimation { showReloadSuccess = true }
                                DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) {
                                    withAnimation { showReloadSuccess = false }
                                }
                            }
                        }
                    } label: {
                        HStack(spacing: 12) {
                            if isReloading {
                                ProgressView().tint(.white)
                                Text("Fetching Clusters...")
                            } else if showReloadSuccess {
                                Image(systemName: "checkmark.circle.fill")
                                Text("Models Reloaded!")
                            } else {
                                Image(systemName: "arrow.triangle.2.circlepath")
                                Text("Reload Model")
                            }
                        }
                        .font(.system(size: 16, weight: .bold, design: .rounded))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 16)
                        .background(showReloadSuccess ? Color.green : primaryColor)
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    }
                    .disabled(isReloading)
                    
                    HStack(spacing: 6) {
                        Image(systemName: "cpu")
                        if modelSelector.activeRelease == nil {
                            Text("No Model Loaded")
                        } else {
                            Text("Active Model: \(modelSelector.activeDisplayName)")
                        }
                    }
                    .font(.system(size: 12, weight: .bold, design: .monospaced))
                    .foregroundStyle(.secondary)
                    .padding(.top, 4)
                }
                .padding(.horizontal)
                
                if isFullyLoggedIn {
                    Button { showAlertSignOut = true } label: {
                        HStack(spacing: 12) { Image(systemName: "rectangle.portrait.and.arrow.right"); Text("Sign Out") }.font(.system(size: 16, weight: .bold, design: .rounded)).foregroundStyle(.red).frame(maxWidth: .infinity).padding(.vertical, 16).background(Color.white.opacity(0.1)).clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous)).padding(.horizontal)
                    }
                    .alert("Are you sure you want to sign out?", isPresented: $showAlertSignOut) {
                        Button("Cancel", role: .cancel) {}
                        Button("Sign Out", role: .destructive) { Task { await vm.signOut(authState: authState) } }
                    }
                }
            }.padding(.top, 16)
        }
        .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
        .navigationTitle("Settings")
        .fullScreenCover(isPresented: $showGlobalNegativeCamera) {
            NegativeVideoCameraView(
                uiTargetDuration: 10,
                minTotalTimeLimit: 2,
                maxTotalTimeLimit: 10
            ) { video in
                Task {
                    isUploadingGlobalNegative = true
                    do {
                        guard let fileURL = video.fileURL as URL? else {
                            isUploadingGlobalNegative = false
                            showGlobalNegativeCamera = false
                            return
                        }
                        try await BusinessLandmarkService.shared.uploadGlobalNegativeVideo(fileURL: fileURL)
                    } catch {}
                    
                    isUploadingGlobalNegative = false
                    video.deleteLocalFile()
                    showGlobalNegativeCamera = false
                }
            }
        }
        .overlay {
            if isUploadingGlobalNegative {
                ZStack {
                    Color.black.opacity(0.6).ignoresSafeArea()
                    VStack(spacing: 16) {
                        ProgressView().tint(.white).scaleEffect(1.5)
                        Text("Uploading Global Negative...")
                            .font(.headline)
                            .foregroundStyle(.white)
                        Text("Please keep app open")
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.7))
                    }
                    .padding(32)
                    .background(.ultraThinMaterial)
                    .clipShape(RoundedRectangle(cornerRadius: 16))
                }
            }
        }
    }
}

// MARK: - Temporary bundled-model testing
struct ModelSelectionView: View {
    @ObservedObject private var modelSelector = ModelSelector.shared

    private var bundledModels: [BundledTestModel] {
        modelSelector.availableTestModels
    }

    var body: some View {
        List {
            Section {
                Button {
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    modelSelector.useAutomaticModelSelection()
                } label: {
                    modelRow(
                        title: "Automatic",
                        detail: "Use the normal location-based model",
                        systemImage: "location.fill",
                        isSelected: modelSelector.selectedTestModelID == nil
                    )
                }
                .buttonStyle(.plain)
            } header: {
                Text("Selection Mode")
            }

            Section {
                if bundledModels.isEmpty {
                    Label(
                        "No bundled Core ML models found in this app target.",
                        systemImage: "exclamationmark.triangle.fill"
                    )
                    .foregroundStyle(.orange)
                } else {
                    ForEach(bundledModels) { model in
                        Button {
                            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                            modelSelector.selectTestModel(model)
                        } label: {
                            modelRow(
                                title: model.displayName,
                                detail: model.detail,
                                systemImage: "cube.fill",
                                isSelected: modelSelector.selectedTestModelID == model.id
                            )
                        }
                        .buttonStyle(.plain)
                    }
                }
            } header: {
                Text("Bundled Models")
            } footer: {
                Text("The selected model is applied immediately and remembered between launches.")
            }

            if bundledModels.count != 3 {
                Section {
                    Label(
                        "Expected 3 bundled models; found \(bundledModels.count). Check each model's app-target membership in Xcode.",
                        systemImage: "wrench.and.screwdriver.fill"
                    )
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle("Model Select")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func modelRow(
        title: String,
        detail: String,
        systemImage: String,
        isSelected: Bool
    ) -> some View {
        HStack(spacing: 14) {
            Image(systemName: systemImage)
                .foregroundStyle(isSelected ? Color.indigo : Color.secondary)
                .frame(width: 24)

            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.primary)
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }

            Spacer()

            if isSelected {
                Image(systemName: "checkmark.circle.fill")
                    .font(.title3)
                    .foregroundStyle(.indigo)
                    .accessibilityLabel("Selected")
            }
        }
        .contentShape(Rectangle())
    }
}

// MARK: - BusinessProfileView
struct BusinessProfileView: View {
    @EnvironmentObject var vm: AuthViewModel
    @State private var showEditSheet = false

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {
                
                VStack(spacing: 8) {
                    Text("Your Public Merchant Card")
                        .font(.system(size: 13, weight: .bold, design: .rounded))
                        .foregroundStyle(.secondary)
                        .textCase(.uppercase)
                    
                    Text("This is how your business will appear to users at the bottom of your landmark popups.")
                        .font(.system(size: 14))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 32)
                }
                .padding(.top, 16)
                
                let mStoreName = vm.storeName.isEmpty ? String(localized: "Your Store Name") : vm.storeName
                let mBio = vm.storeBio.isEmpty ? String(localized: "Add a short bio about your business here so users know what you do.") : vm.storeBio
                let mPhone = vm.phoneNumber.isEmpty ? String(localized: "No Phone Number") : vm.phoneNumber
                
                MerchantCard(
                    storeName: mStoreName,
                    logoUrl: vm.storeLogoUrl,
                    bio: mBio,
                    phone: mPhone,
                    website: vm.storeWebsite,
                    address: vm.storeAddress
                )
                .padding(.horizontal)
                
                Button {
                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                    showEditSheet = true
                } label: {
                    Text("Edit Profile Details")
                        .font(.system(size: 16, weight: .bold, design: .rounded))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 16)
                        .background(Color(red: 0.22, green: 0.49, blue: 1.00))
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .padding(.horizontal)
                }
                
                Spacer()
            }
        }
        .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
        .navigationTitle("Business Profile")
        .sheet(isPresented: $showEditSheet) {
            BusinessProfileEditSheet()
                .environmentObject(vm)
        }
    }
}

// MARK: - BusinessProfileEditSheet
struct BusinessProfileEditSheet: View {
    @Environment(\.dismiss) var dismiss
    @EnvironmentObject var vm: AuthViewModel
    
    @State private var draftName: String = ""
    @State private var draftPhone: String = ""
    @State private var draftBio: String = ""
    @State private var draftLogoUrl: String = ""
    
    @State private var draftWebsite: String = ""
    @State private var draftAddress: String = ""
    
    @State private var isSaving = false
    @FocusState private var IsKeyboard: Bool

    @State private var selectedPhotoItem: PhotosPickerItem? = nil
    @State private var logoUIImage: UIImage? = nil

    var body: some View {
        NavigationStack {
            Form {
                Section(header: Text("Basic Info"), footer: Text("Your store name and a short bio describing what you do.")) {
                    TextField("Store Name", text: $draftName)
                        .focused($IsKeyboard)
                    TextField("Short Bio", text: $draftBio, axis: .vertical)
                        .focused($IsKeyboard)
                        .lineLimit(3...5)
                }
                
                Section(header: Text("Store Logo"), footer: Text("Upload a square logo or image from your photo library.")) {
                    HStack(spacing: 16) {
                        ZStack {
                            Circle().fill(Color(red: 0.22, green: 0.49, blue: 1.00).opacity(0.15))
                            
                            if let logoUIImage {
                                Image(uiImage: logoUIImage)
                                    .resizable()
                                    .scaledToFill()
                                    .clipShape(Circle())
                            } else if let url = URL(string: draftLogoUrl.replacingOccurrences(of: "looksee-app-uploads.s3.us-east-1.amazonaws.com", with: "d1fjsmhmay9z6x.cloudfront.net").replacingOccurrences(of: "looksee-app-uploads.s3.amazonaws.com", with: "d1fjsmhmay9z6x.cloudfront.net")), !draftLogoUrl.isEmpty {
                                AsyncImage(url: url) { phase in
                                    if let image = phase.image {
                                        image.resizable().scaledToFill().clipShape(Circle())
                                    } else {
                                        Image(systemName: "storefront.fill")
                                            .font(.title2)
                                            .foregroundStyle(Color(red: 0.22, green: 0.49, blue: 1.00))
                                    }
                                }
                            } else {
                                Image(systemName: "storefront.fill")
                                    .font(.title2)
                                    .foregroundStyle(Color(red: 0.22, green: 0.49, blue: 1.00))
                            }
                        }
                        .frame(width: 56, height: 56)
                        
                        VStack(alignment: .leading, spacing: 6) {
                            PhotosPicker(selection: $selectedPhotoItem, matching: .images) {
                                HStack(spacing: 6) {
                                    Image(systemName: "photo.badge.plus")
                                    if draftLogoUrl.isEmpty && logoUIImage == nil {
                                        Text("Choose Photo")
                                    } else {
                                        Text("Change Logo")
                                    }
                                }
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(Color(red: 0.22, green: 0.49, blue: 1.00))
                            }
                            .buttonStyle(.borderless)
                            
                            if !draftLogoUrl.isEmpty || logoUIImage != nil {
                                Button(role: .destructive) {
                                    draftLogoUrl = ""
                                    logoUIImage = nil
                                    selectedPhotoItem = nil
                                } label: {
                                    Text("Remove Logo")
                                        .font(.system(size: 12))
                                }
                                .buttonStyle(.borderless)
                            }
                        }
                    }
                    .padding(.vertical, 4)
                }
                
                Section(header: Text("Contact Info")) {
                    TextField("Phone Number (Optional)", text: $draftPhone)
                        .focused($IsKeyboard)
                        .keyboardType(.phonePad)
                        .onChange(of: draftPhone) { _, newValue in
                            let filtered = newValue.filter { "0123456789".contains($0) }
                            if filtered.count > 10 { draftPhone = String(filtered.prefix(10)) }
                            else if draftPhone != filtered { draftPhone = filtered }
                        }
                    
                    TextField("Website (Optional)", text: $draftWebsite)
                        .focused($IsKeyboard)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled(true)
                    
                    TextField("Business Address (Optional)", text: $draftAddress)
                        .focused($IsKeyboard)
                        .textContentType(.fullStreetAddress)
                }
            }
            .contentShape(Rectangle())
            .onTapGesture {
                IsKeyboard = false
            }
            .navigationTitle("Edit Profile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button {
                        isSaving = true
                        
                        // 🚀 ADDED: @MainActor isolation to ensure dismiss works correctly!
                        Task { @MainActor in
                            let base64String = logoUIImage?.jpegData(compressionQuality: 0.4)?.base64EncodedString()
                            
                            let success = await vm.updateBusinessProfile(
                                storeName: draftName,
                                phoneNumber: draftPhone,
                                storeWebsite: draftWebsite,
                                storeAddress: draftAddress,
                                storeBio: draftBio,
                                storeLogoUrl: draftLogoUrl,
                                storeLogoBase64: base64String
                            )
                            isSaving = false
                            if success { dismiss() }
                        }
                    } label: {
                        if isSaving { ProgressView() }
                        else { Text("Save").bold() }
                    }
                    .disabled(isSaving)
                }
            }
            .onAppear {
                draftName = vm.storeName
                draftPhone = vm.phoneNumber
                draftBio = vm.storeBio
                draftLogoUrl = vm.storeLogoUrl
                
                draftWebsite = vm.storeWebsite
                draftAddress = vm.storeAddress
            }
            .onChange(of: selectedPhotoItem) { _, newItem in
                Task {
                    guard let newItem else { return }
                    if let data = try? await newItem.loadTransferable(type: Data.self),
                       let uiImage = UIImage(data: data) {
                        await MainActor.run {
                            self.logoUIImage = uiImage
                            self.draftLogoUrl = ""
                        }
                    }
                }
            }
        }
    }
}

// MARK: - UserProfileEditSheet (Username & Social Profile Editor)
struct UserProfileEditSheet: View {
    @Environment(\.dismiss) var dismiss
    @EnvironmentObject var vm: AuthViewModel
    
    @State private var draftUsername: String = ""
    @State private var isSaving = false
    @State private var errorMessage = ""
    @FocusState private var isKeyboardFocused: Bool

    @State private var showPhotoActionSheet = false
    @State private var showCameraPicker = false
    @State private var showGalleryPicker = false
    
    @State private var selectedPhotoItem: PhotosPickerItem? = nil
    @State private var logoUIImage: UIImage? = nil

    private let primaryColor = Color(red: 0.22, green: 0.49, blue: 1.00)

    private func resizeImageForUpload(image: UIImage) -> UIImage {
        let maxDimension: CGFloat = 400
        let size = image.size
        
        if size.width <= maxDimension && size.height <= maxDimension {
            return image
        }
        
        let ratio = min(maxDimension / size.width, maxDimension / size.height)
        let newSize = CGSize(width: size.width * ratio, height: size.height * ratio)
        let renderer = UIGraphicsImageRenderer(size: newSize)
        return renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: newSize))
        }
    }

    var body: some View {
        NavigationStack {
            ZStack {
                Color(red: 0.06, green: 0.06, blue: 0.10)
                    .ignoresSafeArea()
                    .onTapGesture { isKeyboardFocused = false }
                
                ScrollView {
                    VStack(spacing: 28) {
                        
                        // 1. AVATAR SECTION WITH CAMERA OVERLAY
                        VStack(spacing: 12) {
                            ZStack(alignment: .bottomTrailing) {
                                ZStack {
                                    Circle()
                                        .fill(LinearGradient(colors: [primaryColor.opacity(0.3), Color.purple.opacity(0.2)], startPoint: .topLeading, endPoint: .bottomTrailing))
                                        .frame(width: 114, height: 114)
                                    
                                    if let logoUIImage {
                                        Image(uiImage: logoUIImage)
                                            .resizable()
                                            .scaledToFill()
                                            .frame(width: 108, height: 108)
                                            .clipShape(Circle())
                                    } else if let url = URL(string: vm.profileImageUrl.replacingOccurrences(of: "looksee-app-uploads.s3.us-east-1.amazonaws.com", with: "d1fjsmhmay9z6x.cloudfront.net").replacingOccurrences(of: "looksee-app-uploads.s3.amazonaws.com", with: "d1fjsmhmay9z6x.cloudfront.net")), !vm.profileImageUrl.isEmpty {
                                        AsyncImage(url: url) { phase in
                                            if let image = phase.image {
                                                image.resizable().scaledToFill().frame(width: 108, height: 108).clipShape(Circle())
                                            } else {
                                                Image(systemName: "person.fill").font(.system(size: 44)).foregroundStyle(.white.opacity(0.6))
                                            }
                                        }
                                    } else {
                                        Image(systemName: "person.fill")
                                            .font(.system(size: 48))
                                            .foregroundStyle(.white.opacity(0.7))
                                    }
                                }
                                .overlay(Circle().stroke(LinearGradient(colors: [primaryColor, .purple], startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 2))
                                .shadow(color: primaryColor.opacity(0.3), radius: 12, x: 0, y: 6)

                                // Camera Action Badge
                                Button {
                                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                                    withAnimation { showPhotoActionSheet = true }
                                } label: {
                                    ZStack {
                                        Circle()
                                            .fill(primaryColor)
                                            .frame(width: 36, height: 36)
                                        Image(systemName: "camera.fill")
                                            .font(.system(size: 16, weight: .bold))
                                            .foregroundStyle(.white)
                                    }
                                    .overlay(Circle().stroke(Color(red: 0.06, green: 0.06, blue: 0.10), lineWidth: 3))
                                }
                                .offset(x: 2, y: 2)
                            }
                            .onTapGesture {
                                withAnimation { showPhotoActionSheet = true }
                            }

                            Button {
                                withAnimation { showPhotoActionSheet = true }
                            } label: {
                                Text("Edit picture")
                                    .font(.system(size: 14, weight: .semibold, design: .rounded))
                                    .foregroundStyle(primaryColor)
                            }
                        }
                        .padding(.top, 10)

                        // 2. USERNAME INPUT CARD
                        VStack(alignment: .leading, spacing: 10) {
                            Text("USERNAME")
                                .font(.system(size: 12, weight: .bold, design: .rounded))
                                .foregroundStyle(.white.opacity(0.5))
                                .padding(.leading, 4)

                            HStack(spacing: 8) {
                                Text("@")
                                    .font(.system(size: 18, weight: .bold, design: .rounded))
                                    .foregroundStyle(primaryColor)

                                TextField("username", text: $draftUsername)
                                    .focused($isKeyboardFocused)
                                    .font(.system(size: 16, weight: .semibold, design: .rounded))
                                    .foregroundStyle(.white)
                                    .textInputAutocapitalization(.never)
                                    .autocorrectionDisabled(true)
                                    .onChange(of: draftUsername) { _, newValue in
                                        draftUsername = newValue.lowercased().filter { "abcdefghijklmnopqrstuvwxyz0123456789_".contains($0) }
                                    }
                            }
                            .padding(16)
                            .background(Color.white.opacity(0.05))
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 16, style: .continuous)
                                    .stroke(isKeyboardFocused ? primaryColor : Color.white.opacity(0.1), lineWidth: 1)
                            )

                            Text("Usernames must be letters, numbers, and underscores only.")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(.white.opacity(0.4))
                                .padding(.leading, 4)
                        }
                        .padding(.horizontal, 20)

                        // 3. ERROR MESSAGE
                        if !errorMessage.isEmpty {
                            HStack(alignment: .top, spacing: 8) {
                                Image(systemName: "exclamationmark.triangle.fill")
                                Text(errorMessage)
                            }
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(.red)
                            .padding(.horizontal, 20)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }

                        // 4. SAVE BUTTON
                        Button {
                            UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
                            isSaving = true
                            errorMessage = ""
                            
                            // 🚀 ADDED: @MainActor isolation to ensure dismiss works correctly!
                            Task { @MainActor in
                                var base64String: String? = nil
                                if let rawImage = logoUIImage {
                                    let compressedImage = resizeImageForUpload(image: rawImage)
                                    base64String = compressedImage.jpegData(compressionQuality: 0.6)?.base64EncodedString()
                                }
                                
                                let result = await vm.updateUserIdentity(newUsername: draftUsername, emailToSave: vm.userEmail, profileBase64: base64String)
                                isSaving = false
                                if result.success {
                                    dismiss()
                                } else {
                                    errorMessage = result.error ?? "Failed to update profile."
                                }
                            }
                        } label: {
                            HStack(spacing: 8) {
                                if isSaving {
                                    ProgressView().tint(.white)
                                } else {
                                    Text("Save Changes")
                                        .font(.system(size: 16, weight: .bold, design: .rounded))
                                }
                            }
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 16)
                            .background(draftUsername.isEmpty || isSaving ? Color.gray.opacity(0.3) : primaryColor)
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .shadow(color: draftUsername.isEmpty ? .clear : primaryColor.opacity(0.3), radius: 10, x: 0, y: 4)
                        }
                        .disabled(draftUsername.isEmpty || isSaving)
                        .padding(.horizontal, 20)
                        .padding(.top, 10)
                    }
                }
                
                // Bottom Sheet Menu
                if showPhotoActionSheet {
                    ZStack {
                        Color.black.opacity(0.5)
                            .ignoresSafeArea()
                            .onTapGesture {
                                withAnimation(.easeOut(duration: 0.2)) { showPhotoActionSheet = false }
                            }
                        
                        VStack {
                            Spacer()
                            VStack(spacing: 0) {
                                Text("Change Profile Picture")
                                    .font(.system(size: 15, weight: .bold))
                                    .foregroundStyle(.secondary)
                                    .padding(.vertical, 16)
                                
                                Divider().background(Color.white.opacity(0.1))
                                
                                Button {
                                    withAnimation { showPhotoActionSheet = false }
                                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) {
                                        showCameraPicker = true
                                    }
                                } label: {
                                    Text("Take Photo")
                                        .font(.system(size: 18, weight: .semibold))
                                        .foregroundStyle(.white)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 16)
                                }
                                
                                Divider().background(Color.white.opacity(0.1))
                                
                                Button {
                                    withAnimation { showPhotoActionSheet = false }
                                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) {
                                        showGalleryPicker = true
                                    }
                                } label: {
                                    Text("Choose from Library")
                                        .font(.system(size: 18, weight: .semibold))
                                        .foregroundStyle(.white)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 16)
                                }
                                
                                if logoUIImage != nil || !vm.profileImageUrl.isEmpty {
                                    Divider().background(Color.white.opacity(0.1))
                                    
                                    Button {
                                        withAnimation { showPhotoActionSheet = false }
                                        logoUIImage = nil
                                        vm.profileImageUrl = ""
                                    } label: {
                                        Text("Remove Photo")
                                            .font(.system(size: 18, weight: .bold))
                                            .foregroundStyle(.red)
                                            .frame(maxWidth: .infinity)
                                            .padding(.vertical, 16)
                                    }
                                }
                            }
                            .background(Color(red: 0.12, green: 0.12, blue: 0.16))
                            .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                            .padding(.horizontal, 20)
                            .padding(.bottom, 30)
                        }
                        .transition(.move(edge: .bottom))
                    }
                    .zIndex(100)
                }
            }
            .navigationTitle("Edit Profile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .foregroundStyle(.white.opacity(0.7))
                        .disabled(isSaving)
                }
            }
            .onAppear {
                draftUsername = vm.username
            }
            .fullScreenCover(isPresented: $showCameraPicker) {
                CameraPicker(image: $logoUIImage)
                    .ignoresSafeArea()
            }
            .photosPicker(isPresented: $showGalleryPicker, selection: $selectedPhotoItem, matching: .images)
            .onChange(of: selectedPhotoItem) { _, newItem in
                Task {
                    guard let newItem else { return }
                    if let data = try? await newItem.loadTransferable(type: Data.self),
                       let uiImage = UIImage(data: data) {
                        await MainActor.run {
                            self.logoUIImage = uiImage
                        }
                    }
                }
            }
        }
        .preferredColorScheme(.dark)
    }
}

// MARK: - Camera Picker Wrapper
struct CameraPicker: UIViewControllerRepresentable {
    @Binding var image: UIImage?
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.allowsEditing = true
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}

    func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: CameraPicker

        init(_ parent: CameraPicker) {
            self.parent = parent
        }

        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey : Any]) {
            if let editedImage = info[.editedImage] as? UIImage {
                parent.image = editedImage
            } else if let originalImage = info[.originalImage] as? UIImage {
                parent.image = originalImage
            }
            parent.dismiss()
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
            parent.dismiss()
        }
    }
}


// Full-screen confirmation keeps the account signed in throughout cancellation.
private struct SubscriptionCancellationScreen: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var vm: AuthViewModel
    @EnvironmentObject private var authState: AuthState
    @State private var acknowledgement = ""
    @State private var completed = false

    private var canConfirm: Bool {
        acknowledgement == "I understand" && !vm.isCancellingSubscription && vm.isSignedIn
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    Image(systemName: completed ? "checkmark.circle.fill" : "calendar.badge.exclamationmark")
                        .font(.system(size: 44))
                        .foregroundStyle(completed ? Color.green : Color.orange)
                        .accessibilityHidden(true)
                    Text(completed ? "Renewal update confirmed" : "Before you cancel")
                        .font(.largeTitle.bold())
                    if completed {
                        Text(vm.cancellationMessage)
                        Text("You remain signed in. Your account will use the verified-user layout when paid access ends.")
                        if vm.subscriptionExpiresAt > 0 {
                            dateRow("Access ends", timestamp: vm.subscriptionExpiresAt)
                        }
                        Button("Done") { dismiss() }
                            .buttonStyle(.borderedProminent)
                    } else {
                        Text("Canceling stops automatic renewal. You keep your current access through its expiration date.")
                        if vm.subscriptionExpiresAt > 0 {
                            dateRow("Access ends", timestamp: vm.subscriptionExpiresAt)
                            dateRow("Landmark exclusion begins", timestamp: vm.subscriptionExpiresAt + 15 * 86400)
                            dateRow("Permanent deletion becomes eligible", timestamp: vm.subscriptionExpiresAt + 30 * 86400)
                        } else {
                            Text("The schedule below starts when your paid access expires, not when you press this button. Your expiration date will be shown when billing confirms it.")
                                .foregroundStyle(.secondary)
                        }
                        consequence("Your account stays", "You stay signed in and can continue using the verified free account. Business features end when your paid access expires.")
                        consequence("Tokens", "Unused subscription tokens expire with their allowance period and do not return after a gap in paid access. Separately purchased tokens do not expire; they stay on your account but require an active paid plan to use. Trial tokens follow their trial expiration.")
                        consequence("First 14 days after expiry", "Your landmarks enter the subscription grace period, with expiration reminders.")
                        consequence("15 days after expiry", "Your landmarks are scheduled for exclusion from the app and models.")
                        consequence("30 days after expiry", "Your landmarks and uploaded media become eligible for permanent deletion. Do not rely on a delay in processing to recover them.")
                        consequence("If you return later", "Resubscribing before permanent deletion can stop subscription-related cleanup. It does not undo a separate deletion request. Once landmarks are permanently deleted, they cannot be restored: you must upload and create them again using tokens.")
                        Text("Type I understand to confirm")
                            .font(.headline)
                        TextField("I understand", text: $acknowledgement)
                            .textFieldStyle(.roundedBorder)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .disabled(vm.isCancellingSubscription)
                        if !vm.cancellationError.isEmpty {
                            Text(vm.cancellationError).foregroundStyle(.red)
                                .accessibilityLabel("Cancellation error: " + vm.cancellationError)
                        }
                        Button(role: .destructive) {
                            Task { @MainActor in
                                if await vm.cancelSubscription() {
                                    if vm.hasVerifiedSubscriptionStatus {
                                        authState.tier = vm.currentTier
                                        authState.didSignOut = false
                                        authState.isReady = true
                                    }
                                    completed = true
                                }
                            }
                        } label: {
                            HStack {
                                if vm.isCancellingSubscription { ProgressView() }
                                Text(vm.isCancellingSubscription ? "Confirming…" : "Confirm cancellation")
                            }.frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(!canConfirm)
                        Button("Keep my plan") { dismiss() }
                            .frame(maxWidth: .infinity)
                            .disabled(vm.isCancellingSubscription)
                    }
                }.padding(24)
            }
            .navigationTitle("Subscription")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }.disabled(vm.isCancellingSubscription)
                }
            }
            .interactiveDismissDisabled(vm.isCancellingSubscription)
            .task { await vm.fetchUserUsageStats() }
        }
    }

    private func consequence(_ title: String, _ detail: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.headline)
            Text(detail).foregroundStyle(.secondary)
        }
    }

    private func dateRow(_ title: String, timestamp: TimeInterval) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.subheadline.bold())
            Text(Date(timeIntervalSince1970: timestamp), format: .dateTime.month(.wide).day().year().hour().minute())
        }
    }
}


// MARK: - Transaction History

private struct BillingHistoryResponse: Decodable {
    let transactions: [BillingTransaction]
    let summary: BillingHistorySummary?
    let partialWarning: String?
}

private struct BillingHistorySummary: Decodable {
    let totalSpentCents: Int
    let transactionCount: Int
    let currency: String
    let activePlanYears: Int
    let activePlanCents: Int
    let subscriptionExpiresAt: Int
    let cancelAtPeriodEnd: Bool
    let isFreeTrial: Bool
    let tokenBalance: Int
}

private struct BillingTransaction: Decodable, Identifiable {
    let id: String
    let referenceId: String
    let title: String
    let subtitle: String
    let category: String
    let status: String
    let amountCents: Int
    let amountRefundedCents: Int
    let currency: String
    let createdAt: Int
    let paymentMethod: String
    let tokens: Int
    let receiptUrl: String
}

struct TransactionHistoryView: View {
    @EnvironmentObject var vm: AuthViewModel
    @Environment(\.openURL) private var openURL

    private enum Filter: String, CaseIterable, Identifiable {
        case all = "All"
        case plans = "Plans"
        case tokens = "Tokens"
        var id: String { rawValue }
    }

    @State private var transactions: [BillingTransaction] = []
    @State private var summary: BillingHistorySummary?
    @State private var partialWarning: String?
    @State private var selectedFilter: Filter = .all
    @State private var selectedReceipt: BillingTransaction?
    @State private var isLoading = true
    @State private var errorMessage: String?

    private let primaryColor = Color(red: 0.22, green: 0.49, blue: 1.00)

    private var filteredTransactions: [BillingTransaction] {
        switch selectedFilter {
        case .all:
            return transactions
        case .plans:
            return transactions.filter { $0.category == "subscription" || $0.category == "trial" }
        case .tokens:
            return transactions.filter { $0.category == "token_pack" }
        }
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                if let summary {
                    summaryCard(summary)
                }

                if let partialWarning, !partialWarning.isEmpty {
                    HStack(spacing: 10) {
                        Image(systemName: "info.circle.fill")
                            .foregroundStyle(.orange)
                        Text(partialWarning)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                        Spacer()
                    }
                    .padding(12)
                    .background(Color.orange.opacity(0.1))
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .padding(.horizontal)
                }

                Picker("Filter", selection: $selectedFilter) {
                    ForEach(Filter.allCases) { filter in
                        Text(filter.rawValue).tag(filter)
                    }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal)

                if isLoading && transactions.isEmpty {
                    VStack(spacing: 12) {
                        ProgressView()
                        Text("Loading transaction history...")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 48)
                } else if let errorMessage, transactions.isEmpty {
                    VStack(spacing: 12) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .font(.system(size: 36))
                            .foregroundStyle(.orange)
                        Text("Could Not Load Transactions")
                            .font(.headline)
                        Text(errorMessage)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 24)
                        Button("Try Again") {
                            Task { await loadHistory() }
                        }
                        .font(.system(size: 15, weight: .bold, design: .rounded))
                        .padding(.horizontal, 20)
                        .padding(.vertical, 10)
                        .background(primaryColor)
                        .foregroundStyle(.white)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 44)
                } else if filteredTransactions.isEmpty {
                    VStack(spacing: 10) {
                        Image(systemName: "receipt")
                            .font(.system(size: 38))
                            .foregroundStyle(.secondary)
                        Text(selectedFilter == .all ? "No Transactions Yet" : "No Matching Transactions")
                            .font(.headline)
                        Text(
                            selectedFilter == .all
                            ? "Your subscription plans, token purchases, and receipts will appear here."
                            : "Try switching to All to see your complete billing history."
                        )
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 28)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 48)
                } else {
                    VStack(spacing: 12) {
                        ForEach(filteredTransactions) { txn in
                            transactionCard(txn)
                        }
                    }
                    .padding(.horizontal)
                }
            }
            .padding(.vertical, 16)
        }
        .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
        .navigationTitle("Transaction History")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable {
            await loadHistory()
        }
        .task {
            await loadHistory()
        }
        .sheet(item: $selectedReceipt) { txn in
            TransactionReceiptSheet(transaction: txn, userEmail: vm.userEmail)
        }
    }

    private func summaryCard(_ s: BillingHistorySummary) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("TOTAL SPENT")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.secondary)
                    Text(formatCurrency(cents: s.totalSpentCents, currency: s.currency))
                        .font(.system(size: 28, weight: .bold, design: .rounded))
                        .foregroundStyle(.primary)
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 4) {
                    Text("TRANSACTIONS")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.secondary)
                    Text("\(s.transactionCount)")
                        .font(.system(size: 20, weight: .bold, design: .rounded))
                        .foregroundStyle(primaryColor)
                }
            }

            if s.subscriptionExpiresAt > 0 || s.tokenBalance > 0 {
                Divider()
                HStack {
                    if s.subscriptionExpiresAt > 0 {
                        let expDate = Date(timeIntervalSince1970: TimeInterval(s.subscriptionExpiresAt))
                        Label(
                            s.cancelAtPeriodEnd
                            ? "Ends \(expDate.formatted(date: .abbreviated, time: .omitted))"
                            : "Access through \(expDate.formatted(date: .abbreviated, time: .omitted))",
                            systemImage: "calendar"
                        )
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Label("\(s.tokenBalance) tokens", systemImage: "circle.hexagongrid.fill")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.orange)
                }
            }
        }
        .padding(18)
        .background(Color(uiColor: .secondarySystemGroupedBackground))
        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
        .padding(.horizontal)
    }

    private func transactionCard(_ txn: BillingTransaction) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top, spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(iconColor(for: txn).opacity(0.14))
                        .frame(width: 42, height: 42)
                    Image(systemName: iconName(for: txn))
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(iconColor(for: txn))
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text(txn.title)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(2)

                    if txn.createdAt > 0 {
                        Text(formatDate(txn.createdAt))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    if !txn.subtitle.isEmpty {
                        Text(txn.subtitle)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer(minLength: 8)

                VStack(alignment: .trailing, spacing: 6) {
                    Text(displayAmount(for: txn))
                        .font(.system(size: 16, weight: .bold, design: .rounded))
                        .foregroundStyle(txn.status == "refunded" ? .secondary : .primary)
                        .strikethrough(txn.status == "refunded")

                    statusBadge(for: txn.status)
                }
            }
            .padding(16)

            Divider()
                .padding(.horizontal, 16)

            Button {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                selectedReceipt = txn
            } label: {
                HStack(spacing: 6) {
                    Image(systemName: "doc.text.fill")
                        .font(.caption.weight(.semibold))
                    Text("View Receipt")
                        .font(.caption.weight(.semibold))
                    Spacer()
                    Image(systemName: "chevron.right")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.secondary)
                }
                .foregroundStyle(primaryColor)
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .background(Color(uiColor: .secondarySystemGroupedBackground))
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .shadow(color: .black.opacity(0.03), radius: 6, x: 0, y: 2)
    }

    private func iconName(for txn: BillingTransaction) -> String {
        switch txn.category {
        case "token_pack": return "circle.hexagongrid.fill"
        case "trial": return "sparkles"
        case "subscription": return "crown.fill"
        default: return "creditcard.fill"
        }
    }

    private func iconColor(for txn: BillingTransaction) -> Color {
        switch txn.category {
        case "token_pack": return .orange
        case "trial": return .purple
        case "subscription": return primaryColor
        default: return .gray
        }
    }

    private func statusBadge(for status: String) -> some View {
        let (label, color): (String, Color) = {
            switch status.lowercased() {
            case "paid": return ("Paid", .green)
            case "trial": return ("Free Trial", .purple)
            case "refunded": return ("Refunded", .orange)
            case "partially_refunded": return ("Partial Refund", .orange)
            case "pending": return ("Pending", .yellow)
            case "failed": return ("Failed", .red)
            default: return (status.capitalized, .secondary)
            }
        }()

        return Text(label)
            .font(.caption2.weight(.bold))
            .foregroundStyle(color)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(color.opacity(0.14))
            .clipShape(Capsule())
    }

    private func displayAmount(for txn: BillingTransaction) -> String {
        if txn.status == "trial" && txn.amountCents == 0 {
            return "$0.00"
        }
        if txn.amountCents == 0 && txn.tokens > 0 {
            return "+\(txn.tokens) tok"
        }
        return formatCurrency(cents: txn.amountCents, currency: txn.currency)
    }

    private func formatCurrency(cents: Int, currency: String) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = currency.isEmpty ? "USD" : currency.uppercased()
        let amount = Double(cents) / 100.0
        return formatter.string(from: NSNumber(value: amount)) ?? String(format: "$%.2f", amount)
    }

    private func formatDate(_ epochSeconds: Int) -> String {
        let date = Date(timeIntervalSince1970: TimeInterval(epochSeconds))
        return date.formatted(date: .abbreviated, time: .shortened)
    }

    private func loadHistory() async {
        await MainActor.run {
            isLoading = true
            errorMessage = nil
        }

        guard let url = URL(string: "https://d11vl3v9w133rh.cloudfront.net/checkout") else {
            await MainActor.run {
                errorMessage = "Invalid billing endpoint."
                isLoading = false
            }
            return
        }

        let idToken = await vm.fetchIdToken()
        guard !idToken.isEmpty else {
            await MainActor.run {
                errorMessage = "Please sign in again to view your transactions."
                isLoading = false
            }
            return
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("Bearer \(idToken)", forHTTPHeaderField: "Authorization")

        var payload: [String: Any] = ["purchaseType": "billing_history"]
        if !vm.userId.isEmpty {
            payload["userId"] = vm.userId
        }

        do {
            request.httpBody = try JSONSerialization.data(withJSONObject: payload)
            let (data, response) = try await URLSession.shared.data(for: request)
            guard let http = response as? HTTPURLResponse else {
                throw URLError(.badServerResponse)
            }
            guard (200...299).contains(http.statusCode) else {
                let serverMsg = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String
                throw NSError(
                    domain: "TransactionHistory",
                    code: http.statusCode,
                    userInfo: [NSLocalizedDescriptionKey: serverMsg ?? "Server returned status \(http.statusCode)."]
                )
            }
            let decoded = try JSONDecoder().decode(BillingHistoryResponse.self, from: data)
            await MainActor.run {
                self.transactions = decoded.transactions
                self.summary = decoded.summary
                self.partialWarning = decoded.partialWarning
                self.isLoading = false
            }
        } catch {
            await MainActor.run {
                self.errorMessage = error.localizedDescription
                self.isLoading = false
            }
        }
    }
}


private struct TransactionReceiptSheet: View {
    let transaction: BillingTransaction
    let userEmail: String

    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var copiedReference = false

    private let primaryColor = Color(red: 0.22, green: 0.49, blue: 1.00)
    private let supportEmail = "looksee.support@informationoutpost.com"

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    // Header Summary
                    VStack(spacing: 12) {
                        ZStack {
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                .fill(accentColor.opacity(0.15))
                                .frame(width: 56, height: 56)
                            Image(systemName: iconName)
                                .font(.system(size: 26, weight: .semibold))
                                .foregroundStyle(accentColor)
                        }

                        VStack(spacing: 4) {
                            Text("Information Outpost, LLC")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                                .textCase(.uppercase)
                            Text(transaction.title)
                                .font(.system(size: 19, weight: .bold, design: .rounded))
                                .foregroundStyle(.primary)
                                .multilineTextAlignment(.center)
                        }

                        Text(formattedAmount)
                            .font(.system(size: 36, weight: .bold, design: .rounded))
                            .foregroundStyle(transaction.status == "refunded" ? .secondary : .primary)
                            .strikethrough(transaction.status == "refunded")

                        Text(statusMeta.label)
                            .font(.caption.weight(.bold))
                            .foregroundStyle(statusMeta.color)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 5)
                            .background(statusMeta.color.opacity(0.15))
                            .clipShape(Capsule())
                    }
                    .frame(maxWidth: .infinity)
                    .padding(22)
                    .background(Color(uiColor: .secondarySystemGroupedBackground))
                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))

                    // Structured Details
                    VStack(spacing: 0) {
                        receiptRow(label: "Item", value: transaction.title)

                        if transaction.createdAt > 0 {
                            Divider().padding(.leading, 16)
                            receiptRow(label: "Date", value: formattedDateOnly)
                            Divider().padding(.leading, 16)
                            receiptRow(label: "Time", value: formattedTimeOnly)
                        }

                        Divider().padding(.leading, 16)
                        receiptRow(
                            label: "Payment Method",
                            value: transaction.paymentMethod.isEmpty ? "Card on file" : transaction.paymentMethod
                        )

                        if transaction.tokens > 0 {
                            Divider().padding(.leading, 16)
                            receiptRow(label: "Tokens Included", value: "+\(transaction.tokens)")
                        }

                        if transaction.amountRefundedCents > 0 {
                            Divider().padding(.leading, 16)
                            receiptRow(
                                label: "Refunded",
                                value: formatCurrency(cents: transaction.amountRefundedCents, currency: transaction.currency)
                            )
                        }

                        if !userEmail.isEmpty {
                            Divider().padding(.leading, 16)
                            receiptRow(label: "Account", value: userEmail)
                        }

                        if !transaction.referenceId.isEmpty {
                            Divider().padding(.leading, 16)
                            HStack(alignment: .center, spacing: 12) {
                                Text("Reference ID")
                                    .font(.subheadline)
                                    .foregroundStyle(.secondary)
                                Spacer(minLength: 12)
                                Button {
                                    UIPasteboard.general.string = transaction.referenceId
                                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                    copiedReference = true
                                    DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
                                        copiedReference = false
                                    }
                                } label: {
                                    HStack(spacing: 5) {
                                        Text(shortReferenceId)
                                            .font(.subheadline.monospaced())
                                            .foregroundStyle(.primary)
                                            .lineLimit(1)
                                        Image(systemName: copiedReference ? "checkmark.circle.fill" : "doc.on.doc")
                                            .font(.caption)
                                            .foregroundStyle(copiedReference ? .green : primaryColor)
                                    }
                                }
                                .buttonStyle(.plain)
                            }
                            .padding(.horizontal, 16)
                            .padding(.vertical, 13)
                        }
                    }
                    .background(Color(uiColor: .secondarySystemGroupedBackground))
                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))

                    // Actions
                    VStack(spacing: 10) {
                        ShareLink(item: shareSummary) {
                            HStack(spacing: 8) {
                                Image(systemName: "square.and.arrow.up")
                                    .font(.system(size: 15, weight: .semibold))
                                Text("Share Receipt")
                                    .font(.system(size: 15, weight: .bold, design: .rounded))
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 14)
                            .background(primaryColor)
                            .foregroundStyle(.white)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }

                        if let stripeURL = URL(string: transaction.receiptUrl), !transaction.receiptUrl.isEmpty {
                            Button {
                                openURL(stripeURL)
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: "arrow.up.right.square")
                                        .font(.footnote.weight(.semibold))
                                    Text("Open Official Stripe Receipt")
                                        .font(.footnote.weight(.semibold))
                                }
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 12)
                                .background(Color(uiColor: .secondarySystemGroupedBackground))
                                .foregroundStyle(primaryColor)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            }
                            .buttonStyle(.plain)
                        }
                    }

                    // Support Footer
                    VStack(spacing: 6) {
                        Text("Questions about this receipt?")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                        Button {
                            let subject = "LookSee Receipt Inquiry (\(transaction.referenceId))"
                                .addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "LookSee%20Receipt%20Inquiry"
                            if let mailURL = URL(string: "mailto:\(supportEmail)?subject=\(subject)") {
                                openURL(mailURL)
                            }
                        } label: {
                            Text(supportEmail)
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(primaryColor)
                        }
                        .buttonStyle(.plain)

                        Text("Payments securely processed by Stripe.")
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                            .padding(.top, 2)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 10)
                }
                .padding(16)
            }
            .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
            .navigationTitle("Receipt")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }
                        .font(.system(size: 16, weight: .semibold))
                }
            }
        }
    }

    private func receiptRow(label: String, value: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Text(label)
                .font(.subheadline)
                .foregroundStyle(.secondary)
            Spacer(minLength: 12)
            Text(value)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.primary)
                .multilineTextAlignment(.trailing)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 13)
    }

    private var iconName: String {
        switch transaction.category {
        case "token_pack": return "circle.hexagongrid.fill"
        case "trial": return "sparkles"
        case "subscription": return "crown.fill"
        default: return "creditcard.fill"
        }
    }

    private var accentColor: Color {
        switch transaction.category {
        case "token_pack": return .orange
        case "trial": return .purple
        case "subscription": return primaryColor
        default: return .gray
        }
    }

    private var statusMeta: (label: String, color: Color) {
        switch transaction.status.lowercased() {
        case "paid": return ("Paid", .green)
        case "trial": return ("Free Trial", .purple)
        case "refunded": return ("Refunded", .orange)
        case "partially_refunded": return ("Partial Refund", .orange)
        case "pending": return ("Pending", .yellow)
        case "failed": return ("Failed", .red)
        default: return (transaction.status.capitalized, .secondary)
        }
    }

    private var formattedAmount: String {
        if transaction.status == "trial" && transaction.amountCents == 0 {
            return "$0.00"
        }
        return formatCurrency(cents: transaction.amountCents, currency: transaction.currency)
    }

    private var formattedDateOnly: String {
        let date = Date(timeIntervalSince1970: TimeInterval(transaction.createdAt))
        return date.formatted(date: .long, time: .omitted)
    }

    private var formattedTimeOnly: String {
        let date = Date(timeIntervalSince1970: TimeInterval(transaction.createdAt))
        return date.formatted(date: .omitted, time: .shortened)
    }

    private var shortReferenceId: String {
        let ref = transaction.referenceId
        if ref.count <= 18 { return ref }
        return "\(ref.prefix(10))...\(ref.suffix(6))"
    }

    private var shareSummary: String {
        var lines = [
            "LookSee Receipt — Information Outpost, LLC",
            "Item: \(transaction.title)",
            "Amount: \(formattedAmount) (\(statusMeta.label))",
        ]
        if transaction.createdAt > 0 {
            lines.append("Date: \(formattedDateOnly) at \(formattedTimeOnly)")
        }
        if !transaction.paymentMethod.isEmpty {
            lines.append("Payment Method: \(transaction.paymentMethod)")
        }
        if !transaction.referenceId.isEmpty {
            lines.append("Reference ID: \(transaction.referenceId)")
        }
        lines.append("Support: \(supportEmail)")
        return lines.joined(separator: "\n")
    }

    private func formatCurrency(cents: Int, currency: String) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = currency.isEmpty ? "USD" : currency.uppercased()
        let amount = Double(cents) / 100.0
        return formatter.string(from: NSNumber(value: amount)) ?? String(format: "$%.2f", amount)
    }
}
