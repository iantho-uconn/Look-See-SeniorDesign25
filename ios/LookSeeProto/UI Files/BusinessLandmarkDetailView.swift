//
//  BusinessLandmarkDetailView.swift
//  LookSeeProto
//
//  Detail/edit page for one business-owned landmark.
//

import SwiftUI
import PhotosUI
import UniformTypeIdentifiers
import AVFoundation

struct BusinessLandmarkDetailView: View {
    let landmark: BusinessLandmark
    let onLandmarkUpdated: (BusinessLandmark) -> Void
    let onLandmarkDeleted: (String) -> Void
    let onPromotionTitlesChanged: (String, [String]) -> Void

    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var container = VariableContainer.shared
    @StateObject private var locationManager = LocationManager()

    @State private var currentLandmark: BusinessLandmark
    @State private var displayedName: String
    @State private var draftDisplayName: String
    @State private var isEditingDisplayName = false
    @State private var isSavingDisplayName = false
    @State private var displayNameErrorMessage: String?

    @State private var displayedShortDescription: String
    @State private var draftShortDescription: String
    @State private var isEditingDescription = false
    @State private var isShowingPopupPreview = false
    @State private var isSavingDescription = false
    @State private var saveErrorMessage: String?

    @State private var displayedLatitude: Double?
    @State private var displayedLongitude: Double?
    @State private var isEditingLocation = false
    @State private var isSavingLocation = false
    @State private var locationErrorMessage: String?

    @State private var displayedIsActive: Bool
    @State private var displayedIsVisibleOnMap: Bool
    @State private var displayedPromotionEnabled: Bool
    @State private var displayedCleanFrameCount: Int
    @State private var isSavingManagement = false
    @State private var managementErrorMessage: String?
    @State private var managementUpdateTask: Task<Void, Never>?

    @State private var promotions: [BusinessPromotion] = []
    @State private var isLoadingPromotions = false
    @State private var promotionErrorMessage: String?
    @State private var promotionEditorContext: BusinessPromotionEditorContext?
    @State private var promotionPendingDelete: BusinessPromotion?
    @State private var savingPromotionIds: Set<String> = []

    @State private var isShowingDeleteLandmarkSheet = false
    @State private var deleteConfirmationText = ""
    @State private var isDeletingLandmark = false
    @State private var deleteErrorMessage: String?

    @State private var isShowingAppealSheet = false
    @State private var appealDraftMessage = ""
    @State private var isSubmittingAppeal = false
    @State private var appealErrorMessage: String?
    @State private var appealSuccessMessage: String?

    @State private var showPositivePicker = false
    @State private var showNegativePicker = false
    @State private var showPositiveCamera = false
    @State private var showNegativeCamera = false
    @State private var selectedPositiveMediaItems: [PhotosPickerItem] = []
    @State private var selectedNegativeMediaItems: [PhotosPickerItem] = []

    @State private var pendingPositiveVideoURLs: [URL] = []
    @State private var pendingNegativeVideo: CapturedNegativeVideo?

    @State private var isUploadingMedia = false
    @State private var activeUploadRole: BusinessDatasetRole?
    @State private var uploadStatusMessage: String?
    @State private var uploadErrorMessage: String?
    @State private var uploadProgressText: String?

    @State private var displayedWebsiteUrl: String
    @State private var draftWebsiteUrl: String
    @State private var isEditingWebsiteUrl = false
    @State private var isSavingWebsiteUrl = false
    @State private var websiteUrlErrorMessage: String?

    @State private var displayedThumbnailUrl: String
    @State private var isUploadingThumbnail = false
    @State private var thumbnailErrorMessage: String?
    @State private var showThumbnailSourceDialog = false
    @State private var showThumbnailCamera = false
    @State private var showThumbnailLibrary = false
    @State private var selectedThumbnailItem: PhotosPickerItem? = nil

    @FocusState private var IsKeyboard: Bool

    private let service = BusinessLandmarkService()
    private let promotionService = BusinessPromotionService()
    private let maxSelectionCount = 10
    private let maxDisplayNameLength = 80

    private let maxPositiveVideoDuration: TimeInterval = 120
    private let maxNegativeVideoDuration: TimeInterval = 45

    private let primaryColor = Color(red: 0.22, green: 0.49, blue: 1.00)

    init(
        landmark: BusinessLandmark,
        onLandmarkUpdated: @escaping (BusinessLandmark) -> Void = { _ in },
        onLandmarkDeleted: @escaping (String) -> Void = { _ in },
        onPromotionTitlesChanged: @escaping (String, [String]) -> Void = { _, _ in }
    ) {
        self.landmark = landmark
        self.onLandmarkUpdated = onLandmarkUpdated
        self.onLandmarkDeleted = onLandmarkDeleted
        self.onPromotionTitlesChanged = onPromotionTitlesChanged

        let initialDisplayName = landmark.effectiveDisplayName

        let initialDescription = landmark.shortDescription?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        let initialWebsiteUrl = landmark.websiteUrl?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        let initialThumbnailUrl = landmark.thumbnailUrl?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        let cachedInactive = VariableContainer.isLandmarkInactive(landmark.landmarkId)
        let cachedHidden = VariableContainer.isLandmarkHiddenOnMap(landmark.landmarkId)
        let initialActive: Bool
        let initialVisibleOnMap: Bool
        if VariableContainer.shared.isLocallyModified(landmark.landmarkId) {
            initialActive = !cachedInactive
            initialVisibleOnMap = initialActive && !cachedHidden
        } else {
            initialActive = landmark.isActive ?? true
            initialVisibleOnMap = initialActive && (landmark.isVisibleOnMap ?? true)
        }

        _currentLandmark = State(initialValue: landmark)
        _displayedName = State(initialValue: initialDisplayName)
        _draftDisplayName = State(initialValue: initialDisplayName)
        _displayedShortDescription = State(initialValue: initialDescription)
        _draftShortDescription = State(initialValue: initialDescription)
        _displayedLatitude = State(initialValue: landmark.latitude)
        _displayedLongitude = State(initialValue: landmark.longitude)
        _displayedIsActive = State(initialValue: initialActive)
        _displayedIsVisibleOnMap = State(initialValue: initialVisibleOnMap)
        _displayedPromotionEnabled = State(initialValue: landmark.promotionEnabled ?? false)
        _displayedCleanFrameCount = State(initialValue: landmark.cleanFrameCount ?? 0)
        _displayedWebsiteUrl = State(initialValue: initialWebsiteUrl)
        _draftWebsiteUrl = State(initialValue: initialWebsiteUrl)
        _displayedThumbnailUrl = State(initialValue: initialThumbnailUrl)
    }

    private func sanitizedErrorMessage(_ error: Error) -> String? {
        if error is URLError || error is DecodingError {
            return LookSeeFailure.local(error, "Landmark request", "LANDMARK").localizedDescription
        }
        let raw = error.localizedDescription
        if raw.localizedCaseInsensitiveContains("<!DOCTYPE HTML") ||
           raw.localizedCaseInsensitiveContains("<HTML>") ||
           raw.localizedCaseInsensitiveContains("Generated by cloudfront") ||
           raw.localizedCaseInsensitiveContains("Request blocked") {
            return nil
        }
        return raw
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {

                statusBanner

                if currentLandmark.isModerationLocked {
                    moderationActionCard
                }

                // MARK: - Header
                VStack(alignment: .leading, spacing: 12) {
                    HStack(alignment: .center, spacing: 16) {
                        ZStack {
                            if let url = resolvedThumbnailURL {
                                AsyncImage(url: url) { phase in
                                    if let image = phase.image {
                                        image.resizable().scaledToFill()
                                    } else {
                                        Color(uiColor: .tertiarySystemFill)
                                    }
                                }
                            } else {
                                Color(uiColor: .tertiarySystemFill)
                                Image(systemName: "photo")
                                    .font(.system(size: 24, weight: .semibold))
                                    .foregroundStyle(.secondary)
                            }

                            if isUploadingThumbnail {
                                Color.black.opacity(0.45)
                                ProgressView().tint(.white)
                            }
                        }
                        .frame(width: 72, height: 72)
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))

                        VStack(alignment: .leading, spacing: 6) {
                            Text(displayedName.isEmpty ? "Untitled Landmark" : displayedName)
                                .font(.system(size: 24, weight: .bold, design: .rounded))
                                .foregroundStyle(.primary)

                            Button {
                                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                thumbnailErrorMessage = nil
                                showThumbnailSourceDialog = true
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: "photo.badge.plus")
                                    Text(isUploadingThumbnail ? "Saving..." : "Edit Thumbnail")
                                        .fontWeight(.bold)
                                }
                                .font(.system(size: 13, design: .rounded))
                                .foregroundStyle(primaryColor)
                                .padding(.vertical, 6)
                                .padding(.horizontal, 12)
                                .background(primaryColor.opacity(0.1))
                                .clipShape(Capsule())
                            }
                            .disabled(isUploadingThumbnail || currentLandmark.isModerationLocked)
                        }
                        Spacer(minLength: 0)
                    }

                    if let thumbnailErrorMessage {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundColor(.orange)
                            Text(thumbnailErrorMessage)
                                .font(.footnote.bold())
                                .foregroundColor(.secondary)
                        }
                    }

                    Text(displayDescription)
                        .font(.system(size: 16, weight: .medium))
                        .foregroundColor(.secondary)

                    HStack(spacing: 10) {
                        Button {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                            draftDisplayName = displayedName
                            displayNameErrorMessage = nil
                            isEditingDisplayName = true
                        } label: {
                            HStack {
                                Image(systemName: "textformat")
                                Text("Edit Name")
                                    .fontWeight(.bold)
                            }
                            .font(.system(size: 14, design: .rounded))
                            .foregroundStyle(primaryColor)
                            .padding(.vertical, 8)
                            .padding(.horizontal, 16)
                            .background(primaryColor.opacity(0.1))
                            .clipShape(Capsule())
                        }

                        Button {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                            draftShortDescription = displayedShortDescription
                            saveErrorMessage = nil
                            isEditingDescription = true
                        } label: {
                            HStack {
                                Image(systemName: "square.and.pencil")
                                Text("Edit Description")
                                    .fontWeight(.bold)
                            }
                            .font(.system(size: 14, design: .rounded))
                            .foregroundStyle(primaryColor)
                            .padding(.vertical, 8)
                            .padding(.horizontal, 16)
                            .background(primaryColor.opacity(0.1))
                            .clipShape(Capsule())
                        }
                    }
                    .disabled(currentLandmark.isModerationLocked)
                    .opacity(currentLandmark.isModerationLocked ? 0.5 : 1.0)
                    .padding(.top, 4)

                    Divider()
                        .padding(.vertical, 4)

                    VStack(alignment: .leading, spacing: 8) {
                        HStack(alignment: .top, spacing: 10) {
                            Image(systemName: "link")
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundStyle(primaryColor)
                                .frame(width: 22)

                            VStack(alignment: .leading, spacing: 4) {
                                Text("Website")
                                    .font(.system(size: 13, weight: .bold, design: .rounded))
                                    .foregroundStyle(.secondary)
                                    .textCase(.uppercase)

                                if displayedWebsiteUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    Text("No website added yet.")
                                        .font(.system(size: 14, weight: .medium))
                                        .foregroundStyle(.secondary)
                                } else {
                                    Text(displayedWebsiteUrl)
                                        .font(.system(size: 14, weight: .semibold))
                                        .foregroundStyle(.primary)
                                        .lineLimit(2)
                                }
                            }

                            Spacer()
                        }

                        Button {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                            draftWebsiteUrl = displayedWebsiteUrl
                            websiteUrlErrorMessage = nil
                            isEditingWebsiteUrl = true
                        } label: {
                            HStack {
                                Image(systemName: "link.badge.plus")
                                Text(displayedWebsiteUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Add Website" : "Edit Website")
                                    .fontWeight(.bold)
                            }
                            .font(.system(size: 14, design: .rounded))
                            .foregroundStyle(primaryColor)
                            .padding(.vertical, 8)
                            .padding(.horizontal, 16)
                            .background(primaryColor.opacity(0.1))
                            .clipShape(Capsule())
                        }
                    }

                    if let websiteUrlErrorMessage {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundColor(.orange)

                            Text(websiteUrlErrorMessage)
                                .font(.footnote.bold())
                                .foregroundColor(.secondary)
                        }
                    }
                }
                .padding(20)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color(uiColor: .secondarySystemGroupedBackground))
                .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                .shadow(color: .black.opacity(0.03), radius: 10, x: 0, y: 4)
                .padding(.horizontal)

                // Training Dataset Card
                VStack(alignment: .leading, spacing: 8) {
                    sectionTitle("Training Dataset")

                    VStack(alignment: .leading, spacing: 12) {
                        let processed = displayedCleanFrameCount
                        let required = landmark.requiredFrames ?? 1500

                        HStack {
                            VStack(alignment: .leading, spacing: 4) {
                                Text("Total Labeled Frames")
                                    .font(.system(size: 13, weight: .bold, design: .rounded))
                                    .foregroundStyle(.secondary)
                                    .textCase(.uppercase)

                                Text("\(processed)")
                                    .font(.system(size: 32, weight: .heavy, design: .rounded))
                                    .foregroundStyle(processed >= required ? .green : (processed > 0 ? .orange : .red))
                            }

                            Spacer()

                            Image(systemName: "photo.on.rectangle.angled")
                                .font(.system(size: 32))
                                .foregroundStyle(primaryColor.opacity(0.2))
                        }

                        if processed < required {
                            Divider().padding(.vertical, 4)
                            Text("We recommend reaching \(required) frames for optimal AI detection accuracy. You can upload more media below.")
                                .font(.system(size: 13, weight: .medium))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(20)
                    .background(Color(uiColor: .secondarySystemGroupedBackground))
                    .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                    .shadow(color: .black.opacity(0.03), radius: 10, x: 0, y: 4)
                    .padding(.horizontal)
                }

                // MARK: - Management
                managementSection

                // MARK: - Promotions
                VStack(alignment: .leading, spacing: 8) {
                    sectionTitle("Promotions")

                    VStack(spacing: 0) {
                        Button {
                            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                            promotionEditorContext = .create
                        } label: {
                            HStack {
                                Image(systemName: "plus.circle.fill")
                                    .font(.system(size: 20))
                                    .foregroundStyle(primaryColor)

                                Text("Add Promotion")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(primaryColor)

                                Spacer()
                            }
                            .padding(16)
                        }
                        .buttonStyle(.plain)

                        if isLoadingPromotions {
                            Divider()

                            HStack(spacing: 10) {
                                ProgressView()
                                    .tint(primaryColor)

                                Text("Loading promotions...")
                                    .font(.system(size: 14, weight: .medium))
                                    .foregroundColor(.secondary)

                                Spacer()
                            }
                            .padding(16)
                        } else if promotions.isEmpty {
                            Divider()

                            HStack {
                                Text("No promotions have been added for this landmark yet.")
                                    .font(.system(size: 14, weight: .medium))
                                    .foregroundColor(.secondary)

                                Spacer()
                            }
                            .padding(16)
                        } else {
                            ForEach(promotions) { promotion in
                                Divider()
                                promotionRow(promotion)
                                    .padding(16)
                            }
                        }
                    }
                    .background(Color(uiColor: .secondarySystemGroupedBackground))
                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                    .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                    .padding(.horizontal)

                    Text(
                        displayedPromotionEnabled
                            ? "Promotions can be shown for this landmark when enabled and within their date range."
                            : "Promotions are currently disabled for this landmark. You can still create and edit records here."
                    )
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 20)

                    if let promotionErrorMessage {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundStyle(.orange)

                            Text(promotionErrorMessage)
                                .font(.footnote.bold())
                                .foregroundStyle(.secondary)
                        }
                        .padding(.horizontal, 20)
                    }
                }

                // MARK: - Location
                VStack(alignment: .leading, spacing: 8) {
                    sectionTitle("Location")

                    LandmarkLocationPreviewCard(
                        latitude: displayedLatitude,
                        longitude: displayedLongitude,
                        title: "Landmark Pin",
                        subtitle: "Tap to adjust the exact storefront or relocate this landmark.",
                        buttonTitle: "Move Pin",
                        badgeText: (displayedIsActive && !displayedIsVisibleOnMap) ? "Pin Hidden" : nil,
                        badgeColor: .orange,
                        isDisabled: isSavingLocation
                    ) {
                        locationErrorMessage = nil
                        isEditingLocation = true
                    }
                    .padding(.horizontal)
                }

                // MARK: - Legacy Promotion
                if let legacyPromotion = landmark.promotion?.trimmingCharacters(in: .whitespacesAndNewlines), !legacyPromotion.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        sectionTitle("Legacy Promotion")

                        Text(legacyPromotion)
                            .font(.system(size: 15, weight: .medium))
                            .foregroundStyle(.primary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(20)
                            .background(Color(uiColor: .secondarySystemGroupedBackground))
                            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                            .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                            .padding(.horizontal)
                    }
                }

                // MARK: - Media Uploads
                VStack(alignment: .leading, spacing: 8) {
                    sectionTitle("Media Uploads")

                    VStack(spacing: 16) {
                        BusinessMediaHistoryNavigationRow(
                            landmarkId: landmark.landmarkId,
                            landmarkLabel: displayedName
                        )

                        Divider()

                        positiveCameraButton
                        positiveRecordedVideoControls
                        positivePickerButton
                        positiveSelectionControls

                        Divider()

                        negativeCameraButton
                        negativeRecordedVideoControls
                        negativePickerButton
                        negativeSelectionControls

                        uploadStatusArea
                    }
                    .padding(20)
                    .background(Color(uiColor: .secondarySystemGroupedBackground))
                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                    .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                    .padding(.horizontal)

                    Text("Record new video with the camera or choose existing photos and videos from your library. Gallery videos must be \(Int(maxPositiveVideoDuration)) seconds or shorter (\(Int(maxNegativeVideoDuration))s for negative examples).")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 20)
                }

                // MARK: - Danger Zone
                VStack(alignment: .leading, spacing: 8) {
                    sectionTitle("Danger Zone")

                    Button {
                        UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
                        deleteConfirmationText = ""
                        deleteErrorMessage = nil
                        isShowingDeleteLandmarkSheet = true
                    } label: {
                        HStack {
                            Image(systemName: "trash.fill")
                                .font(.system(size: 18))
                                .foregroundStyle(.red)

                            Text("Delete Landmark")
                                .font(.system(size: 16, weight: .bold))
                                .foregroundStyle(.red)

                            Spacer()
                        }
                        .padding(16)
                        .background(Color.red.opacity(0.1))
                        .clipShape(
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                        )
                    }
                    .buttonStyle(.plain)
                    .padding(.horizontal)
                    .disabled(isDeletingLandmark)

                    Text(
                        "Deleting a landmark removes it from your account and starts backend cleanup for cluster mappings, dataset files, and promotions. This cannot be undone."
                    )
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 20)
                }

                // MARK: - Identifiers
                VStack(alignment: .leading, spacing: 8) {
                    sectionTitle("Identifiers")

                    VStack(spacing: 12) {
                        detailRow(
                            title: "Landmark ID",
                            value: landmark.landmarkId
                        )

                        if let ownerUserId = landmark.ownerUserId,
                           !ownerUserId.isEmpty {
                            Divider()
                            detailRow(
                                title: "Owner User ID",
                                value: ownerUserId
                            )
                        }

                        if let userEmail = landmark.userEmail,
                           !userEmail.isEmpty {
                            Divider()
                            detailRow(
                                title: "Owner Email",
                                value: userEmail
                            )
                        }

                        if let updatedAt = landmark.updatedAt,
                           !updatedAt.isEmpty {
                            Divider()
                            detailRow(
                                title: "Updated At",
                                value: updatedAt
                            )
                        }
                    }
                    .padding(20)
                    .background(Color(uiColor: .secondarySystemGroupedBackground))
                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                    .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                    .padding(.horizontal)
                }

                Spacer(minLength: 40)
            }
            .padding(.top, 16)
        }
        .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
        .navigationTitle("Landmark Details")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    isShowingPopupPreview = true
                } label: {
                    Label("Preview Popup", systemImage: "eye")
                }
                .disabled(isSavingDisplayName || isSavingDescription || isSavingWebsiteUrl || isSavingLocation || isSavingManagement || isUploadingThumbnail || !savingPromotionIds.isEmpty)
            }
        }
        .sheet(isPresented: $isShowingPopupPreview) {
            BusinessLandmarkPopupPreview(landmark: currentLandmark)
        }
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $isEditingDisplayName) {
            editDisplayNameSheet
        }
        .sheet(isPresented: $isEditingDescription) {
            editDescriptionSheet
        }
        .sheet(isPresented: $isEditingWebsiteUrl) {
            editWebsiteUrlSheet
        }
        .confirmationDialog(
            "Update Landmark Thumbnail",
            isPresented: $showThumbnailSourceDialog,
            titleVisibility: .visible
        ) {
            Button("Take Photo") {
                showThumbnailCamera = true
            }
            Button("Choose from Library") {
                showThumbnailLibrary = true
            }
            Button("Cancel", role: .cancel) {}
        }
        .sheet(isPresented: $showThumbnailCamera) {
            PhotoPicker { image in
                Task { await uploadNewThumbnail(image: image) }
            }
        }
        .photosPicker(
            isPresented: $showThumbnailLibrary,
            selection: $selectedThumbnailItem,
            matching: .images,
            photoLibrary: .shared()
        )
        .onChange(of: selectedThumbnailItem) { _, newItem in
            guard let newItem else { return }
            selectedThumbnailItem = nil
            Task {
                if let data = try? await newItem.loadTransferable(type: Data.self),
                   let image = UIImage(data: data) {
                    await uploadNewThumbnail(image: image)
                } else {
                    await MainActor.run {
                        thumbnailErrorMessage = "Could not load the selected photo."
                    }
                }
            }
        }
        .sheet(isPresented: $isEditingLocation) {
            LandmarkLocationPickerSheet(
                initialLatitude: displayedLatitude,
                initialLongitude: displayedLongitude,
                userLatitude: locationManager.latitude,
                userLongitude: locationManager.longitude,
                mode: .editExisting(isTrained: currentLandmark.isAlreadyTrained),
                navigationTitle: "Edit Location",
                confirmButtonTitle: "Save New Location",
                isSaving: isSavingLocation,
                saveErrorMessage: locationErrorMessage
            ) { newLat, newLon, overrideVisibleOnMap in
                saveLocation(
                    latitude: newLat,
                    longitude: newLon,
                    overrideVisibleOnMap: overrideVisibleOnMap
                )
            }
        }
        .sheet(isPresented: $isShowingAppealSheet) {
            appealReviewSheet
        }
        .sheet(isPresented: $isShowingDeleteLandmarkSheet) {
            deleteLandmarkSheet
        }
        .sheet(item: $promotionEditorContext) { context in
            BusinessPromotionEditor(
                landmark: currentLandmark,
                context: context
            ) {
                Task {
                    await loadPromotions()
                }
            }
        }
        .fullScreenCover(isPresented: $showPositiveCamera) {
            PositiveVideoCameraView(
                isActive: true,
                isNavVisible: .constant(false),
                uiTargetDuration: Int(maxPositiveVideoDuration),
                minTotalTimeLimit: 1,
                maxTotalTimeLimit: Int(maxPositiveVideoDuration),
                completionButtonTitle: "Use Recorded Videos",
                onDone: { urls in
                    showPositiveCamera = false
                    pendingPositiveVideoURLs = urls
                    Task {
                        await uploadPendingPositiveRecording()
                    }
                },
                onCancel: {
                    showPositiveCamera = false
                }
            )
        }
        .fullScreenCover(isPresented: $showNegativeCamera) {
            NegativeVideoCameraView(
                uiTargetDuration: Int(maxNegativeVideoDuration),
                minTotalTimeLimit: 1,
                maxTotalTimeLimit: Int(maxNegativeVideoDuration)
            ) { video in
                showNegativeCamera = false
                pendingNegativeVideo = video
                Task {
                    await uploadPendingNegativeRecording()
                }
            }
        }
        .alert("Delete Promotion?", isPresented: deletePromotionAlertBinding) {
            Button("Cancel", role: .cancel) {
                promotionPendingDelete = nil
            }

            Button("Delete", role: .destructive) {
                if let promotion = promotionPendingDelete {
                    Task {
                        await deletePromotion(promotion)
                    }
                }
            }
        } message: {
            Text("This promotion will be permanently removed.")
        }
        .task {
            await loadPromotions()
        }
    }

    @ViewBuilder
    private var statusBanner: some View {
        let config = bannerConfig

        HStack(alignment: .top, spacing: 14) {
            Image(systemName: config.icon)
                .font(.system(size: 24))
                .foregroundColor(config.color)

            VStack(alignment: .leading, spacing: 4) {
                Text(config.title)
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .textCase(.uppercase)
                    .foregroundColor(config.color)

                Text(config.message)
                    .font(.system(size: 14, weight: .medium))
                    .foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(16)
        .background(config.color.opacity(0.15))
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .padding(.horizontal)
    }

    private var bannerConfig: (color: Color, icon: String, title: String, message: String) {
        let status = currentLandmark.status ?? ""
        let isProcessing = currentLandmark.isProcessing

        if status == "REJECTED" {
            let reason = currentLandmark.rejectionReason?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let msg = reason.isEmpty ? "This landmark was not approved. Review the details below to request a manual review or remove it." : reason
            return (.red, "xmark.octagon.fill", "Rejected", msg)
        } else if status == "APPEAL_PENDING" {
            let ticketSuffix: String
            if let ticketId = currentLandmark.appealTicketId?.trimmingCharacters(in: .whitespacesAndNewlines), !ticketId.isEmpty {
                ticketSuffix = " (Ref: \(ticketId))"
            } else {
                ticketSuffix = ""
            }
            return (.orange, "clock.badge.questionmark", "Under Manual Review", "Our team is reviewing your appeal\(ticketSuffix). Your landmark token remains on hold until a decision is made.")
        } else if container.isLandmarkProcessingNewData(currentLandmark) {
            return (.cyan, "arrow.triangle.2.circlepath.circle.fill", "Processing New Data", "We are uploading and analyzing your new media to calculate your updated frame count.")
        } else if status == "NEEDS_MORE_MEDIA" {
            return (.red, "exclamationmark.triangle.fill", currentLandmark.displayStatus, "Not enough video data to train. Please record more media below.")
        } else if isProcessing || ["PREPARING_DATA", "PENDING_TRAINING", "TRAINING_MODEL", "OPTIMIZING_MODEL"].contains(status) {
            let bannerColor: Color
            switch status {
            case "PREPARING_DATA": bannerColor = .orange
            case "PENDING_TRAINING": bannerColor = .purple
            case "TRAINING_MODEL": bannerColor = .yellow
            case "OPTIMIZING_MODEL": bannerColor = .blue
            default: bannerColor = .orange
            }
            return (bannerColor, "hourglass.circle.fill", currentLandmark.displayStatus, "Your landmark is currently in progress of being trained. Training is done overnight starting at 7 PM EST.")
        } else if displayedIsActive {
            return (.green, "checkmark.shield.fill", "ACTIVE", "Your landmark is trained and able to be detected by users.")
        } else {
            return (.secondary, "pause.circle.fill", "INACTIVE", "This landmark is currently disabled and cannot be detected.")
        }
    }

    @ViewBuilder
    private var moderationActionCard: some View {
        let reviewCompleted = currentLandmark.isRejected && currentLandmark.hasExhaustedAppeal
        let wasRefunded = currentLandmark.tokenHoldStatus?.uppercased() == "REFUNDED"

        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Image(systemName: currentLandmark.isAppealPending ? "checkmark.seal.fill" : (reviewCompleted ? "lock.shield.fill" : "info.circle.fill"))
                    .foregroundStyle(currentLandmark.isAppealPending ? .orange : .red)
                Text(currentLandmark.isAppealPending ? "Manual Review Submitted" : (reviewCompleted ? "Manual Review Completed" : "What Happens Next"))
                    .font(.system(size: 15, weight: .bold, design: .rounded))
            }

            if reviewCompleted {
                Text(
                    (wasRefunded ? "Your landmark token has been refunded. " : "")
                    + "Only one manual review is allowed per landmark. If you still need assistance, email looksee.support@informationoutpost.com or open Help & Support in Settings."
                )
                .font(.system(size: 14, weight: .medium))
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            } else {
                Text("Your landmark token is on hold while this is unresolved. If you request a manual review and our team approves it, training will resume automatically at no extra cost.")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if let appealMessage = currentLandmark.appealMessage, !appealMessage.isEmpty, currentLandmark.isAppealPending {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Your Note:")
                        .font(.caption.bold())
                        .foregroundStyle(.secondary)
                    Text(appealMessage)
                        .font(.footnote)
                        .foregroundStyle(.primary)
                }
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color(uiColor: .tertiarySystemGroupedBackground))
                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
            }

            if let appealSuccessMessage {
                Text(appealSuccessMessage)
                    .font(.footnote.bold())
                    .foregroundStyle(.green)
            }

            if currentLandmark.isRejected {
                HStack(spacing: 12) {
                    if reviewCompleted {
                        if let mailURL = URL(string: "mailto:looksee.support@informationoutpost.com?subject=Landmark%20Review%20Follow-Up%20(\(currentLandmark.landmarkId))") {
                            Link(destination: mailURL) {
                                HStack(spacing: 6) {
                                    Image(systemName: "envelope.fill")
                                    Text("Email Support")
                                        .fontWeight(.bold)
                                }
                                .font(.system(size: 14, design: .rounded))
                                .foregroundStyle(.white)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 11)
                                .background(primaryColor)
                                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                            }
                        }
                    } else {
                        Button {
                            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                            appealErrorMessage = nil
                            appealDraftMessage = ""
                            isShowingAppealSheet = true
                        } label: {
                            HStack(spacing: 6) {
                                Image(systemName: "envelope.badge.shield.half.filled")
                                Text("Request Review")
                                    .fontWeight(.bold)
                            }
                            .font(.system(size: 14, design: .rounded))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 11)
                            .background(Color.orange)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        }
                    }

                    Button {
                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        deleteConfirmationText = ""
                        deleteErrorMessage = nil
                        isShowingDeleteLandmarkSheet = true
                    } label: {
                        Text("Remove")
                            .font(.system(size: 14, weight: .bold, design: .rounded))
                            .foregroundStyle(.red)
                            .padding(.vertical, 11)
                            .padding(.horizontal, 18)
                            .background(Color.red.opacity(0.12))
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                }
            }
        }
        .padding(16)
        .background(Color(uiColor: .secondarySystemGroupedBackground))
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .padding(.horizontal)
    }

    private var appealReviewSheet: some View {
        NavigationStack {
            Form {
                Section("Why It Was Rejected") {
                    Text(currentLandmark.rejectionReason ?? "Not approved by automated screening.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }

                Section(
                    header: Text("Tell Us Why This Should Be Approved"),
                    footer: Text("Include details like proof of ownership, what the storefront/sign shows, or why this is separate from nearby businesses. Your token stays on hold until reviewed.")
                ) {
                    TextEditor(text: $appealDraftMessage)
                        .frame(minHeight: 130)
                }

                if let appealErrorMessage {
                    Section {
                        Text(appealErrorMessage)
                            .font(.footnote.bold())
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("Request Manual Review")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        isShowingAppealSheet = false
                    }
                    .disabled(isSubmittingAppeal)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(isSubmittingAppeal ? "Sending..." : "Submit") {
                        Task { await submitAppeal() }
                    }
                    .disabled(isSubmittingAppeal || appealDraftMessage.trimmingCharacters(in: .whitespacesAndNewlines).count < 5)
                }
            }
        }
    }

    private func submitAppeal() async {
        let trimmed = appealDraftMessage.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 5 else {
            appealErrorMessage = "Please enter a brief explanation (at least 5 characters)."
            return
        }
        isSubmittingAppeal = true
        appealErrorMessage = nil
        do {
            let res = try await BusinessLandmarkService.shared.submitLandmarkAppeal(
                landmarkId: currentLandmark.landmarkId,
                message: trimmed
            )
            let updated = BusinessLandmark(
                landmarkId: currentLandmark.landmarkId,
                label: currentLandmark.label,
                displayName: currentLandmark.displayName,
                shortDescription: currentLandmark.shortDescription,
                websiteUrl: currentLandmark.websiteUrl,
                thumbnailUrl: currentLandmark.thumbnailUrl,
                latitude: currentLandmark.latitude,
                longitude: currentLandmark.longitude,
                promotion: currentLandmark.promotion,
                promotionEnabled: currentLandmark.promotionEnabled,
                isActive: false,
                isVisibleOnMap: false,
                isTrained: currentLandmark.isTrained,
                userEmail: currentLandmark.userEmail,
                ownerUserId: currentLandmark.ownerUserId,
                createdByUserId: currentLandmark.createdByUserId,
                createdAt: currentLandmark.createdAt,
                updatedAt: currentLandmark.updatedAt,
                ownershipUpdatedAt: currentLandmark.ownershipUpdatedAt,
                status: res.status ?? "APPEAL_PENDING",
                cleanFrameCount: currentLandmark.cleanFrameCount,
                requiredFrames: currentLandmark.requiredFrames,
                secondsNeeded: currentLandmark.secondsNeeded,
                rejectionReason: currentLandmark.rejectionReason,
                rejectionCategory: currentLandmark.rejectionCategory,
                rejectedAt: currentLandmark.rejectedAt,
                appealStatus: res.appealStatus ?? "PENDING",
                appealMessage: trimmed,
                appealTicketId: res.ticketId,
                appealSubmittedAt: Int(Date().timeIntervalSince1970),
                tokenHoldStatus: res.tokenHoldStatus ?? currentLandmark.tokenHoldStatus ?? "HELD"
            )
            currentLandmark = updated
            onLandmarkUpdated(updated)
            appealSuccessMessage = res.message ?? "Your manual review request has been submitted."
            isShowingAppealSheet = false
        } catch {
            appealErrorMessage = sanitizedErrorMessage(error) ?? "Could not submit your review request. Please try again."
        }
        isSubmittingAppeal = false
    }

    private var managementSection: some View {
        let isTrained = currentLandmark.isAlreadyTrained
        let effectiveActive = isTrained && displayedIsActive
        let mapIsVisible = effectiveActive && displayedIsVisibleOnMap

        let activeIconName: String = !isTrained ? "clock.fill" : (effectiveActive ? "checkmark.circle.fill" : "xmark.circle.fill")
        let activeTintColor: Color = !isTrained ? Color.secondary : (effectiveActive ? Color.green : Color.red)
        let activeSubtitle: String = !isTrained
            ? "Not trained yet · Available once active"
            : (effectiveActive ? "Active · Scannable in AR" : "Inactive · Paused on AR & Map")

        let mapIconName: String = mapIsVisible ? "map.fill" : "eye.slash.fill"
        let mapTintColor: Color = !isTrained ? Color.secondary : (mapIsVisible ? Color.green : Color.red)
        let mapSubtitle: String = !isTrained
            ? "Hidden from Map · Available once trained"
            : (mapIsVisible ? "Visible on Map" : "Hidden from Map")

        let promoTintColor: Color = displayedPromotionEnabled ? Color.orange : Color.secondary

        let activeBinding = Binding<Bool>(
            get: { effectiveActive },
            set: { newValue in
                guard isTrained else { return }
                displayedIsActive = newValue
                displayedIsVisibleOnMap = newValue
                scheduleManagementUpdate()
            }
        )

        let mapBinding = Binding<Bool>(
            get: { mapIsVisible },
            set: { newValue in
                guard effectiveActive else { return }
                displayedIsVisibleOnMap = newValue
                scheduleManagementUpdate()
            }
        )

        let promoBinding = Binding<Bool>(
            get: { displayedPromotionEnabled },
            set: { newValue in
                displayedPromotionEnabled = newValue
                scheduleManagementUpdate()
            }
        )

        return VStack(alignment: .leading, spacing: 8) {
            sectionTitle("Management")

            VStack(spacing: 0) {
                Toggle(isOn: activeBinding) {
                    HStack(spacing: 12) {
                        Image(systemName: activeIconName)
                            .font(.system(size: 20))
                            .foregroundStyle(activeTintColor)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Active Landmark")
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(.primary)
                            Text(activeSubtitle)
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(activeTintColor)
                        }
                    }
                }
                .toggleStyle(RedGreenToggleStyle())
                .disabled(!isTrained)
                .opacity(isTrained ? 1 : 0.5)
                .padding(16)

                Divider().padding(.leading, 50)

                Toggle(isOn: mapBinding) {
                    HStack(spacing: 12) {
                        Image(systemName: mapIconName)
                            .font(.system(size: 20))
                            .foregroundStyle(mapTintColor)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Map Visibility")
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(.primary)
                            Text(mapSubtitle)
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(mapTintColor)
                        }
                    }
                }
                .toggleStyle(RedGreenToggleStyle())
                .disabled(!effectiveActive)
                .opacity(effectiveActive ? 1 : 0.5)
                .padding(16)

                Divider().padding(.leading, 50)

                Toggle(isOn: promoBinding) {
                    Label(
                        displayedPromotionEnabled ? "Promotions Enabled" : "Promotions Disabled",
                        systemImage: displayedPromotionEnabled ? "tag.fill" : "tag"
                    )
                    .foregroundStyle(promoTintColor)
                    .font(.system(size: 16, weight: .semibold))
                }
                .padding(16)
            }
            .background(Color(uiColor: .secondarySystemGroupedBackground))
            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
            .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
            .padding(.horizontal)

            if let managementErrorMessage {
                Text(managementErrorMessage)
                    .font(.footnote.bold())
                    .foregroundColor(.red)
                    .padding(.horizontal, 20)
            }
        }
    }

    private func sectionTitle(_ title: String) -> some View {
        Text(title)
            .font(.system(size: 13, weight: .bold, design: .rounded))
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .padding(.horizontal, 20)
    }

    // MARK: - Promotions Methods
    private func promotionRow(_ promotion: BusinessPromotion) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(promotion.name.isEmpty ? "Untitled Promotion" : promotion.name)
                        .font(.system(size: 18, weight: .bold, design: .rounded))

                    if !promotion.description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(promotion.description)
                            .font(.system(size: 14, weight: .medium))
                            .foregroundColor(.secondary)
                    }

                    Text(promotionDateSummary(promotion))
                        .font(.system(size: 12, weight: .bold, design: .rounded))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(promotion.enabled ? Color.orange.opacity(0.15) : Color.gray.opacity(0.15))
                        .foregroundStyle(promotion.enabled ? .orange : .secondary)
                        .clipShape(Capsule())
                        .padding(.top, 4)
                }
                Spacer()
                Toggle("", isOn: Binding(
                    get: { promotion.enabled },
                    set: { newValue in Task { await updatePromotionEnabled(promotion, enabled: newValue) } }
                ))
                .labelsHidden()
                .tint(.orange)
                .disabled(savingPromotionIds.contains(promotion.id))
            }

            HStack(spacing: 12) {
                Button { promotionEditorContext = .edit(promotion) } label: {
                    Text("Edit").font(.system(size: 14, weight: .bold)).frame(maxWidth: .infinity).padding(.vertical, 10).background(Color(uiColor: .tertiarySystemFill)).clipShape(RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.plain)
                .disabled(savingPromotionIds.contains(promotion.id))

                Button { promotionPendingDelete = promotion } label: {
                    Text("Delete").font(.system(size: 14, weight: .bold)).foregroundStyle(.red).frame(maxWidth: .infinity).padding(.vertical, 10).background(Color.red.opacity(0.1)).clipShape(RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.plain)
                .disabled(savingPromotionIds.contains(promotion.id))
            }
        }
    }

    private var deletePromotionAlertBinding: Binding<Bool> {
        Binding(get: { promotionPendingDelete != nil }, set: { newValue in if !newValue { promotionPendingDelete = nil } })
    }

    private func loadPromotions() async {
        await MainActor.run {
            isLoadingPromotions = true
            promotionErrorMessage = nil
        }

        do {
            let response = try await promotionService.fetchPromotions(
                landmarkId: landmark.landmarkId
            )

            await MainActor.run {
                promotions = response.items
                isLoadingPromotions = false
                publishPromotionTitles()
            }
        } catch {
            await MainActor.run {
                promotionErrorMessage = sanitizedErrorMessage(error)
                isLoadingPromotions = false
            }
        }
    }

    private func publishPromotionTitles() {
        let titles = promotions
            .map { $0.name.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        onPromotionTitlesChanged(landmark.landmarkId, titles)
    }

    private func updatePromotionEnabled(_ promotion: BusinessPromotion, enabled: Bool) async {
        await MainActor.run {
            savingPromotionIds.insert(promotion.id)
            promotionErrorMessage = nil
            if let index = promotions.firstIndex(where: { $0.id == promotion.id }) { promotions[index] = promotions[index].copy(enabled: enabled) }
        }
        do {
            let updated = try await promotionService.updatePromotion(landmarkId: landmark.landmarkId, promotionId: promotion.id, name: nil, description: nil, imageUrl: nil, startDate: nil, endDate: nil, enabled: enabled)
            await MainActor.run {
                if let index = promotions.firstIndex(where: { $0.id == promotion.id }) { promotions[index] = updated }
                savingPromotionIds.remove(promotion.id)
            }
        } catch {
            await MainActor.run {
                if let index = promotions.firstIndex(where: { $0.id == promotion.id }) { promotions[index] = promotion }
                promotionErrorMessage = sanitizedErrorMessage(error)
                savingPromotionIds.remove(promotion.id)
            }
        }
    }

    private func deletePromotion(_ promotion: BusinessPromotion) async {
        await MainActor.run {
            savingPromotionIds.insert(promotion.id)
            promotionErrorMessage = nil
        }

        do {
            try await promotionService.deletePromotion(
                landmarkId: landmark.landmarkId,
                promotionId: promotion.id
            )

            await MainActor.run {
                promotions.removeAll { $0.id == promotion.id }
                promotionPendingDelete = nil
                savingPromotionIds.remove(promotion.id)
                publishPromotionTitles()
            }
        } catch {
            await MainActor.run {
                promotionErrorMessage = sanitizedErrorMessage(error)
                promotionPendingDelete = nil
                savingPromotionIds.remove(promotion.id)
            }
        }
    }

    private func promotionDateSummary(_ promotion: BusinessPromotion) -> String {
        let start = promotion.startDate.trimmingCharacters(in: .whitespacesAndNewlines)
        let end = promotion.endDate.trimmingCharacters(in: .whitespacesAndNewlines)
        if start.isEmpty && end.isEmpty { return promotion.enabled ? "Active" : "Inactive" }
        let dateText: String
        if !start.isEmpty && !end.isEmpty { dateText = "\(start) to \(end)" }
        else if !start.isEmpty { dateText = "Starts \(start)" }
        else { dateText = "Ends \(end)" }
        return promotion.enabled ? "Active • \(dateText)" : "Inactive • \(dateText)"
    }

    // MARK: - Camera Recording

    private var positiveCameraButton: some View {
        Button {
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            clearPendingPositiveRecording()
            uploadStatusMessage = nil
            showPositiveCamera = true
        } label: {
            uploadRow(
                title: "Record Positive Video",
                subtitle: pendingPositiveVideoURLs.isEmpty
                    ? "Record new views of this landmark with the camera."
                    : "A recording is ready to retry.",
                systemImage: "video.circle.fill",
                color: primaryColor
            )
        }
        .buttonStyle(.plain)
        .disabled(isUploadingMedia)
    }

    private var negativeCameraButton: some View {
        Button {
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            clearPendingNegativeRecording()
            uploadStatusMessage = nil
            showNegativeCamera = true
        } label: {
            uploadRow(
                title: "Record Negative Video",
                subtitle: pendingNegativeVideo == nil
                    ? "Record nearby objects without including the landmark."
                    : "A negative recording is ready to retry.",
                systemImage: "video.fill",
                color: .orange
            )
        }
        .buttonStyle(.plain)
        .disabled(isUploadingMedia)
    }

    @ViewBuilder
    private var positiveRecordedVideoControls: some View {
        if !pendingPositiveVideoURLs.isEmpty && !isUploadingMedia {
            recordedVideoRetryControls(
                retryTitle: "Retry Positive Upload",
                retryColor: primaryColor,
                retry: {
                    Task { await uploadPendingPositiveRecording() }
                },
                clear: clearPendingPositiveRecording
            )
        }
    }

    @ViewBuilder
    private var negativeRecordedVideoControls: some View {
        if pendingNegativeVideo != nil && !isUploadingMedia {
            recordedVideoRetryControls(
                retryTitle: "Retry Negative Upload",
                retryColor: .orange,
                retry: {
                    Task { await uploadPendingNegativeRecording() }
                },
                clear: clearPendingNegativeRecording
            )
        }
    }

    private func recordedVideoRetryControls(
        retryTitle: String,
        retryColor: Color,
        retry: @escaping () -> Void,
        clear: @escaping () -> Void
    ) -> some View {
        HStack(spacing: 10) {
            Button(action: retry) {
                Text(retryTitle)
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 11)
                    .background(retryColor)
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            }

            Button(role: .destructive, action: clear) {
                Text("Clear")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(.red)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 11)
                    .background(Color.red.opacity(0.1))
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
        }
    }

    // MARK: - Picker Buttons
    private var positivePickerButton: some View {
        Button {
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            showPositivePicker = true
        } label: {
            uploadRow(
                title: "Choose Positive Media",
                subtitle: selectedMediaSubtitle(count: selectedPositiveMediaItems.count, emptyText: "Select photos or videos of this landmark."),
                systemImage: "plus.circle.fill",
                color: primaryColor
            )
        }
        .buttonStyle(.plain)
        .disabled(isUploadingMedia)
        .photosPicker(isPresented: $showPositivePicker, selection: $selectedPositiveMediaItems, maxSelectionCount: maxSelectionCount, matching: .any(of: [.images, .videos]), photoLibrary: .shared())
    }

    private var negativePickerButton: some View {
        Button {
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            showNegativePicker = true
        } label: {
            uploadRow(
                title: "Choose Negative Examples",
                subtitle: selectedMediaSubtitle(count: selectedNegativeMediaItems.count, emptyText: "Select nearby objects that are not this landmark."),
                systemImage: "minus.circle.fill",
                color: .orange
            )
        }
        .buttonStyle(.plain)
        .disabled(isUploadingMedia)
        .photosPicker(isPresented: $showNegativePicker, selection: $selectedNegativeMediaItems, maxSelectionCount: maxSelectionCount, matching: .any(of: [.images, .videos]), photoLibrary: .shared())
    }

    private var positiveSelectionControls: some View {
        Group {
            if !selectedPositiveMediaItems.isEmpty {
                VStack(alignment: .leading, spacing: 12) {
                    Text("\(selectedPositiveMediaItems.count) positive item\(selectedPositiveMediaItems.count == 1 ? "" : "s") selected").font(.system(size: 13, weight: .bold)).foregroundColor(.secondary)
                    HStack {
                        Button {
                            UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
                            Task { await uploadSelectedMediaItems(items: selectedPositiveMediaItems, datasetRole: .positive) }
                        } label: {
                            Text("Submit").font(.system(size: 15, weight: .bold)).foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 12).background(primaryColor).clipShape(RoundedRectangle(cornerRadius: 12))
                        }.disabled(isUploadingMedia)

                        Button(role: .destructive) {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                            selectedPositiveMediaItems.removeAll()
                        } label: {
                            Text("Clear").font(.system(size: 15, weight: .bold)).foregroundStyle(.red).frame(maxWidth: .infinity).padding(.vertical, 12).background(Color.red.opacity(0.1)).clipShape(RoundedRectangle(cornerRadius: 12))
                        }.disabled(isUploadingMedia)
                    }
                }
                .padding(.top, 8)
            }
        }
    }

    private var negativeSelectionControls: some View {
        Group {
            if !selectedNegativeMediaItems.isEmpty {
                VStack(alignment: .leading, spacing: 12) {
                    Text("\(selectedNegativeMediaItems.count) negative item\(selectedNegativeMediaItems.count == 1 ? "" : "s") selected").font(.system(size: 13, weight: .bold)).foregroundColor(.secondary)
                    HStack {
                        Button {
                            UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
                            Task { await uploadSelectedMediaItems(items: selectedNegativeMediaItems, datasetRole: .hardNegative) }
                        } label: {
                            Text("Submit").font(.system(size: 15, weight: .bold)).foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 12).background(.orange).clipShape(RoundedRectangle(cornerRadius: 12))
                        }.disabled(isUploadingMedia)

                        Button(role: .destructive) {
                            UIImpactFeedbackGenerator(style: .light).impactOccurred()
                            selectedNegativeMediaItems.removeAll()
                        } label: {
                            Text("Clear").font(.system(size: 15, weight: .bold)).foregroundStyle(.red).frame(maxWidth: .infinity).padding(.vertical, 12).background(Color.red.opacity(0.1)).clipShape(RoundedRectangle(cornerRadius: 12))
                        }.disabled(isUploadingMedia)
                    }
                }
                .padding(.top, 8)
            }
        }
    }

    private var uploadStatusArea: some View {
        Group {
            if isUploadingMedia {
                HStack(spacing: 12) {
                    ProgressView().tint(primaryColor)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(uploadingText).font(.system(size: 14, weight: .bold)).foregroundColor(.primary)
                        if let uploadProgressText { Text(uploadProgressText).font(.system(size: 12, weight: .medium)).foregroundColor(.secondary) }
                    }
                }
                .padding(.top, 8)
            }

            if let uploadStatusMessage {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "checkmark.circle.fill").foregroundColor(.green)
                    Text(uploadStatusMessage).font(.system(size: 13, weight: .bold)).foregroundColor(.green)
                }.padding(.top, 8)
            }

            if let uploadErrorMessage {
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundColor(.orange)
                    Text(uploadErrorMessage).textSelection(.enabled).fixedSize(horizontal: false, vertical: true).font(.system(size: 13, weight: .bold)).foregroundColor(.orange)
                }.padding(.top, 8)
            }
        }
    }

    private var displayDescription: String {
        let cleaned = displayedShortDescription.trimmingCharacters(in: .whitespacesAndNewlines)
        return cleaned.isEmpty ? "No description available." : cleaned
    }

    // MARK: - Location Editing

    private func saveLocation(
        latitude: Double,
        longitude: Double,
        overrideVisibleOnMap: Bool?
    ) {
        guard !isSavingLocation else { return }
        isSavingLocation = true
        locationErrorMessage = nil

        Task {
            do {
                let updatedLandmark = try await service.updateLocation(
                    landmarkId: landmark.landmarkId,
                    latitude: latitude,
                    longitude: longitude,
                    isVisibleOnMap: overrideVisibleOnMap
                )

                await MainActor.run {
                    currentLandmark = updatedLandmark
                    displayedLatitude = updatedLandmark.latitude ?? latitude
                    displayedLongitude = updatedLandmark.longitude ?? longitude
                    if let updatedVisible = updatedLandmark.isVisibleOnMap {
                        displayedIsVisibleOnMap = updatedVisible
                    } else if let overrideVisibleOnMap {
                        displayedIsVisibleOnMap = overrideVisibleOnMap
                    }

                    VariableContainer.shared.setCoordinates(
                        landmarkId: landmark.landmarkId,
                        latitude: displayedLatitude ?? latitude,
                        longitude: displayedLongitude ?? longitude
                    )

                    if overrideVisibleOnMap != nil {
                        VariableContainer.shared.setLandmarkState(
                            landmarkId: landmark.landmarkId,
                            isActive: displayedIsActive,
                            isVisibleOnMap: displayedIsActive && displayedIsVisibleOnMap,
                            markLocallyModified: false
                        )
                        NotificationCenter.default.post(name: Notification.Name("RefreshBusinessLandmarks"), object: nil)
                    }

                    onLandmarkUpdated(updatedLandmark)
                    isSavingLocation = false
                    isEditingLocation = false
                }
            } catch {
                await MainActor.run {
                    locationErrorMessage = sanitizedErrorMessage(error) ?? "Could not update location. Please try again."
                    isSavingLocation = false
                }
            }
        }
    }

    // MARK: - Display Name Editing

    private var editDisplayNameSheet: some View {
        let trimmedDraft = draftDisplayName
            .split(whereSeparator: { $0.isWhitespace })
            .joined(separator: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let isTooLong = trimmedDraft.count > maxDisplayNameLength

        return NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack {
                        Text("Landmark Name")
                            .font(.system(size: 13, weight: .bold, design: .rounded))
                            .foregroundStyle(.secondary)
                            .textCase(.uppercase)

                        Spacer()

                        Text("\(trimmedDraft.count)/\(maxDisplayNameLength)")
                            .font(.system(size: 12, weight: .bold, design: .rounded))
                            .foregroundStyle(isTooLong ? .red : .secondary)
                    }
                    .padding(.horizontal, 20)

                    TextField("Enter landmark name", text: $draftDisplayName)
                        .font(.system(size: 16, weight: .medium))
                        .focused($IsKeyboard)
                        .padding(16)
                        .background(Color(uiColor: .secondarySystemGroupedBackground))
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .padding(.horizontal)
                        .disabled(isSavingDisplayName)

                    Text("This updates how the landmark's name appears across LookSee without affecting its AI training data.")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 20)

                    if let displayNameErrorMessage {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundColor(.orange)
                            Text(displayNameErrorMessage)
                                .font(.footnote.bold())
                                .foregroundColor(.secondary)
                        }
                        .padding(.horizontal, 20)
                    }
                }
                .padding(.top, 24)
            }
            .contentShape(Rectangle())
            .onTapGesture {
                IsKeyboard = false
            }
            .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
            .navigationTitle("Edit Name")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { isEditingDisplayName = false }
                        .disabled(isSavingDisplayName)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button { saveDisplayName() } label: {
                        if isSavingDisplayName { ProgressView() }
                        else { Text("Save").fontWeight(.bold) }
                    }
                    .disabled(isSavingDisplayName || trimmedDraft.isEmpty || isTooLong)
                }
            }
        }
    }

    private func saveDisplayName() {
        guard !isSavingDisplayName else { return }
        let cleanedName = draftDisplayName
            .split(whereSeparator: { $0.isWhitespace })
            .joined(separator: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)

        guard !cleanedName.isEmpty else {
            displayNameErrorMessage = "Landmark name cannot be empty."
            return
        }
        guard cleanedName.count <= maxDisplayNameLength else {
            displayNameErrorMessage = "Landmark name cannot exceed \(maxDisplayNameLength) characters."
            return
        }

        isSavingDisplayName = true
        displayNameErrorMessage = nil

        Task {
            do {
                let updatedLandmark = try await service.updateDisplayName(
                    landmarkId: landmark.landmarkId,
                    displayName: cleanedName
                )
                await MainActor.run {
                    currentLandmark = updatedLandmark
                    displayedName = updatedLandmark.effectiveDisplayName
                    draftDisplayName = displayedName
                    if let frames = updatedLandmark.cleanFrameCount {
                        displayedCleanFrameCount = frames
                    }
                    onLandmarkUpdated(updatedLandmark)
                    isSavingDisplayName = false
                    isEditingDisplayName = false
                }
            } catch {
                await MainActor.run {
                    displayNameErrorMessage = sanitizedErrorMessage(error)
                    isSavingDisplayName = false
                }
            }
        }
    }

    // MARK: - Description Editing

    private var editDescriptionSheet: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("Short Description")
                        .font(.system(size: 13, weight: .bold, design: .rounded))
                        .foregroundStyle(.secondary)
                        .textCase(.uppercase)
                        .padding(.horizontal, 20)

                    TextEditor(text: $draftShortDescription)
                        .font(.system(size: 16, weight: .medium))
                        .frame(minHeight: 160)
                        .padding(16)
                        .background(Color(uiColor: .secondarySystemGroupedBackground))
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .padding(.horizontal)
                        .disabled(isSavingDescription)

                    Text("This description is shown to users when LookSee identifies this landmark.")
                        .font(.system(size: 13, weight: .medium)).foregroundStyle(.secondary).padding(.horizontal, 20)

                    if let saveErrorMessage {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill").foregroundColor(.orange)
                            Text(saveErrorMessage).font(.footnote).foregroundColor(.secondary)
                        }.padding(.horizontal, 20)
                    }
                }
                .padding(.top, 24)
            }
            .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
            .navigationTitle("Edit Description")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { isEditingDescription = false }.disabled(isSavingDescription)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button { saveDescription() } label: {
                        if isSavingDescription { ProgressView() } else { Text("Save").fontWeight(.bold) }
                    }.disabled(isSavingDescription || draftShortDescription.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
    }

    private func saveDescription() {
        guard !isSavingDescription else { return }
        let cleanedDescription = draftShortDescription.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanedDescription.isEmpty else { saveErrorMessage = "Short description cannot be empty."; return }
        isSavingDescription = true; saveErrorMessage = nil
        Task {
            do {
                let updatedLandmark = try await service.updateShortDescription(landmarkId: landmark.landmarkId, shortDescription: cleanedDescription)
                await MainActor.run {
                    currentLandmark = updatedLandmark
                    displayedShortDescription = updatedLandmark.shortDescription ?? cleanedDescription
                    draftShortDescription = displayedShortDescription
                    if let frames = updatedLandmark.cleanFrameCount {
                        displayedCleanFrameCount = frames
                    }
                    onLandmarkUpdated(updatedLandmark)
                    isSavingDescription = false
                    isEditingDescription = false
                }
            } catch {
                await MainActor.run { saveErrorMessage = sanitizedErrorMessage(error); isSavingDescription = false }
            }
        }
    }

    // MARK: - Website Editing

    private var editWebsiteUrlSheet: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("Website URL")
                        .font(.system(size: 13, weight: .bold, design: .rounded))
                        .foregroundStyle(.secondary)
                        .textCase(.uppercase)
                        .padding(.horizontal, 20)

                    TextField("example.com", text: $draftWebsiteUrl)
                        .font(.system(size: 16, weight: .medium))
                        .focused($IsKeyboard)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled(true)
                        .padding(16)
                        .background(Color(uiColor: .secondarySystemGroupedBackground))
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .padding(.horizontal)
                        .disabled(isSavingWebsiteUrl)

                    Text("Users will be able to open this website from the landmark popup. You can enter example.com or a full https:// URL. Leave it blank to clear the website.")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 20)

                    if let websiteUrlErrorMessage {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill")
                                .foregroundColor(.orange)
                            Text(websiteUrlErrorMessage)
                                .font(.footnote.bold())
                                .foregroundColor(.secondary)
                        }
                        .padding(.horizontal, 20)
                    }
                }
                .padding(.top, 24)
            }
            .contentShape(Rectangle())
            .onTapGesture {
                IsKeyboard = false
            }
            .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
            .navigationTitle("Edit Website")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { isEditingWebsiteUrl = false }
                        .disabled(isSavingWebsiteUrl)
                }

                ToolbarItem(placement: .confirmationAction) {
                    Button { saveWebsiteUrl() } label: {
                        if isSavingWebsiteUrl { ProgressView() }
                        else { Text("Save").fontWeight(.bold) }
                    }
                    .disabled(isSavingWebsiteUrl)
                }
            }
        }
    }

    private func saveWebsiteUrl() {
        guard !isSavingWebsiteUrl else { return }

        let cleanedWebsiteUrl = draftWebsiteUrl.trimmingCharacters(in: .whitespacesAndNewlines)

        isSavingWebsiteUrl = true
        websiteUrlErrorMessage = nil

        Task {
            do {
                let updatedLandmark = try await service.updateWebsiteUrl(
                    landmarkId: landmark.landmarkId,
                    websiteUrl: cleanedWebsiteUrl
                )

                await MainActor.run {
                    currentLandmark = updatedLandmark
                    displayedWebsiteUrl = updatedLandmark.websiteUrl?
                        .trimmingCharacters(in: .whitespacesAndNewlines) ?? cleanedWebsiteUrl

                    draftWebsiteUrl = displayedWebsiteUrl
                    if let frames = updatedLandmark.cleanFrameCount {
                        displayedCleanFrameCount = frames
                    }
                    onLandmarkUpdated(updatedLandmark)
                    isSavingWebsiteUrl = false
                    isEditingWebsiteUrl = false
                }
            } catch {
                await MainActor.run {
                    websiteUrlErrorMessage = sanitizedErrorMessage(error)
                    isSavingWebsiteUrl = false
                }
            }
        }
    }

    // MARK: - Thumbnail Editing

    private var resolvedThumbnailURL: URL? {
        let cleaned = displayedThumbnailUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { return nil }
        let cdnString = cleaned
            .replacingOccurrences(of: "looksee-app-uploads.s3.us-east-1.amazonaws.com", with: "d1fjsmhmay9z6x.cloudfront.net")
            .replacingOccurrences(of: "looksee-app-uploads.s3.amazonaws.com", with: "d1fjsmhmay9z6x.cloudfront.net")
        return URL(string: cdnString)
    }

    private func makeThumbnailJPEGData(from image: UIImage) -> Data? {
        let maxSide: CGFloat = 720
        let size = image.size
        let longest = max(size.width, size.height)
        guard longest > 0 else { return nil }
        if longest <= maxSide {
            return image.jpegData(compressionQuality: 0.78)
        }
        let scale = maxSide / longest
        let targetSize = CGSize(width: size.width * scale, height: size.height * scale)
        let renderer = UIGraphicsImageRenderer(size: targetSize)
        let resized = renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: targetSize))
        }
        return resized.jpegData(compressionQuality: 0.78)
    }

    private func uploadNewThumbnail(image: UIImage) async {
        guard !isUploadingThumbnail else { return }
        guard let jpegData = makeThumbnailJPEGData(from: image) else {
            await MainActor.run {
                thumbnailErrorMessage = "Could not prepare the selected image."
            }
            return
        }

        await MainActor.run {
            isUploadingThumbnail = true
            thumbnailErrorMessage = nil
        }

        do {
            let updatedLandmark = try await service.uploadLandmarkThumbnail(
                landmarkId: landmark.landmarkId,
                imageData: jpegData
            )
            await MainActor.run {
                currentLandmark = updatedLandmark
                displayedThumbnailUrl = updatedLandmark.thumbnailUrl?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                onLandmarkUpdated(updatedLandmark)
                NotificationCenter.default.post(name: Notification.Name("RefreshBusinessLandmarks"), object: nil)
                isUploadingThumbnail = false
            }
        } catch {
            await MainActor.run {
                thumbnailErrorMessage = sanitizedErrorMessage(error) ?? "Could not update thumbnail. Please try again."
                isUploadingThumbnail = false
            }
        }
    }

    private func scheduleManagementUpdate() {
        let effectiveVisibleOnMap = displayedIsActive && displayedIsVisibleOnMap
        VariableContainer.shared.setLandmarkState(
            landmarkId: landmark.landmarkId,
            isActive: displayedIsActive,
            isVisibleOnMap: effectiveVisibleOnMap
        )

        managementUpdateTask?.cancel()
        managementErrorMessage = nil

        let targetActive = displayedIsActive
        let targetVisibleOnMap = effectiveVisibleOnMap
        let targetPromo = displayedPromotionEnabled

        managementUpdateTask = Task {
            do {
                try await Task.sleep(nanoseconds: 600_000_000)
            } catch {
                return
            }
            await performManagementUpdate(
                targetActive: targetActive,
                targetVisibleOnMap: targetVisibleOnMap,
                targetPromo: targetPromo
            )
        }
    }

    @MainActor
    private func performManagementUpdate(
        targetActive: Bool,
        targetVisibleOnMap: Bool,
        targetPromo: Bool
    ) async {
        isSavingManagement = true

        do {
            let updatedLandmark = try await service.updateLandmarkSettings(
                landmarkId: landmark.landmarkId,
                isActive: targetActive,
                isVisibleOnMap: targetVisibleOnMap,
                promotionEnabled: targetPromo
            )
            currentLandmark = updatedLandmark
            displayedIsActive = updatedLandmark.isActive ?? targetActive
            displayedIsVisibleOnMap = displayedIsActive && (updatedLandmark.isVisibleOnMap ?? targetVisibleOnMap)
            displayedPromotionEnabled = updatedLandmark.promotionEnabled ?? targetPromo
            if let frames = updatedLandmark.cleanFrameCount {
                displayedCleanFrameCount = frames
            }
            VariableContainer.shared.setLandmarkState(
                landmarkId: landmark.landmarkId,
                isActive: displayedIsActive,
                isVisibleOnMap: displayedIsVisibleOnMap,
                markLocallyModified: false
            )
            onLandmarkUpdated(updatedLandmark)
            NotificationCenter.default.post(name: Notification.Name("RefreshBusinessLandmarks"), object: nil)
            isSavingManagement = false
        } catch {
            managementErrorMessage = sanitizedErrorMessage(error)
            isSavingManagement = false
        }
    }

    private var uploadingText: String {
        if let activeUploadRole { return "Uploading \(activeUploadRole.displayName.lowercased())...." }
        return "Uploading media..."
    }

    // MARK: - Recorded Camera Uploads

    private func uploadPendingPositiveRecording() async {
        guard !isUploadingMedia else { return }
        guard !pendingPositiveVideoURLs.isEmpty else { return }

        await MainActor.run {
            VariableContainer.shared.markLandmarkProcessingNewData(
                landmarkId: landmark.landmarkId,
                baselineFrameCount: displayedCleanFrameCount,
                baselineSecondsNeeded: landmark.secondsNeeded
            )
        }

        await beginRecordedVideoUpload(
            datasetRole: .positive,
            progressText: "Preparing recorded video..."
        )

        var mergedTemporaryURL: URL? = nil

        do {
            let uploadURL: URL
            if pendingPositiveVideoURLs.count > 1 {
                await MainActor.run {
                    uploadProgressText = "Combining \(pendingPositiveVideoURLs.count) clips..."
                }
                let stitched = try await VideoMerger.mergeAndValidate(
                    clipURLs: pendingPositiveVideoURLs,
                    minimumDuration: 1.0
                )
                mergedTemporaryURL = stitched
                uploadURL = stitched
            } else {
                uploadURL = pendingPositiveVideoURLs[0]
            }

            await MainActor.run {
                uploadProgressText = "Uploading positive recording..."
            }

            let mediaData = try await loadRecordedVideoData(from: uploadURL)
            let response = try await service.uploadBusinessMedia(
                landmarkId: landmark.landmarkId,
                datasetRole: .positive,
                mediaKind: .video,
                filename: makeRecordedVideoFilename(datasetRole: .positive),
                contentType: "video/quicktime",
                data: mediaData
            )

            deleteLocalFiles(pendingPositiveVideoURLs)
            if let mergedTemporaryURL {
                deleteLocalFiles([mergedTemporaryURL])
            }

            await MainActor.run {
                pendingPositiveVideoURLs.removeAll()
                NotificationCenter.default.post(name: Notification.Name("RefreshBusinessLandmarks"), object: nil)
                finishRecordedVideoUpload(
                    successMessage: "Positive recording uploaded successfully. Submission: \(response.submissionId)"
                )
            }
        } catch {
            if let mergedTemporaryURL {
                deleteLocalFiles([mergedTemporaryURL])
            }
            await MainActor.run {
                VariableContainer.shared.clearLandmarkProcessingNewData(landmarkId: landmark.landmarkId)
                failRecordedVideoUpload(error)
            }
        }
    }

    private func uploadPendingNegativeRecording() async {
        guard !isUploadingMedia else { return }
        guard let video = pendingNegativeVideo else { return }

        await beginRecordedVideoUpload(
            datasetRole: .hardNegative,
            progressText: "Preparing negative recording..."
        )

        do {
            let mediaData = try await loadRecordedVideoData(from: video.fileURL)

            await MainActor.run {
                uploadProgressText = "Uploading negative recording..."
            }

            let response = try await service.uploadBusinessMedia(
                landmarkId: landmark.landmarkId,
                datasetRole: .hardNegative,
                mediaKind: .video,
                filename: makeRecordedVideoFilename(datasetRole: .hardNegative),
                contentType: "video/quicktime",
                data: mediaData
            )

            video.deleteLocalFile()

            await MainActor.run {
                pendingNegativeVideo = nil
                finishRecordedVideoUpload(
                    successMessage: "Negative recording uploaded successfully. Submission: \(response.submissionId)"
                )
            }
        } catch {
            await MainActor.run {
                failRecordedVideoUpload(error)
            }
        }
    }

    private func beginRecordedVideoUpload(
        datasetRole: BusinessDatasetRole,
        progressText: String
    ) async {
        await MainActor.run {
            isUploadingMedia = true
            activeUploadRole = datasetRole
            uploadStatusMessage = nil
            uploadErrorMessage = nil
            uploadProgressText = progressText
        }
    }

    @MainActor
    private func finishRecordedVideoUpload(successMessage: String) {
        isUploadingMedia = false
        activeUploadRole = nil
        uploadProgressText = nil
        uploadErrorMessage = nil
        uploadStatusMessage = successMessage
    }

    @MainActor
    private func failRecordedVideoUpload(_ error: Error) {
        isUploadingMedia = false
        activeUploadRole = nil
        uploadProgressText = nil
        uploadStatusMessage = nil
        uploadErrorMessage = isDeletionBlockedUpload(error) ? deletionBlockedUploadMessage : sanitizedErrorMessage(error)
    }

    private var deletionBlockedUploadMessage: String {
        "Upload blocked: deletion has been requested for this landmark. Additional media cannot be uploaded."
    }

    private func isDeletionBlockedUpload(_ error: Error) -> Bool {
        if let failure = error as? LookSeeFailure { return failure.blocked }
        guard let serviceError = error as? BusinessLandmarkServiceError,
              case let .badStatus(statusCode, body) = serviceError,
              statusCode == 409,
              let data = body.data(using: .utf8),
              let payload = try? JSONDecoder().decode([String: String].self, from: data) else {
            return false
        }
        let reason = payload["error"] ?? payload["message"]
        return reason == "Landmark deletion has been requested. Uploads are blocked."
    }

    private func loadRecordedVideoData(from url: URL) async throws -> Data {
        try await Task.detached(priority: .userInitiated) {
            guard FileManager.default.fileExists(atPath: url.path) else {
                throw MediaSelectionError.couldNotLoadMedia
            }
            return try Data(contentsOf: url, options: .mappedIfSafe)
        }.value
    }

    private func makeRecordedVideoFilename(datasetRole: BusinessDatasetRole) -> String {
        let cleanedLabel = landmark.label
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: " ", with: "_")
            .replacingOccurrences(of: "/", with: "_")
        let labelComponent = cleanedLabel.isEmpty ? landmark.landmarkId : cleanedLabel
        return "\(labelComponent)_\(datasetRole.filenameComponent)_camera_\(UUID().uuidString).mov"
    }

    private func clearPendingPositiveRecording() {
        deleteLocalFiles(pendingPositiveVideoURLs)
        pendingPositiveVideoURLs.removeAll()
        uploadErrorMessage = nil
    }

    private func clearPendingNegativeRecording() {
        pendingNegativeVideo?.deleteLocalFile()
        pendingNegativeVideo = nil
        uploadErrorMessage = nil
    }

    private func deleteLocalFiles(_ urls: [URL]) {
        for url in Set(urls) where FileManager.default.fileExists(atPath: url.path) {
            try? FileManager.default.removeItem(at: url)
        }
    }

    private func uploadSelectedMediaItems(items: [PhotosPickerItem], datasetRole: BusinessDatasetRole) async {
        guard !isUploadingMedia else { return }
        guard !items.isEmpty else { return }
        await MainActor.run {
            isUploadingMedia = true; activeUploadRole = datasetRole; uploadStatusMessage = nil; uploadErrorMessage = nil
            uploadProgressText = "Preparing \(items.count) item\(items.count == 1 ? "" : "s")..."
            if datasetRole == .positive {
                VariableContainer.shared.markLandmarkProcessingNewData(
                    landmarkId: landmark.landmarkId,
                    baselineFrameCount: displayedCleanFrameCount,
                    baselineSecondsNeeded: landmark.secondsNeeded
                )
            }
        }

        var completedCount = 0
        var failures: [String] = []
        var failedCount = 0
        var overLimitVideoCount = 0
        var deletionBlocked = false
        var lastSubmissionId: String?

        for index in items.indices {
            let item = items[index]
            await MainActor.run { uploadProgressText = "Uploading item \(index + 1) of \(items.count)..." }
            do {
                guard let mediaData = try await item.loadTransferable(type: Data.self) else { throw MediaSelectionError.couldNotLoadMedia }
                let contentType = preferredContentType(for: item)
                let mediaKind = inferMediaKind(from: contentType)

                if mediaKind == .video {
                    await MainActor.run {
                        uploadProgressText = "Checking video \(index + 1) of \(items.count)..."
                    }
                    let maxDuration = datasetRole == .positive ? maxPositiveVideoDuration : maxNegativeVideoDuration
                    try await validateGalleryVideoDuration(
                        data: mediaData,
                        contentType: contentType,
                        maxAllowedDuration: maxDuration
                    )
                }

                await MainActor.run {
                    uploadProgressText = "Uploading item \(index + 1) of \(items.count)..."
                }

                let mimeType = contentType.preferredMIMEType ?? "application/octet-stream"
                let filename = makeUploadFilename(datasetRole: datasetRole, mediaKind: mediaKind, contentType: contentType, index: index + 1)
                let response = try await service.uploadBusinessMedia(landmarkId: landmark.landmarkId, datasetRole: datasetRole, mediaKind: mediaKind, filename: filename, contentType: mimeType, data: mediaData)
                completedCount += 1; lastSubmissionId = response.submissionId
            } catch let error as MediaSelectionError {
                failedCount += 1
                if case .videoExceedsMaximumDuration = error {
                    overLimitVideoCount += 1
                }
                failures.append("Item \(index + 1) — \(error.localizedDescription)")
            } catch {
                failedCount += 1
                let description = (error as? BusinessLandmarkServiceError)?.localizedDescription
                    ?? LookSeeFailure.local(error, "Upload media", "GALLERY").localizedDescription
                failures.append("Item \(index + 1) — \(description)")
                print("[BusinessMediaUpload] Failed:", String(reflecting: error))
                print("[BusinessMediaUpload] Details:", error.localizedDescription)
                if isDeletionBlockedUpload(error) {
                    deletionBlocked = true
                    break
                }
            }
        }

        await MainActor.run {
            isUploadingMedia = false; activeUploadRole = nil; uploadProgressText = nil
            if datasetRole == .positive {
                if completedCount > 0 {
                    NotificationCenter.default.post(name: Notification.Name("RefreshBusinessLandmarks"), object: nil)
                } else {
                    VariableContainer.shared.clearLandmarkProcessingNewData(landmarkId: landmark.landmarkId)
                }
            }
            if failedCount == 0 {
                uploadStatusMessage = successSummaryMessage(datasetRole: datasetRole, completedCount: completedCount, lastSubmissionId: lastSubmissionId)
                uploadErrorMessage = nil
                switch datasetRole { case .positive: selectedPositiveMediaItems.removeAll(); case .hardNegative: selectedNegativeMediaItems.removeAll() }
            } else {
                uploadStatusMessage = completedCount > 0 ? "\(completedCount) item\(completedCount == 1 ? "" : "s") uploaded successfully." : nil
                let unattempted = items.count - completedCount - failedCount
                if deletionBlocked && unattempted > 0 {
                    failures.append("Remaining items skipped because deletion was requested (\(unattempted)).")
                }
                uploadErrorMessage = failures.joined(separator: "\n\n")

                if completedCount > 0 || overLimitVideoCount > 0 {
                    switch datasetRole {
                    case .positive:
                        selectedPositiveMediaItems.removeAll()
                    case .hardNegative:
                        selectedNegativeMediaItems.removeAll()
                    }
                }
            }
        }
    }

    private func successSummaryMessage(datasetRole: BusinessDatasetRole, completedCount: Int, lastSubmissionId: String?) -> String {
        let base: String
        switch datasetRole { case .positive: base = "\(completedCount) positive item\(completedCount == 1 ? "" : "s") uploaded successfully."; case .hardNegative: base = "\(completedCount) negative example\(completedCount == 1 ? "" : "s") uploaded successfully." }
        if let lastSubmissionId { return "\(base) Last submission: \(lastSubmissionId)" }
        return base
    }

    private func selectedMediaSubtitle(count: Int, emptyText: String) -> String {
        if count == 0 { return emptyText }
        return "\(count) item\(count == 1 ? "" : "s") selected. Tap Submit when ready."
    }

    private func inferMediaKind(from contentType: UTType) -> BusinessMediaKind {
        if contentType.conforms(to: .movie) || contentType.conforms(to: .video) { return .video }
        return .photo
    }

    private func preferredContentType(for item: PhotosPickerItem) -> UTType {
        if let videoType = item.supportedContentTypes.first(where: {
            $0.conforms(to: .movie) || $0.conforms(to: .video)
        }) {
            return videoType
        }

        if let imageType = item.supportedContentTypes.first(where: {
            $0.conforms(to: .image)
        }) {
            return imageType
        }

        return item.supportedContentTypes.first ?? .data
    }

    private func validateGalleryVideoDuration(
        data: Data,
        contentType: UTType,
        maxAllowedDuration: TimeInterval
    ) async throws {
        let fileExtension = contentType.preferredFilenameExtension ?? "mov"
        let temporaryURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("gallery-video-\(UUID().uuidString)")
            .appendingPathExtension(fileExtension)

        defer {
            try? FileManager.default.removeItem(at: temporaryURL)
        }

        do {
            try data.write(to: temporaryURL, options: .atomic)

            let asset = AVURLAsset(url: temporaryURL)
            let duration = try await asset.load(.duration)
            let durationSeconds = duration.seconds

            guard durationSeconds.isFinite, durationSeconds >= 0 else {
                throw MediaSelectionError.couldNotReadVideoDuration
            }

            guard durationSeconds <= maxAllowedDuration else {
                throw MediaSelectionError.videoExceedsMaximumDuration(
                    actualDuration: durationSeconds,
                    allowedDuration: maxAllowedDuration
                )
            }
        } catch let error as MediaSelectionError {
            throw error
        } catch {
            throw MediaSelectionError.couldNotReadVideoDuration
        }
    }

    private func makeUploadFilename(datasetRole: BusinessDatasetRole, mediaKind: BusinessMediaKind, contentType: UTType, index: Int) -> String {
        let fallbackExtension = mediaKind == .video ? "mov" : "jpg"
        let fileExtension = contentType.preferredFilenameExtension ?? fallbackExtension
        let cleanedLabel = landmark.label.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: " ", with: "_").replacingOccurrences(of: "/", with: "_")
        let labelComponent = cleanedLabel.isEmpty ? landmark.landmarkId : cleanedLabel
        return "\(labelComponent)_\(datasetRole.filenameComponent)_\(index)_\(UUID().uuidString).\(fileExtension)"
    }

    private var deleteLandmarkSheet: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Confirm Landmark Deletion")
                            .font(.system(size: 13, weight: .bold, design: .rounded))
                            .foregroundStyle(.secondary)
                            .textCase(.uppercase)
                            .padding(.horizontal, 20)

                        VStack(alignment: .leading, spacing: 8) {
                            Text(displayedName.isEmpty ? "Untitled Landmark" : displayedName)
                                .font(.system(size: 18, weight: .bold, design: .rounded))

                            Text(landmark.landmarkId)
                                .font(.system(size: 13, weight: .bold, design: .monospaced))
                                .foregroundStyle(.tertiary)

                            Divider().padding(.vertical, 8)

                            TextField("delete landmark", text: $deleteConfirmationText)
                                .font(.system(size: 16, weight: .bold))
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled(true)
                                .disabled(isDeletingLandmark)
                        }
                        .padding(20)
                        .background(Color(uiColor: .secondarySystemGroupedBackground))
                        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                        .padding(.horizontal)

                        Text("To confirm, type exactly: delete landmark")
                            .font(.system(size: 13, weight: .medium)).foregroundStyle(.secondary).padding(.horizontal, 20)
                    }

                    Button(role: .destructive) {
                        UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
                        Task { await deleteLandmark() }
                    } label: {
                        HStack {
                            Spacer()
                            if isDeletingLandmark { ProgressView().tint(.white) }
                            else { Text("Confirm Delete Landmark").font(.system(size: 17, weight: .bold)) }
                            Spacer()
                        }
                        .foregroundStyle(.white)
                        .padding(.vertical, 16)
                        .background(isDeleteConfirmationValid && !isDeletingLandmark ? Color.red : Color.gray.opacity(0.3))
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .padding(.horizontal, 20)
                    }
                    .disabled(!isDeleteConfirmationValid || isDeletingLandmark)

                    if let deleteErrorMessage {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: "exclamationmark.triangle.fill").foregroundColor(.orange)
                            Text(deleteErrorMessage).font(.footnote).foregroundColor(.secondary)
                        }.padding(.horizontal, 20)
                    }
                }
                .padding(.top, 24)
            }
            .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
            .navigationTitle("Delete Landmark")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { isShowingDeleteLandmarkSheet = false }.disabled(isDeletingLandmark)
                }
            }
        }
    }

    private var isDeleteConfirmationValid: Bool {
        deleteConfirmationText.trimmingCharacters(in: .whitespacesAndNewlines) == "delete landmark"
    }

    private func deleteLandmark() async {
        guard isDeleteConfirmationValid else { await MainActor.run { deleteErrorMessage = "Type exactly: delete landmark" }; return }
        await MainActor.run { isDeletingLandmark = true; deleteErrorMessage = nil }
        do {
            _ = try await service.deleteLandmark(landmarkId: landmark.landmarkId, confirmation: deleteConfirmationText)
            await MainActor.run { isDeletingLandmark = false; isShowingDeleteLandmarkSheet = false; onLandmarkDeleted(landmark.landmarkId); dismiss() }
        } catch {
            await MainActor.run { isDeletingLandmark = false; deleteErrorMessage = sanitizedErrorMessage(error) }
        }
    }

    private func uploadRow(title: String, subtitle: String, systemImage: String, color: Color) -> some View {
        HStack(alignment: .center, spacing: 16) {
            Image(systemName: systemImage)
                .font(.system(size: 28))
                .foregroundColor(color)

            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.system(size: 16, weight: .bold)).foregroundColor(.primary)
                Text(subtitle).font(.system(size: 13, weight: .medium)).foregroundColor(.secondary)
            }
            Spacer()
            Image(systemName: "chevron.right").font(.system(size: 14, weight: .bold)).foregroundColor(Color(uiColor: .tertiaryLabel))
        }
        .contentShape(Rectangle())
    }

    private func detailRow(title: String, value: String) -> some View {
        HStack(alignment: .top) {
            Text(title).font(.system(size: 14, weight: .semibold)).foregroundColor(.secondary)
            Spacer(minLength: 16)
            Text(value).font(.system(size: 14, weight: .bold, design: .monospaced)).multilineTextAlignment(.trailing).foregroundColor(.primary)
        }
    }
}

private enum MediaSelectionError: LocalizedError {
    case couldNotLoadMedia
    case couldNotReadVideoDuration
    case videoExceedsMaximumDuration(actualDuration: TimeInterval, allowedDuration: TimeInterval)

    var errorDescription: String? {
        switch self {
        case .couldNotLoadMedia:
            return "Could not load the selected media."
        case .couldNotReadVideoDuration:
            return "Could not verify the selected video's duration."
        case .videoExceedsMaximumDuration(let actualDuration, let allowedDuration):
            return "Gallery videos must be \(Int(allowedDuration)) seconds or shorter. This video is approximately \(Int(ceil(actualDuration))) seconds."
        }
    }
}

private struct RedGreenToggleStyle: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 12) {
            configuration.label
            Spacer(minLength: 8)
            Button {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                withAnimation(.spring(response: 0.25, dampingFraction: 0.8)) {
                    configuration.isOn.toggle()
                }
            } label: {
                ZStack(alignment: configuration.isOn ? .trailing : .leading) {
                    Capsule()
                        .fill(configuration.isOn ? Color.green : Color.red)
                        .frame(width: 51, height: 31)
                    Circle()
                        .fill(Color.white)
                        .frame(width: 27, height: 27)
                        .shadow(color: .black.opacity(0.18), radius: 2, x: 0, y: 1)
                        .padding(2)
                }
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(.isButton)
            .accessibilityValue(configuration.isOn ? "On" : "Off")
        }
    }
}
