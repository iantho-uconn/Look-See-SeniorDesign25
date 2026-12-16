//
//  BusinessLandmarksView.swift
//  LookSeeProto
//

import SwiftUI

struct BusinessLandmarksView: View {
    @StateObject private var viewModel = BusinessLandmarksViewModel()
    @ObservedObject private var offlineManager = OfflineMediaManager.shared
    @ObservedObject private var uploadManager = AutoUploadManager.shared
    @ObservedObject private var networkMonitor = NetworkMonitor.shared
    @ObservedObject private var container = VariableContainer.shared

    @EnvironmentObject var vm: AuthViewModel

    @State private var draftToEdit: ArchivedMedia?
    @State private var searchText = ""
    @State private var promotionTitlesByLandmarkId: [String: [String]] = [:]
    @State private var isIndexingPromotionTitles = false

    @State private var isSelectionMode = false
    @State private var selectedLandmarkIds: Set<String> = []
    @State private var bulkPromotionSelection: BulkLandmarkSelection?
    @State private var bulkDeleteSelection: BulkLandmarkSelection?

    @State private var landmarkNeedingMedia: BusinessLandmark?
    @State private var landmarkToPreview: BusinessLandmark?
    @State private var landmarkToOpen: BusinessLandmark?
    @State private var duplicateWarningLandmark: BusinessLandmark?

    @State private var hasLoadedOnce = false
    @State private var autoRefreshTask: Task<Void, Never>?

    private let promotionService = BusinessPromotionService()
    private let primaryColor = Color(red: 0.22, green: 0.49, blue: 1.00)
    private let standardRefreshIntervalNanoseconds: UInt64 = 90_000_000_000
    private let fastProcessingRefreshIntervalNanoseconds: UInt64 = 15_000_000_000

    var body: some View {
        navigationAndLifecycleContent
            .fullScreenCover(item: $draftToEdit) { draft in
                LandmarkRecord(archivedMedia: draft)
            }
            .navigationDestination(item: $landmarkToOpen) { landmark in
                detailDestinationView(for: landmark)
            }
            .sheet(item: $landmarkToPreview) { landmark in
                BusinessLandmarkPopupPreview(landmark: landmark)
            }
            .sheet(item: $bulkPromotionSelection) { selection in
                BusinessBulkPromotionEditor(landmarks: selection.landmarks) { result in
                    handleBulkPromotionResult(result)
                }
            }
            .sheet(item: $bulkDeleteSelection) { selection in
                BusinessBulkDeleteView(landmarks: selection.landmarks) { result in
                    handleBulkDeleteResult(result)
                }
            }
            .sheet(item: $landmarkNeedingMedia) { landmark in
                needsMoreMediaSheetView(for: landmark)
            }
            .alert(
                "Possible Duplicate Landmark",
                isPresented: Binding(
                    get: { duplicateWarningLandmark != nil },
                    set: { isPresented in
                        if !isPresented { duplicateWarningLandmark = nil }
                    }
                ),
                presenting: duplicateWarningLandmark
            ) { landmark in
                Button("Ignore", role: .destructive) {
                    let target = landmark
                    viewModel.dismissDuplicateWarningOptimistically(for: target)
                    duplicateWarningLandmark = nil
                }
                Button("OK", role: .cancel) {
                    duplicateWarningLandmark = nil
                }
            } message: { landmark in
                Text("You may have already uploaded this landmark under \"\(landmark.duplicateWarningDisplayLabel)\". Your upload was still processed normally.\n\nTap Ignore to permanently hide this warning.")
            }
    }

    // MARK: - Split Modifier Chains

    @ViewBuilder
    private var refreshFeedback: some View {
        if let message = viewModel.refreshError {
            if viewModel.landmarks.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Couldn’t load landmarks.")
                        .font(.headline)
                    Text(message).font(.footnote).textSelection(.enabled)
                    Button("Try again") {
                        Task { await refreshLandmarksAndSearchIndex(manual: true) }
                    }
                    .disabled(viewModel.isLoading)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 20)
            } else {
                HStack {
                    Text("Couldn’t refresh. Showing saved landmarks.")
                        .font(.footnote)
                    Spacer()
                    Button {
                        viewModel.dismissRefreshError()
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .frame(width: 44, height: 44)
                    }
                    .accessibilityLabel("Dismiss refresh message")
                }
                .foregroundStyle(.secondary)
                .padding(.horizontal, 20)
            }
        }
    }

    private var scrollContent: some View {
        ScrollView {
            LazyVStack(spacing: 24) {
                refreshFeedback
                pendingUploadsSection
                moderationReviewSection
                processingNewDataSection
                preparingDataSection
                needsAttentionSection
                waitingForTrainingSection
                inTrainingSection
                optimizingSection
                activeLandmarksSection
                Spacer(minLength: 40)
            }
            .padding(.top, 16)
        }
        .background(Color(uiColor: .systemGroupedBackground).ignoresSafeArea())
        .animation(.default, value: offlineManager.archivedItems.isEmpty)
        .animation(.default, value: processingNewDataLandmarks.map(\.landmarkId))
        .refreshable {
            await refreshLandmarksAndSearchIndex(manual: true)
        }
        .onReceive(NotificationCenter.default.publisher(for: .lookSeeModerationPushReceived)) { _ in
            Task { await refreshLandmarksAndSearchIndex() }
        }
        .onReceive(NotificationCenter.default.publisher(for: .lookSeeModerationPushTapped)) { note in
            let targetId = note.userInfo?["landmarkId"] as? String
            Task {
                await refreshLandmarksAndSearchIndex()
                if let targetId,
                   let match = viewModel.landmarks.first(where: { $0.landmarkId == targetId }) {
                    landmarkToOpen = match
                }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .lookSeeDuplicateWarningPushTapped)) { note in
            let targetId = (note.userInfo?["landmarkId"] as? String) ?? AppDelegate.pendingDuplicateWarningLandmarkId
            Task {
                await openDuplicateWarningPopup(for: targetId)
            }
        }
    }

    private var navigationAndLifecycleContent: some View {
        scrollContent
            .navigationTitle("My Landmarks")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(
                text: $searchText,
                placement: .navigationBarDrawer(displayMode: .always),
                prompt: String(localized: "Search landmarks or promotion titles")
            )
            .task {
                if !hasLoadedOnce {
                    await viewModel.loadLandmarks()
                    guard !Task.isCancelled else { return }
                    hasLoadedOnce = !viewModel.landmarks.isEmpty || viewModel.refreshError == nil
                    NotificationCenter.default.post(name: Notification.Name("CheckGlobalNotifications"), object: nil)
                }
                if let pendingId = AppDelegate.pendingDuplicateWarningLandmarkId {
                    await openDuplicateWarningPopup(for: pendingId)
                }
            }
            .onAppear {
                AppDelegate.isBusinessLandmarksVisible = true
                startAutoRefresh()
                if let pendingId = AppDelegate.pendingDuplicateWarningLandmarkId {
                    Task { await openDuplicateWarningPopup(for: pendingId) }
                }
            }
            .onDisappear {
                AppDelegate.isBusinessLandmarksVisible = false
                stopAutoRefresh()
            }
            .onReceive(NotificationCenter.default.publisher(for: Notification.Name("RefreshBusinessLandmarks"))) { _ in
                Task {
                    await refreshLandmarksAndSearchIndex()
                }
            }
            .onChange(of: viewModel.landmarks.map(\.landmarkId)) { _, validIds in
                selectedLandmarkIds.formIntersection(Set(validIds))
            }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    if isSelectionMode {
                        selectionActionsMenu
                    } else {
                        refreshToolbarButton
                    }
                }

                ToolbarItem(placement: .topBarTrailing) {
                    if isSelectionMode {
                        doneToolbarButton
                    } else {
                        selectToolbarButton
                    }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if isSelectionMode { selectionBottomBar }
            }
    }

    private func detailDestinationView(for landmark: BusinessLandmark) -> some View {
        BusinessLandmarkDetailView(
            landmark: landmark,
            onLandmarkUpdated: { updatedLandmark in
                viewModel.replaceLandmark(updatedLandmark)
            },
            onLandmarkDeleted: { landmarkId in
                viewModel.removeLandmark(landmarkId: landmarkId)
                promotionTitlesByLandmarkId.removeValue(forKey: landmarkId)
                selectedLandmarkIds.remove(landmarkId)
            },
            onPromotionTitlesChanged: { landmarkId, titles in
                promotionTitlesByLandmarkId[landmarkId] = titles
            }
        )
    }

    private func needsMoreMediaSheetView(for landmark: BusinessLandmark) -> some View {
        NeedsMoreMediaSheet(
            landmark: landmark,
            onAddMedia: {
                landmarkNeedingMedia = nil
                let targetId = landmark.landmarkId
                let targetLabel = landmark.label
                let targetDisplayName = landmark.effectiveDisplayName
                let targetDesc = landmark.shortDescription ?? ""
                let targetSeconds: Int = landmark.secondsNeeded ?? 30
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
                    NotificationCenter.default.post(
                        name: Notification.Name("TriggerRedoRecord"),
                        object: nil,
                        userInfo: [
                            "id": targetId,
                            "label": targetLabel,
                            "displayName": targetDisplayName,
                            "description": targetDesc,
                            "secondsNeeded": targetSeconds
                        ]
                    )
                }
            },
            onForceTrain: {
                let success = await vm.forceTrainLandmark(landmarkId: landmark.landmarkId)
                if success {
                    landmarkNeedingMedia = nil
                    await refreshLandmarksAndSearchIndex()
                }
            }
        )
        .presentationDetents([.fraction(0.65)])
        .presentationDragIndicator(.visible)
    }

    // MARK: - ViewBuilder Sections

    @ViewBuilder
    private var pendingUploadsSection: some View {
        if !offlineManager.archivedItems.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                Text("Pending Uploads")
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .padding(.horizontal, 20)

                LazyVStack(spacing: 0) {
                    syncBannerRow
                    Divider()
                    ForEach(offlineManager.archivedItems) { item in
                        pendingRow(for: item)
                        if item.id != offlineManager.archivedItems.last?.id {
                            Divider().padding(.leading, 64)
                        }
                    }
                }
                .background(Color(uiColor: .secondarySystemGroupedBackground))
                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .shadow(color: .black.opacity(0.03), radius: 8, x: 0, y: 2)
                .padding(.horizontal)
            }
        } else if !viewModel.landmarks.isEmpty {
            emptyQueueCard
        }
    }

    @ViewBuilder
    private var processingNewDataSection: some View {
        if !processingNewDataLandmarks.isEmpty {
            LazyVStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Text("Processing New Data")
                        .font(.system(size: 14, weight: .bold, design: .rounded))
                        .foregroundStyle(.cyan)
                        .textCase(.uppercase)
                    ProgressView()
                        .controlSize(.small)
                        .tint(.cyan)
                }
                .padding(.horizontal, 20)

                ForEach(processingNewDataLandmarks) { landmark in
                    landmarkRowLink(for: landmark)
                        .padding(.horizontal)
                }
            }
        }
    }

    @ViewBuilder
    private var moderationReviewSection: some View {
        if !moderationReviewLandmarks.isEmpty {
            LazyVStack(alignment: .leading, spacing: 12) {
                Text("Rejected & Under Review")
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .foregroundStyle(.red)
                    .textCase(.uppercase)
                    .padding(.horizontal, 20)

                ForEach(moderationReviewLandmarks) { landmark in
                    landmarkRowLink(for: landmark)
                        .padding(.horizontal)
                }
            }
        }
    }

    @ViewBuilder
    private var needsAttentionSection: some View {
        if !actionNeededLandmarks.isEmpty {
            LazyVStack(alignment: .leading, spacing: 12) {
                Text("Needs Attention")
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .foregroundStyle(.red)
                    .textCase(.uppercase)
                    .padding(.horizontal, 20)

                ForEach(actionNeededLandmarks) { landmark in
                    landmarkRowLink(for: landmark)
                        .padding(.horizontal)
                }
            }
        }
    }

    @ViewBuilder
    private var preparingDataSection: some View {
        if !preparingDataLandmarks.isEmpty {
            LazyVStack(alignment: .leading, spacing: 12) {
                Text("Preparing Data")
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .foregroundStyle(.orange)
                    .textCase(.uppercase)
                    .padding(.horizontal, 20)

                ForEach(preparingDataLandmarks) { landmark in
                    landmarkRowLink(for: landmark)
                        .padding(.horizontal)
                }
            }
        }
    }

    @ViewBuilder
    private var waitingForTrainingSection: some View {
        if !pendingTrainingLandmarks.isEmpty {
            LazyVStack(alignment: .leading, spacing: 12) {
                Text("Waiting for Training")
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .foregroundStyle(.purple)
                    .textCase(.uppercase)
                    .padding(.horizontal, 20)

                ForEach(pendingTrainingLandmarks) { landmark in
                    landmarkRowLink(for: landmark)
                        .padding(.horizontal)
                }
            }
        }
    }

    @ViewBuilder
    private var inTrainingSection: some View {
        if !trainingModelLandmarks.isEmpty {
            LazyVStack(alignment: .leading, spacing: 12) {
                Text("In Training")
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .foregroundStyle(.yellow)
                    .textCase(.uppercase)
                    .padding(.horizontal, 20)

                ForEach(trainingModelLandmarks) { landmark in
                    landmarkRowLink(for: landmark)
                        .padding(.horizontal)
                }
            }
        }
    }

    @ViewBuilder
    private var optimizingSection: some View {
        if !optimizingModelLandmarks.isEmpty {
            LazyVStack(alignment: .leading, spacing: 12) {
                Text("Optimizing for iOS")
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .foregroundStyle(.blue)
                    .textCase(.uppercase)
                    .padding(.horizontal, 20)

                ForEach(optimizingModelLandmarks) { landmark in
                    landmarkRowLink(for: landmark)
                        .padding(.horizontal)
                }
            }
        }
    }

    @ViewBuilder
    private var activeLandmarksSection: some View {
        LazyVStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Active Landmarks")
                    .font(.system(size: 14, weight: .bold, design: .rounded))
                    .foregroundStyle(.green)
                    .textCase(.uppercase)

                if !viewModel.landmarks.isEmpty {
                    Text(activeLandmarkCountText(activeCount: activeLandmarks.count))
                        .font(.system(size: 14, weight: .bold, design: .rounded))
                        .foregroundStyle(.secondary)
                }

                Spacer()

                if isIndexingPromotionTitles && !cleanedSearchText.isEmpty {
                    ProgressView()
                        .controlSize(.small)
                        .tint(primaryColor)
                }
            }
            .padding(.horizontal, 20)

            if isIndexingPromotionTitles && !cleanedSearchText.isEmpty {
                Text("Checking promotion titles...")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 20)
            }

            if isSelectionMode {
                selectionSummaryCard
            }

            if let error = viewModel.errorMessage {
                Text(error)
                    .font(.footnote).foregroundStyle(.red).padding(.horizontal, 20)
                    .textSelection(.enabled)
            }
            activeLandmarksListContent
        }
    }

    @ViewBuilder
    private var activeLandmarksListContent: some View {
        if viewModel.isLoading && viewModel.landmarks.isEmpty {
            loadingView
        } else if viewModel.landmarks.isEmpty && (viewModel.errorMessage != nil || viewModel.refreshError != nil) {
            EmptyView()
        } else if viewModel.landmarks.isEmpty {
            Text("No active business landmarks.")
                .font(.system(size: 15, weight: .medium))
                .foregroundColor(.secondary)
                .padding(.horizontal, 20)
        } else if displayedLandmarks.isEmpty {
            noSearchResultsView
        } else if hasOnlyProcessingOrActionNeededLandmarks {
            EmptyView()
        } else {
            ForEach(activeLandmarks) { landmark in
                landmarkRowLink(for: landmark)
                    .padding(.horizontal)
            }
        }
    }

    private var hasOnlyProcessingOrActionNeededLandmarks: Bool {
        activeLandmarks.isEmpty && displayedLandmarks.contains { landmark in
            landmark.isModerationLocked || landmark.status == "NEEDS_MORE_MEDIA" || landmark.isProcessing || isProcessingNewData(landmark)
        }
    }

    // MARK: - Logic & Properties

    private func isProcessingNewData(_ landmark: BusinessLandmark) -> Bool {
        return container.isLandmarkProcessingNewData(landmark)
    }

    @ViewBuilder
    private func landmarkRowLink(for landmark: BusinessLandmark) -> some View {
        let isLocallyInactive = container.inactiveLandmarkIds.contains(landmark.landmarkId) || VariableContainer.isLandmarkInactive(landmark.landmarkId)
        let effectiveIsActive: Bool = {
            if container.isLocallyModified(landmark.landmarkId) {
                return !isLocallyInactive
            }
            return landmark.isActive ?? true
        }()
        let processingNewData = isProcessingNewData(landmark)

        if isSelectionMode {
            let isSelected = selectedLandmarkIds.contains(landmark.landmarkId)
            let accessibilityText = isSelected ? "Deselect \(landmark.effectiveDisplayName)" : "Select \(landmark.effectiveDisplayName)"

            Button {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                toggleSelection(for: landmark)
            } label: {
                BusinessLandmarkRow(
                    landmark: landmark,
                    effectiveIsActive: effectiveIsActive,
                    isProcessingNewData: processingNewData,
                    matchedPromotionTitle: matchedPromotionTitle(for: landmark),
                    isSelectionMode: true,
                    isSelected: isSelected,
                    onNeedsMediaTapped: {
                        landmarkNeedingMedia = landmark
                    }
                )
            }
            .buttonStyle(.plain)
            .accessibilityLabel(accessibilityText)
        } else {
            BusinessLandmarkRow(
                landmark: landmark,
                effectiveIsActive: effectiveIsActive,
                isProcessingNewData: processingNewData,
                matchedPromotionTitle: matchedPromotionTitle(for: landmark),
                isSelectionMode: false,
                isSelected: false,
                onNeedsMediaTapped: {
                    landmarkNeedingMedia = landmark
                },
                onOpen: {
                    landmarkToOpen = landmark
                },
                onPreview: {
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    landmarkToPreview = landmark
                },
                onDuplicateWarningTapped: {
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    duplicateWarningLandmark = landmark
                }
            )
        }
    }

    @MainActor
    private func openDuplicateWarningPopup(for landmarkId: String?) async {
        AppDelegate.pendingDuplicateWarningLandmarkId = nil
        guard let targetId = landmarkId, !targetId.isEmpty else { return }
        await refreshLandmarksAndSearchIndex()
        if let match = viewModel.landmarks.first(where: { $0.landmarkId == targetId }) {
            duplicateWarningLandmark = match
        }
    }

    private var moderationReviewLandmarks: [BusinessLandmark] {
        displayedLandmarks.filter { $0.isModerationLocked }
    }

    private var actionNeededLandmarks: [BusinessLandmark] {
        displayedLandmarks.filter { landmark in
            landmark.status == "NEEDS_MORE_MEDIA" && !isProcessingNewData(landmark)
        }
    }

    private var processingNewDataLandmarks: [BusinessLandmark] {
        displayedLandmarks.filter { landmark in
            !landmark.isModerationLocked && isProcessingNewData(landmark)
        }
    }

    private var preparingDataLandmarks: [BusinessLandmark] {
        displayedLandmarks.filter { $0.status == "PREPARING_DATA" && !isProcessingNewData($0) }
    }

    private var pendingTrainingLandmarks: [BusinessLandmark] {
        displayedLandmarks.filter { $0.status == "PENDING_TRAINING" && !isProcessingNewData($0) }
    }

    private var trainingModelLandmarks: [BusinessLandmark] {
        displayedLandmarks.filter { $0.status == "TRAINING_MODEL" && !isProcessingNewData($0) }
    }

    private var optimizingModelLandmarks: [BusinessLandmark] {
        displayedLandmarks.filter { $0.status == "OPTIMIZING_MODEL" && !isProcessingNewData($0) }
    }

    private var activeLandmarks: [BusinessLandmark] {
        let pipelineStates = ["REJECTED", "APPEAL_PENDING", "NEEDS_MORE_MEDIA", "PREPARING_DATA", "PENDING_TRAINING", "TRAINING_MODEL", "OPTIMIZING_MODEL"]

        return displayedLandmarks.filter { landmark in
            !pipelineStates.contains(landmark.status ?? "") &&
            !landmark.isProcessing &&
            !isProcessingNewData(landmark)
        }
    }

    private var cleanedSearchText: String { searchText.trimmingCharacters(in: .whitespacesAndNewlines) }

    private func activeLandmarkCountText(activeCount: Int) -> String {
        guard !cleanedSearchText.isEmpty else { return "(\(activeCount))" }

        let pipelineStates = ["REJECTED", "APPEAL_PENDING", "NEEDS_MORE_MEDIA", "PREPARING_DATA", "PENDING_TRAINING", "TRAINING_MODEL", "OPTIMIZING_MODEL"]
        let totalActive = viewModel.landmarks.filter { landmark in
            !pipelineStates.contains(landmark.status ?? "") &&
            !landmark.isProcessing &&
            !isProcessingNewData(landmark)
        }.count

        return "(\(activeCount) of \(totalActive))"
    }

    private var displayedLandmarks: [BusinessLandmark] {
        let query = cleanedSearchText
        guard !query.isEmpty else { return viewModel.landmarks }

        let matches: [(landmark: BusinessLandmark, priority: Int)] = viewModel.landmarks.compactMap { landmark in
            if landmark.effectiveDisplayName.localizedCaseInsensitiveContains(query) ||
               landmark.label.localizedCaseInsensitiveContains(query) {
                return (landmark, 0)
            }
            if searchablePromotionTitles(for: landmark).contains(where: { $0.localizedCaseInsensitiveContains(query) }) {
                return (landmark, 1)
            }
            return nil
        }

        return matches
            .sorted { lhs, rhs in
                if lhs.priority != rhs.priority { return lhs.priority < rhs.priority }
                return lhs.landmark.effectiveDisplayName.localizedCaseInsensitiveCompare(rhs.landmark.effectiveDisplayName) == .orderedAscending
            }
            .map { $0.landmark }
    }

    private var noSearchResultsView: some View {
        VStack(spacing: 10) {
            Image(systemName: "magnifyingglass").font(.system(size: 28, weight: .semibold)).foregroundStyle(.secondary)
            Text("No landmarks found").font(.system(size: 17, weight: .bold, design: .rounded)).foregroundStyle(.primary)
            Text("Try a landmark name or promotion title.").font(.system(size: 14, weight: .medium)).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity).padding(.vertical, 28).padding(.horizontal, 20)
        .background(Color(uiColor: .secondarySystemGroupedBackground)).clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous)).padding(.horizontal)
    }

    private var emptyQueueCard: some View {
        HStack(spacing: 12) {
            Image(systemName: "checkmark.icloud.fill")
                .font(.system(size: 22))
                .foregroundStyle(.green)
                .frame(width: 40, height: 40)
                .background(Color.green.opacity(0.1), in: Circle())

            VStack(alignment: .leading, spacing: 2) {
                Text("All Caught Up!")
                    .font(.system(size: 15, weight: .bold, design: .rounded))
                    .foregroundStyle(.primary)
                Text("No uploads waiting.")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(uiColor: .secondarySystemGroupedBackground))
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .padding(.horizontal)
    }

    private var loadingView: some View {
        VStack(spacing: 14) {
            ProgressView().tint(primaryColor)
            Text("Loading your landmarks...").font(.system(size: 14, weight: .medium)).foregroundColor(.secondary)
        }
        .frame(maxWidth: .infinity).padding(.vertical, 40)
    }

    private func toggleSelection(for landmark: BusinessLandmark) {
        if selectedLandmarkIds.contains(landmark.landmarkId) { selectedLandmarkIds.remove(landmark.landmarkId) } else { selectedLandmarkIds.insert(landmark.landmarkId) }
    }
    private func selectVisibleLandmarks() { selectedLandmarkIds.formUnion(visibleLandmarkIds) }
    private func deselectVisibleLandmarks() { selectedLandmarkIds.subtract(visibleLandmarkIds) }
    private func endSelectionMode() { isSelectionMode = false; selectedLandmarkIds.removeAll() }
    private func beginBulkPromotion() { bulkPromotionSelection = BulkLandmarkSelection(landmarks: selectedLandmarks) }
    private func beginBulkDelete() { bulkDeleteSelection = BulkLandmarkSelection(landmarks: selectedLandmarks) }

    @MainActor private func handleBulkPromotionResult(_ result: BusinessBulkPromotionResult) {
        viewModel.replaceLandmarks(result.updatedLandmarks)
        for landmarkId in result.successfulLandmarkIds {
            var titles = promotionTitlesByLandmarkId[landmarkId] ?? []
            if !titles.contains(where: { $0.caseInsensitiveCompare(result.promotionName) == .orderedSame }) { titles.append(result.promotionName) }
            promotionTitlesByLandmarkId[landmarkId] = titles
        }
        let failedIds = Set(result.failedLandmarks.map(\.landmarkId))
        selectedLandmarkIds = failedIds
        if failedIds.isEmpty { isSelectionMode = false }
    }

    @MainActor private func handleBulkDeleteResult(_ result: BusinessBulkDeleteResult) {
        viewModel.removeLandmarks(landmarkIds: result.successfulLandmarkIds)
        for landmarkId in result.successfulLandmarkIds { promotionTitlesByLandmarkId.removeValue(forKey: landmarkId) }
        let failedIds = Set(result.failedLandmarks.map(\.landmarkId))
        selectedLandmarkIds = failedIds
        if failedIds.isEmpty { isSelectionMode = false }
    }

    private func startAutoRefresh() {
        autoRefreshTask?.cancel()

        autoRefreshTask = Task {
            while !Task.isCancelled {
                let hasProcessing = !container.processingNewDataById.isEmpty
                let sleepInterval = hasProcessing ? fastProcessingRefreshIntervalNanoseconds : standardRefreshIntervalNanoseconds
                do {
                    try await Task.sleep(nanoseconds: sleepInterval)
                } catch {
                    return
                }
                guard !Task.isCancelled else { return }
                await autoRefreshLandmarks()
            }
        }
    }

    private func stopAutoRefresh() {
        autoRefreshTask?.cancel()
        autoRefreshTask = nil
    }

    @MainActor
    private func autoRefreshLandmarks() async {
        guard !viewModel.isLoading else { return }
        await viewModel.refresh()
        NotificationCenter.default.post(name: Notification.Name("CheckGlobalNotifications"), object: nil)
    }

    @MainActor private func refreshLandmarksAndSearchIndex(manual: Bool = false) async {
        await viewModel.refresh(manual: manual)
        NotificationCenter.default.post(name: Notification.Name("CheckGlobalNotifications"), object: nil)
    }

    private func searchablePromotionTitles(for landmark: BusinessLandmark) -> [String] {
        var titles = promotionTitlesByLandmarkId[landmark.landmarkId] ?? []
        if let legacyPromotion = landmark.promotion?.trimmingCharacters(in: .whitespacesAndNewlines), !legacyPromotion.isEmpty, !titles.contains(where: { $0.caseInsensitiveCompare(legacyPromotion) == .orderedSame }) {
            titles.append(legacyPromotion)
        }
        return titles
    }

    private func matchedPromotionTitle(for landmark: BusinessLandmark) -> String? {
        let query = cleanedSearchText
        guard !query.isEmpty,
              !landmark.effectiveDisplayName.localizedCaseInsensitiveContains(query),
              !landmark.label.localizedCaseInsensitiveContains(query) else { return nil }
        return searchablePromotionTitles(for: landmark).first { $0.localizedCaseInsensitiveContains(query) }
    }

    private var visibleLandmarkIds: Set<String> { Set(displayedLandmarks.map(\.landmarkId)) }
    private var selectedLandmarks: [BusinessLandmark] { viewModel.landmarks.filter { selectedLandmarkIds.contains($0.landmarkId) } }
    private var visibleSelectedCount: Int { selectedLandmarkIds.intersection(visibleLandmarkIds).count }
    private var hiddenSelectedCount: Int { selectedLandmarkIds.subtracting(visibleLandmarkIds).count }
    private var selectionCountText: String { let count = selectedLandmarks.count; return "\(count) landmark\(count == 1 ? "" : "s") selected" }

    private var refreshToolbarButton: some View {
        Button {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            Task { await refreshLandmarksAndSearchIndex(manual: true) }
        } label: {
            Image(systemName: "arrow.clockwise")
                .font(.system(size: 18, weight: .bold))
        }
        .accessibilityLabel("Refresh landmarks")
        .disabled(viewModel.isLoading)
    }

    private var selectToolbarButton: some View {
        Button("Select") {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            isSelectionMode = true
        }
        .font(.system(size: 17, weight: .bold, design: .rounded))
        .disabled(viewModel.landmarks.isEmpty)
    }

    private var doneToolbarButton: some View {
        Button("Done") {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            endSelectionMode()
        }
        .font(.system(size: 17, weight: .bold, design: .rounded))
    }

    @ViewBuilder
    private var syncBannerRow: some View {
        let isUploading = uploadManager.isUploading
        let isOffline = !networkMonitor.isConnected
        HStack(spacing: 16) {
            Image(systemName: isUploading ? "arrow.up.circle.fill" : (isOffline ? "icloud.slash.fill" : "pause.circle.fill")).font(.system(size: 24)).foregroundColor(isUploading ? primaryColor : .gray)
            VStack(alignment: .leading, spacing: 2) {
                if isUploading { Text("Syncing to Cloud...").font(.system(size: 16, weight: .bold, design: .rounded)).foregroundStyle(.primary) }
                else if isOffline { Text("Waiting for Connection").font(.system(size: 16, weight: .bold, design: .rounded)).foregroundStyle(.primary) }
                else { Text("Upload Queue").font(.system(size: 16, weight: .bold, design: .rounded)).foregroundStyle(.primary) }
                Text(uploadManager.queueMessage)
                    .font(.system(size: 13, weight: .medium)).foregroundColor(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                if !isUploading && !isOffline && offlineManager.archivedItems.contains(where: { $0.deletionBlocked != true }) {
                    Button("Retry uploads") { uploadManager.forceRetry() }
                        .font(.system(size: 13, weight: .semibold))
                        .buttonStyle(.borderless)
                }
            }
            Spacer()
            if isUploading { ProgressView().tint(primaryColor) }
        }
        .padding(20).background(isUploading ? primaryColor.opacity(0.05) : Color.clear)
    }

    @ViewBuilder
    private func pendingRow(for item: ArchivedMedia) -> some View {
        let isUploading = uploadManager.currentlyUploadingId == item.id
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Button {
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    if !isUploading && item.deletionBlocked != true { draftToEdit = item }
                } label: {
                    HStack(spacing: 16) {
                        ZStack {
                            Color(uiColor: .tertiarySystemFill)
                            Image(systemName: item.isVideo ? "video.fill" : "photo.fill").font(.system(size: 18)).foregroundColor(.primary)
                        }.frame(width: 48, height: 48).clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))

                        VStack(alignment: .leading, spacing: 4) {
                            Text(item.title).font(.system(size: 16, weight: .bold, design: .rounded)).foregroundColor(.primary)
                            if isUploading {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text("Uploading...").font(.system(size: 12, weight: .bold, design: .rounded)).foregroundColor(primaryColor)
                                    ProgressView(value: uploadManager.currentUploadProgress).progressViewStyle(.linear).tint(primaryColor)
                                }
                            } else if let message = item.lastUploadError {
                                Label(item.deletionBlocked == true ? "Upload blocked" : "Upload failed", systemImage: "exclamationmark.triangle.fill")
                                    .font(.system(size: 12, weight: .bold, design: .rounded))
                                    .foregroundColor(.red)
                                Text(item.uploadReport == nil && message.hasPrefix("Upload conflict.") ? "The server reported a conflict (409). Check upload history before retrying. Keep your original media." : message)
                                    .font(.system(size: 12))
                                    .foregroundColor(.secondary)
                                    .multilineTextAlignment(.leading)
                                    .fixedSize(horizontal: false, vertical: true)
                            } else {
                                HStack(spacing: 4) {
                                    Image(systemName: "clock.fill").font(.system(size: 10))
                                    Text("Queued").font(.system(size: 12, weight: .bold, design: .rounded))
                                }
                                .foregroundColor(.orange)
                            }
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                Spacer()
                if !isUploading {
                    Button {
                        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                        offlineManager.deleteArchive(media: item)
                    } label: {
                        Image(systemName: "trash.fill").font(.system(size: 16, weight: .bold)).foregroundStyle(.red).frame(width: 36, height: 36).background(Color.red.opacity(0.1)).clipShape(Circle())
                    }
                }
            }
            if !isUploading, item.lastUploadError != nil, let report = item.uploadReport {
                UploadFailureDetails(report: report).padding(.top, 6)
            }
        }
        .padding(.horizontal, 20).padding(.vertical, 12)
    }

    private var selectionSummaryCard: some View {
        HStack(spacing: 12) {
            Image(systemName: selectedLandmarkIds.isEmpty ? "checkmark.circle" : "checkmark.circle.fill")
                .font(.system(size: 22, weight: .semibold))
                .foregroundStyle(primaryColor)
            VStack(alignment: .leading, spacing: 3) {
                Text(selectionCountText)
                    .font(.system(size: 15, weight: .bold, design: .rounded))
                    .foregroundStyle(.primary)
                if hiddenSelectedCount > 0 {
                    Text("\(hiddenSelectedCount) selected landmark\(hiddenSelectedCount == 1 ? "" : "s") hidden by the current search")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                } else if !cleanedSearchText.isEmpty {
                    Text("\(visibleSelectedCount) selected in these search results")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                } else {
                    Text("Search for more landmarks without losing this selection.")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                }
            }
            Spacer()
        }
        .padding(14)
        .background(primaryColor.opacity(0.10))
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(primaryColor.opacity(0.20), lineWidth: 1)
        }
        .padding(.horizontal)
    }

    private var selectionActionsMenu: some View {
        Menu {
            Button {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                selectVisibleLandmarks()
            } label: {
                Label("Select Visible (\(displayedLandmarks.count))", systemImage: "checkmark.circle")
            }
            .disabled(displayedLandmarks.isEmpty)

            Button {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                deselectVisibleLandmarks()
            } label: {
                Label("Deselect Visible (\(visibleSelectedCount))", systemImage: "circle")
            }
            .disabled(visibleSelectedCount == 0)

            Divider()

            Button(role: .destructive) {
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                selectedLandmarkIds.removeAll()
            } label: {
                Label("Clear All Selection", systemImage: "xmark.circle")
            }
            .disabled(selectedLandmarkIds.isEmpty)
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: 18, weight: .bold))
        }
        .accessibilityLabel("Selection actions")
    }

    private var selectionBottomBar: some View {
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(selectionCountText)
                        .font(.system(size: 15, weight: .bold, design: .rounded))
                    if hiddenSelectedCount > 0 {
                        Text("\(hiddenSelectedCount) hidden by search")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(.secondary)
                    } else {
                        Text("Selection stays active while searching")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Button("Clear") {
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    selectedLandmarkIds.removeAll()
                }
                .font(.system(size: 14, weight: .bold, design: .rounded))
                .foregroundStyle(.red)
                .disabled(selectedLandmarkIds.isEmpty)
            }
            HStack(spacing: 12) {
                Button {
                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                    beginBulkPromotion()
                } label: {
                    Label("Add Promotion", systemImage: "tag.fill")
                        .font(.system(size: 14, weight: .bold, design: .rounded))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .background(primaryColor)
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(selectedLandmarkIds.isEmpty)
                .opacity(selectedLandmarkIds.isEmpty ? 0.45 : 1)

                Button(role: .destructive) {
                    UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
                    beginBulkDelete()
                } label: {
                    Label("Delete", systemImage: "trash.fill")
                        .font(.system(size: 14, weight: .bold, design: .rounded))
                        .foregroundStyle(.red)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .background(Color.red.opacity(0.12))
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .buttonStyle(.plain)
                .disabled(selectedLandmarkIds.isEmpty)
                .opacity(selectedLandmarkIds.isEmpty ? 0.45 : 1)
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 12)
        .padding(.bottom, 10)
        .background(.ultraThinMaterial)
        .overlay(alignment: .top) { Divider() }
    }
}

private struct BusinessLandmarkRow: View {
    let landmark: BusinessLandmark
    let effectiveIsActive: Bool
    let isProcessingNewData: Bool
    let matchedPromotionTitle: String?
    let isSelectionMode: Bool
    let isSelected: Bool
    let onNeedsMediaTapped: () -> Void
    var onOpen: (() -> Void)? = nil
    var onPreview: (() -> Void)? = nil
    var onDuplicateWarningTapped: (() -> Void)? = nil

    @Environment(\.colorScheme) private var colorScheme
    private let selectionColor = Color(red: 0.22, green: 0.49, blue: 1.00)

    private var badgeColor: Color {
        if landmark.isRejected { return .red }
        if landmark.isAppealPending { return .orange }
        if isProcessingNewData { return .cyan }
        switch landmark.status {
        case "NEEDS_MORE_MEDIA": return .red
        case "PREPARING_DATA": return .orange
        case "PENDING_TRAINING": return .purple
        case "TRAINING_MODEL": return .yellow
        case "OPTIMIZING_MODEL": return .blue
        default: return effectiveIsActive ? .green : .secondary
        }
    }

    private var badgeText: String {
        if landmark.isRejected { return "REJECTED" }
        if landmark.isAppealPending { return "UNDER REVIEW" }
        if isProcessingNewData { return "PROCESSING NEW DATA" }
        switch landmark.status {
        case "NEEDS_MORE_MEDIA": return "NEEDS MEDIA"
        case "PREPARING_DATA", "PENDING_TRAINING", "TRAINING_MODEL", "OPTIMIZING_MODEL":
            return landmark.displayStatus
        default:
            return effectiveIsActive ? "ACTIVE" : "INACTIVE"
        }
    }

    @ViewBuilder
    private var thumbnailView: some View {
        if let url = landmark.normalizedThumbnailURL {
            AsyncImage(url: url) { phase in
                if let image = phase.image {
                    image
                        .resizable()
                        .scaledToFill()
                } else {
                    ZStack {
                        Color(uiColor: .tertiarySystemFill)
                        Image(systemName: "photo")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .frame(width: 52, height: 52)
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        } else {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(selectionColor.opacity(0.12))
                Text(String(landmark.effectiveDisplayName.prefix(1)).uppercased())
                    .font(.system(size: 20, weight: .bold, design: .rounded))
                    .foregroundStyle(selectionColor)
            }
            .frame(width: 52, height: 52)
        }
    }

    private var landmarkInfoContent: some View {
        HStack(alignment: .top, spacing: 12) {
            thumbnailView

            VStack(alignment: .leading, spacing: 8) {
                Text(landmark.effectiveDisplayName)
                    .font(.system(size: 17, weight: .bold, design: .rounded))
                    .foregroundColor(.primary)
                    .lineLimit(2)

                Text(landmark.displayDescription)
                    .font(.system(size: 14, weight: .regular))
                    .foregroundColor(.secondary)
                    .lineLimit(2)

                if let matchedPromotionTitle {
                    HStack(spacing: 6) {
                        Image(systemName: "tag.fill")
                        Text("Matched promotion: \(matchedPromotionTitle)").lineLimit(1)
                    }
                    .font(.system(size: 12, weight: .bold, design: .rounded))
                    .foregroundStyle(.orange)
                }

                HStack(spacing: 10) {
                    if landmark.promotionEnabled == true {
                        HStack(spacing: 4) {
                            Image(systemName: "tag.fill")
                            Text("Promotions On")
                        }
                        .font(.system(size: 11, weight: .bold, design: .rounded))
                        .padding(.horizontal, 8).padding(.vertical, 4)
                        .background(Color.orange.opacity(0.15)).foregroundStyle(.orange).clipShape(Capsule())
                    }

                    if let latitude = landmark.latitude, let longitude = landmark.longitude {
                        HStack(spacing: 4) {
                            Image(systemName: "location.fill")
                            Text(String(format: "%.4f, %.4f", latitude, longitude))
                        }
                        .font(.system(size: 11, weight: .bold, design: .monospaced))
                        .foregroundStyle(.tertiary)
                    }
                }
            }
        }
    }

    private var duplicateWarningPill: some View {
        let isDark = colorScheme == .dark
        let accentColor: Color = isDark
            ? Color(red: 0.98, green: 0.78, blue: 0.24)
            : Color(red: 0.64, green: 0.42, blue: 0.0)
        let fillColor: Color = isDark
            ? Color(red: 0.96, green: 0.72, blue: 0.16).opacity(0.14)
            : Color(red: 0.96, green: 0.70, blue: 0.10).opacity(0.13)
        let borderColor: Color = isDark
            ? Color(red: 0.95, green: 0.74, blue: 0.24).opacity(0.75)
            : Color(red: 0.78, green: 0.54, blue: 0.04).opacity(0.55)
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)

        return HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(accentColor)
            Text("May already be uploaded")
                .font(.system(size: 14, weight: .semibold, design: .rounded))
                .foregroundStyle(accentColor)
                .lineLimit(1)
            Spacer(minLength: 8)
            Image(systemName: "info.circle")
                .font(.system(size: 20, weight: .regular))
                .foregroundStyle(Color.primary)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(fillColor, in: shape)
        .overlay {
            shape.stroke(borderColor, lineWidth: 1)
        }
        .contentShape(shape)
    }

    @ViewBuilder
    private var duplicateWarningBanner: some View {
        Group {
            if !isSelectionMode, let onDuplicateWarningTapped {
                Button(action: onDuplicateWarningTapped) {
                    duplicateWarningPill
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Possible duplicate details for \(landmark.effectiveDisplayName)")
            } else {
                duplicateWarningPill
            }
        }
        .padding(.horizontal, 16)
        .padding(.bottom, 14)
    }

    var body: some View {
        let needsMoreMedia = (landmark.status == "NEEDS_MORE_MEDIA") && !isProcessingNewData

        VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 12) {
                if isSelectionMode {
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 24, weight: .semibold))
                        .foregroundStyle(isSelected ? selectionColor : Color(uiColor: .tertiaryLabel))
                        .padding(.top, 14)
                        .transition(.scale.combined(with: .opacity))
                }

                if let onOpen, !isSelectionMode {
                    Button(action: onOpen) {
                        landmarkInfoContent
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Opens landmark details")
                } else {
                    landmarkInfoContent
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                VStack(alignment: .trailing, spacing: 6) {
                    Text(badgeText)
                        .font(.system(size: 11, weight: .bold, design: .rounded))
                        .textCase(.uppercase)
                        .lineLimit(nil)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(needsMoreMedia ? Color.red.opacity(0.15) : badgeColor.opacity(0.15))
                        .foregroundColor(needsMoreMedia ? .red : badgeColor)
                        .clipShape(Capsule())

                    if !isSelectionMode, let onPreview {
                        Button(action: onPreview) {
                            Label("Preview", systemImage: "eye")
                                .font(.system(size: 12, weight: .semibold, design: .rounded))
                                .foregroundStyle(selectionColor)
                                .padding(.horizontal, 10)
                                .frame(minHeight: 44)
                                .background(selectionColor.opacity(0.10), in: Capsule())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Preview popup for \(landmark.effectiveDisplayName)")
                        .accessibilityHint("Shows the landmark details, active promotion, and business card")
                    }
                }
            }
            .padding(16)

            if landmark.hasActiveDuplicateWarning && !landmark.isModerationLocked {
                duplicateWarningBanner
            }

            if needsMoreMedia {
                Button {
                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                    onNeedsMediaTapped()
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "flag.fill")
                        Text("Not enough video data to train")
                            .font(.system(size: 13, weight: .bold, design: .rounded))
                        Spacer()
                        Text("Details").font(.system(size: 13, weight: .bold)).underline()
                    }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 12)
                    .background(Color.red.opacity(0.2))
                    .foregroundStyle(.red)
                }
                .buttonStyle(.plain)
            }
        }
        .background {
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(isSelected ? selectionColor.opacity(0.10) : Color(uiColor: .secondarySystemGroupedBackground))
        }
        .overlay {
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .stroke(
                    needsMoreMedia ? Color.red.opacity(0.6) : (isSelected ? selectionColor.opacity(0.60) : Color.clear),
                    lineWidth: 1.5
                )
        }
        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .shadow(color: needsMoreMedia ? Color.red.opacity(0.2) : .black.opacity(0.03), radius: 8, x: 0, y: 2)
        .animation(.easeOut(duration: 0.18), value: isSelected)
    }
}

struct BulkLandmarkSelection: Identifiable {
    let id = UUID()
    let landmarks: [BusinessLandmark]
}

struct NeedsMoreMediaSheet: View {
    let landmark: BusinessLandmark
    let onAddMedia: () -> Void
    let onForceTrain: () async -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var isForcingTrain = false

    private var extractedFrames: Int {
        landmark.cleanFrameCount ?? 0
    }

    private var requiredFramesCount: Int {
        landmark.requiredFrames ?? 1500
    }

    private var recommendedSeconds: Int {
        landmark.secondsNeeded ?? 50
    }

    var body: some View {
        VStack(spacing: 24) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 50))
                .foregroundStyle(.red)
                .padding(.top, 30)

            Text("More Media Required")
                .font(.system(size: 24, weight: .bold, design: .rounded))

            Text("We couldn't extract enough unique frames of \(landmark.effectiveDisplayName) to train a reliable model.")
                .font(.system(size: 15))
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .padding(.horizontal)

            HStack(spacing: 20) {
                VStack {
                    Text("Frames Extracted")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Text("\(extractedFrames) / \(requiredFramesCount)")
                        .font(.system(size: 20, weight: .bold, design: .rounded))
                        .foregroundStyle(.red)
                }

                VStack {
                    Text("AI Target Video")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Text("~\(recommendedSeconds) Secs")
                        .font(.system(size: 20, weight: .bold, design: .rounded))
                        .foregroundStyle(.orange)
                }
            }
            .padding(.vertical, 10)

            Text("We recommend capturing about \(recommendedSeconds) more seconds of video, but any additional footage helps! Record between 1 and 120 seconds. Once uploaded, training will resume automatically.")
                .font(.system(size: 13))
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .padding(.horizontal)

            Spacer()

            VStack(spacing: 12) {
                Button {
                    dismiss()
                    onAddMedia()
                } label: {
                    Text("Add Media Now")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(Color(red: 0.22, green: 0.49, blue: 1.00))
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .disabled(isForcingTrain)

                Button {
                    isForcingTrain = true
                    Task {
                        await onForceTrain()
                        await MainActor.run {
                            isForcingTrain = false
                            dismiss()
                        }
                    }
                } label: {
                    HStack(spacing: 8) {
                        if isForcingTrain {
                            ProgressView().tint(.red)
                        }
                        Text("Force Train Anyway")
                            .font(.system(size: 16, weight: .bold))
                    }
                    .foregroundStyle(.red)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(Color.red.opacity(0.1))
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                .disabled(isForcingTrain)
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 20)
        }
    }
}
