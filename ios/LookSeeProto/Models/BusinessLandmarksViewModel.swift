//
//  BusinessLandmarksViewModel.swift
//  LookSeeProto
//
//  View model for the business landmark management list.
//

import Foundation
import Combine

@MainActor
final class BusinessLandmarksViewModel: ObservableObject {
    @Published private(set) var landmarks: [BusinessLandmark] = []
    @Published private(set) var isLoading = false
    @Published var errorMessage: String?

    private let service: BusinessLandmarkService
    private let cacheKey = BusinessLandmarksViewModel.cacheKey
    private var pendingDuplicateDismissalIds: Set<String> = []
    private var cancellables = Set<AnyCancellable>()

    static let cacheKey = "BusinessLandmarksCache"
    static let didClearCacheNotification = Notification.Name("LookSeeClearBusinessLandmarksCache")

    static func clearCache() {
        UserDefaults.standard.removeObject(forKey: cacheKey)
        NotificationCenter.default.post(name: didClearCacheNotification, object: nil)
    }

    init(service: BusinessLandmarkService = BusinessLandmarkService()) {
        self.service = service
        loadFromCache()

        NotificationCenter.default.publisher(for: Self.didClearCacheNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in
                self?.landmarks = []
                self?.errorMessage = nil
            }
            .store(in: &cancellables)
    }

    private func loadFromCache() {
        guard let data = UserDefaults.standard.data(forKey: cacheKey) else {
            print("⚠️ Cache diagnostic: No cached data found in UserDefaults.")
            return
        }
        do {
            let cached = try JSONDecoder().decode([BusinessLandmark].self, from: data)
            self.landmarks = cached
            print("✅ Cache diagnostic: Successfully loaded \(cached.count) landmarks from cache.")
        } catch {
            print("❌ Cache diagnostic: Failed to decode cached landmarks: \(error)")
        }
    }

    private func saveToCache(_ items: [BusinessLandmark]) {
        do {
            let data = try JSONEncoder().encode(items)
            UserDefaults.standard.set(data, forKey: cacheKey)
            print("💾 Cache diagnostic: Successfully saved \(items.count) landmarks to cache.")
        } catch {
            print("❌ Cache diagnostic: Failed to encode landmarks for caching: \(error)")
        }
    }

    func loadLandmarks() async {
        guard !isLoading else { return }

        isLoading = true
        errorMessage = nil

        do {
            let response = try await service.fetchBusinessLandmarks()
            var sorted = response.items.sorted {
                $0.effectiveDisplayName.localizedCaseInsensitiveCompare($1.effectiveDisplayName) == .orderedAscending
            }
            if !pendingDuplicateDismissalIds.isEmpty {
                for idx in sorted.indices where pendingDuplicateDismissalIds.contains(sorted[idx].landmarkId) {
                    sorted[idx].duplicateWarningDismissed = true
                }
            }
            landmarks = sorted
            saveToCache(sorted)
            VariableContainer.shared.reconcileProcessingNewData(with: sorted)
        } catch {
            errorMessage = (error as? BusinessLandmarkServiceError)?.localizedDescription
                ?? LookSeeFailure.local(error, "Load landmarks", "LIST").localizedDescription
            print("⚠️ API fetch failed: \(error.localizedDescription)")
        }

        isLoading = false
    }

    func refresh() async {
        await loadLandmarks()
    }

    func dismissDuplicateWarningOptimistically(for landmark: BusinessLandmark) {
        let landmarkId = landmark.landmarkId
        pendingDuplicateDismissalIds.insert(landmarkId)

        var optimistic = landmark
        optimistic.duplicateWarningDismissed = true
        replaceLandmark(optimistic)

        Task {
            do {
                let updated = try await service.dismissDuplicateWarning(landmarkId: landmarkId)
                pendingDuplicateDismissalIds.remove(landmarkId)
                replaceLandmark(updated)
            } catch {
                pendingDuplicateDismissalIds.remove(landmarkId)
                replaceLandmark(landmark)
                errorMessage = error.localizedDescription
                print("⚠️ Failed to dismiss duplicate warning for \(landmarkId): \(error.localizedDescription)")
            }
        }
    }

    func replaceLandmark(_ updatedLandmark: BusinessLandmark) {
        guard let index = landmarks.firstIndex(where: { $0.landmarkId == updatedLandmark.landmarkId }) else {
            return
        }

        landmarks[index] = updatedLandmark

        landmarks.sort {
            $0.effectiveDisplayName.localizedCaseInsensitiveCompare($1.effectiveDisplayName) == .orderedAscending
        }
        saveToCache(landmarks)
        VariableContainer.shared.reconcileProcessingNewData(with: landmarks)
    }

    func replaceLandmarks(_ updatedLandmarks: [BusinessLandmark]) {
        guard !updatedLandmarks.isEmpty else {
            return
        }

        let updatedById = Dictionary(
            uniqueKeysWithValues: updatedLandmarks.map {
                ($0.landmarkId, $0)
            }
        )

        landmarks = landmarks.map { landmark in
            updatedById[landmark.landmarkId] ?? landmark
        }

        landmarks.sort {
            $0.effectiveDisplayName.localizedCaseInsensitiveCompare($1.effectiveDisplayName) == .orderedAscending
        }

        saveToCache(landmarks)
        VariableContainer.shared.reconcileProcessingNewData(with: landmarks)
    }

    func removeLandmark(landmarkId: String) {
        landmarks.removeAll {
            $0.landmarkId == landmarkId
        }
        VariableContainer.shared.clearLandmarkProcessingNewData(landmarkId: landmarkId)
        saveToCache(landmarks)
    }

    func removeLandmarks(landmarkIds: Set<String>) {
        guard !landmarkIds.isEmpty else {
            return
        }

        landmarks.removeAll {
            landmarkIds.contains($0.landmarkId)
        }
        for id in landmarkIds {
            VariableContainer.shared.clearLandmarkProcessingNewData(landmarkId: id)
        }

        saveToCache(landmarks)
    }
}
