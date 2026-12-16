//
//  UploadService.swift
//  LookSeeProto
//
//  Created by Ian Thompson on 2/15/26.
//

import Foundation
import UIKit
import Combine
import Amplify
import AWSPluginsCore
import CryptoKit
import AVFoundation

// MARK: - User-facing upload stage

enum PositiveUploadStage: Equatable {
    case idle
    case validating
    case preparingUpload
    case uploadingMedia
    case finalizing
    case complete
    case failed

    var systemImage: String {
        switch self {
        case .idle: return "arrow.up.circle"
        case .validating: return "checklist"
        case .preparingUpload: return "lock.shield"
        case .uploadingMedia: return "icloud.and.arrow.up"
        case .finalizing: return "gearshape.2"
        case .complete: return "checkmark.circle.fill"
        case .failed: return "exclamationmark.triangle.fill"
        }
    }
}

// MARK: - Upload service

@MainActor
final class UploadService: ObservableObject {

    @Published private(set) var status: String = String(localized: "Continue landmark entries below")

    @Published private(set) var detail: String =
        String(localized: "Your landmark media has not been uploaded yet.")

    @Published private(set) var progress: Double = 0

    @Published private(set) var isUploading: Bool = false

    @Published private(set) var stage: PositiveUploadStage = .idle

    // MARK: API configuration
    private let baseURL = URL(string: "https://d11vl3v9w133rh.cloudfront.net")!
    private let apiTimeout: TimeInterval = 60

    private let mediaUploadTimeout: TimeInterval = 900

    private let minimumCombinedVideoDuration: Double = 1.0
    private let counterFastForwardSteps = [5, 15, 35, 75, 150, 300]

    // MARK: Errors
    enum UploadError: LocalizedError {
        case uploadAlreadyInProgress
        case missingLabel
        case notSignedIn
        case tokensUnavailable
        case noMediaSelected
        case multipleMediaSelected
        case invalidURL
        case invalidResponse
        case missingImageData
        case missingFile
        case badStatus(Int, String)

        var errorDescription: String? {
            switch self {
            case .uploadAlreadyInProgress: return String(localized: "An upload is already in progress.")
            case .missingLabel: return String(localized: "Please enter a landmark label before uploading.")
            case .notSignedIn: return String(localized: "You must be signed in before uploading.")
            case .tokensUnavailable: return String(localized: "We could not access your secure login token. Please sign out, sign back in, and try again.")
            case .noMediaSelected: return String(localized: "LookSee couldn’t find readable media for this upload. Check the original video or photo.")
            case .multipleMediaSelected: return String(localized: "Please select either video(s) or a photo, not both.")
            case .invalidURL: return String(localized: "The server returned an invalid upload link. Please try again.")
            case .invalidResponse: return String(localized: "The server returned an unexpected response. Please try again.")
            case .missingFile: return "The saved video is missing. Check the original recording."
            case .missingImageData: return String(localized: "The selected photo could not be prepared for upload.")
            case .badStatus(let code, let msg):
                if code == 401 {
                    return String(localized: "Your login session expired. Tap Retry uploads, or sign out and sign back in if this continues.")
                }
                if code == 403 {
                    let trimmed = msg.trimmingCharacters(in: .whitespacesAndNewlines)
                    if let data = trimmed.data(using: .utf8),
                       let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                       let cleanMsg = (json["error"] as? String ?? json["message"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                       !cleanMsg.isEmpty {
                        return cleanMsg
                    }
                    return String(localized: "Permission denied for this upload. (403)")
                }
                if code == 400 || code == 409 {
                    let trimmed = msg.trimmingCharacters(in: .whitespacesAndNewlines)
                    if let data = trimmed.data(using: .utf8),
                       let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                       let cleanMsg = (json["error"] as? String ?? json["message"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                       !cleanMsg.isEmpty {
                        return cleanMsg
                    }
                    if !trimmed.isEmpty,
                       trimmed.count <= 300,
                       !trimmed.hasPrefix("<"),
                       !trimmed.hasPrefix("{"),
                       !trimmed.localizedCaseInsensitiveContains("<html"),
                       !trimmed.localizedCaseInsensitiveContains("<!doctype") {
                        return trimmed
                    }
                }
                if code == 404 { return String(localized: "The upload service could not find the requested resource.") }
                if code == 408 { return String(localized: "The upload request timed out. Please try again.") }
                if code == 413 { return String(localized: "The selected media file is too large to upload.") }
                if code == 429 { return String(localized: "Too many upload attempts were made. Please wait a moment and try again.") }
                if code >= 500 { return String(localized: "The LookSee service is temporarily unavailable. Please try again shortly.") }
                return String(localized: "The upload could not be completed. Server error \(code).")
            }
        }
    }

    // MARK: - Main upload flow

    func upload(
        idToken: String,
        label: String,
        landmarkId: String? = nil,
        landmarkLabel: String? = nil,
        shortDescription: String?,
        userDescription: String?,
        latitude: Double?,
        longitude: Double?,
        horizontalAccuracy: Double?,
        altitude: Double? = nil,
        verticalAccuracy: Double? = nil,
        videoURLs: [URL],
        image: UIImage?
    ) async throws -> PositiveSubmissionResult {

        guard !isUploading else { throw UploadError.uploadAlreadyInProgress }

        isUploading = true
        defer { isUploading = false }

        var step = "Check media"
        var code = "UPL-CHECK"
        do {
            updateStage(
                .validating,
                progress: 0.05,
                status: String(localized: "Checking your landmark details"),
                detail: String(localized: "Making sure the required information and media are ready.")
            )

            let trimmedLabel = label.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedLabel.isEmpty else { throw UploadError.missingLabel }

            let hasVideo = !videoURLs.isEmpty
            let hasImage = image != nil

            guard hasVideo || hasImage else { throw UploadError.noMediaSelected }
            guard !(hasVideo && hasImage) else { throw UploadError.multipleMediaSelected }

            let trimmedShortDescription = shortDescription?.trimmingCharacters(in: .whitespacesAndNewlines)
            let trimmedUserDescription = userDescription?.trimmingCharacters(in: .whitespacesAndNewlines)

            let normalizedShortDescription = (trimmedShortDescription?.isEmpty == false) ? trimmedShortDescription : nil
            let normalizedUserDescription = (trimmedUserDescription?.isEmpty == false) ? trimmedUserDescription : nil

            if let image {
                let mediaKind = MediaKind.photo
                let filename = "photo.jpg"
                let contentType = "image/jpeg"

                let initRequest = InitSubmissionRequest(label: trimmedLabel, landmarkId: landmarkId, mediaKind: mediaKind, filename: filename, contentType: contentType, nonce: UUID().uuidString)

                updateStage(
                    .preparingUpload,
                    progress: 0.12,
                    status: String(localized: "Preparing a secure upload"),
                    detail: String(localized: "This should only take a moment.")
                )

                step = "Start upload"
                code = "UPL-INIT"
                let initResponse = try await initSubmission(initRequest, token: idToken)

                updateStage(
                    .uploadingMedia,
                    progress: 0.20,
                    status: String(localized: "Uploading your landmark photo"),
                    detail: String(localized: "Keep LookSee open while your photo is uploaded.")
                )

                step = "Send media"
                code = "UPL-SEND"
                try await postToS3(presignedPost: initResponse.uploadUrl, contentType: contentType, videoURL: nil, image: image)

                var uploadedThumbKey: String? = nil
                if let thumbPost = initResponse.thumbnailUploadUrl,
                   let thumbKey = initResponse.thumbnailS3Key,
                   let thumbData = makeThumbnailJPEGData(from: image) {
                    do {
                        try await postThumbnailToS3(presignedPost: thumbPost, jpegData: thumbData)
                        uploadedThumbKey = thumbKey
                    } catch {
                        print("⚠️ [Thumbnail] Photo thumbnail upload skipped: \(error.localizedDescription)")
                    }
                }

                updateStage(
                    .finalizing,
                    progress: 0.88,
                    status: String(localized: "Saving your landmark"),
                    detail: String(localized: "Your media is uploaded. We’re attaching its information and location.")
                )

                let completeRequest = CompleteSubmissionRequest(
                    submissionId: initResponse.submissionId,
                    s3Key: initResponse.s3Key,
                    label: trimmedLabel,
                    landmarkId: landmarkId,
                    landmarkLabel: landmarkLabel,
                    mediaKind: mediaKind,
                    shortDescription: normalizedShortDescription,
                    userDescription: normalizedUserDescription,
                    latitude: latitude,
                    longitude: longitude,
                    horizontalAccuracy: horizontalAccuracy,
                    altitude: altitude,
                    verticalAccuracy: verticalAccuracy,
                    thumbnailS3Key: uploadedThumbKey,
                    nonce: UUID().uuidString
                )

                step = "Confirm upload"
                code = "UPL-SAVE"
                try await completeSubmission(completeRequest, token: idToken)

                updateStage(
                    .complete,
                    progress: 1,
                    status: String(localized: "Landmark media uploaded"),
                    detail: String(localized: "Your positive landmark media was saved successfully.")
                )

                return PositiveSubmissionResult(submissionId: initResponse.submissionId, landmarkId: landmarkId, mediaKind: mediaKind, s3Key: initResponse.s3Key)
            }

            updateStage(
                .preparingUpload,
                progress: 0.08,
                status: String(localized: "Combining your clips"),
                detail: String(localized: "Stitching \(videoURLs.count) clip(s) into one video.")
            )

            step = "Combine clips"
            code = "UPL-MERGE"
            let mergedURL = try await VideoMerger.mergeAndValidate(clipURLs: videoURLs, minimumDuration: minimumCombinedVideoDuration)

            defer { if !videoURLs.contains(mergedURL) { try? FileManager.default.removeItem(at: mergedURL) } }

            let mediaKind = MediaKind.video
            let filename = "\(label).mov"
            let contentType = "video/quicktime"

            let initRequest = InitSubmissionRequest(label: trimmedLabel, landmarkId: landmarkId, mediaKind: mediaKind, filename: filename, contentType: contentType, nonce: UUID().uuidString)

            updateStage(
                .preparingUpload,
                progress: 0.15,
                status: String(localized: "Preparing a secure upload"),
                detail: String(localized: "This should only take a moment.")
            )

            step = "Start upload"
            code = "UPL-INIT"
            let initResponse = try await initSubmission(initRequest, token: idToken)

            updateStage(
                .uploadingMedia,
                progress: 0.20,
                status: String(localized: "Uploading your landmark video"),
                detail: String(localized: "Videos can take a little longer. Keep LookSee open until the upload finishes.")
            )

            step = "Send media"
            code = "UPL-SEND"
            try await postToS3(presignedPost: initResponse.uploadUrl, contentType: contentType, videoURL: mergedURL, image: nil)

            var uploadedThumbKey: String? = nil
            if let thumbPost = initResponse.thumbnailUploadUrl,
               let thumbKey = initResponse.thumbnailS3Key,
               let thumbData = await extractFirstFrameJPEGData(from: mergedURL) {
                do {
                    try await postThumbnailToS3(presignedPost: thumbPost, jpegData: thumbData)
                    uploadedThumbKey = thumbKey
                } catch {
                    print("⚠️ [Thumbnail] First-frame upload skipped: \(error.localizedDescription)")
                }
            }

            updateStage(
                .finalizing,
                progress: 0.88,
                status: String(localized: "Saving your landmark"),
                detail: String(localized: "Your media is uploaded. We’re attaching its information and location.")
            )

            let completeRequest = CompleteSubmissionRequest(
                submissionId: initResponse.submissionId,
                s3Key: initResponse.s3Key,
                label: trimmedLabel,
                landmarkId: landmarkId,
                landmarkLabel: landmarkLabel,
                mediaKind: mediaKind,
                shortDescription: normalizedShortDescription,
                userDescription: normalizedUserDescription,
                latitude: latitude,
                longitude: longitude,
                horizontalAccuracy: horizontalAccuracy,
                altitude: altitude,
                verticalAccuracy: verticalAccuracy,
                thumbnailS3Key: uploadedThumbKey,
                nonce: UUID().uuidString
            )

            step = "Confirm upload"
            code = "UPL-SAVE"
            try await completeSubmission(completeRequest, token: idToken)

            updateStage(
                .complete,
                progress: 1,
                status: String(localized: "Landmark media uploaded"),
                detail: String(localized: "Your combined video was saved successfully.")
            )

            return PositiveSubmissionResult(submissionId: initResponse.submissionId, landmarkId: landmarkId, mediaKind: mediaKind, s3Key: initResponse.s3Key)

        } catch {
            let failure: LookSeeFailure
            if let validation = error as? UploadError {
                failure = LookSeeFailure(step: step, reason: validation.localizedDescription, code: code + "-VALIDATION")
            } else if let merge = error as? VideoMergeError {
                if case .exportFailed = merge {
                    failure = LookSeeFailure(step: step, reason: "Video export failed. Check available storage and try again.", code: "UPL-MERGE-EXPORT")
                } else {
                    failure = LookSeeFailure(step: step, reason: merge.localizedDescription, code: "UPL-MERGE-CLIPS")
                }
            } else {
                failure = LookSeeFailure.local(error, step, code)
            }
            updateStage(
                .failed,
                progress: progress,
                status: String(localized: "Upload couldn’t be completed"),
                detail: failure.localizedDescription
            )
            throw failure
        }
    }

    func reset() {
        guard !isUploading else { return }
        stage = .idle
        progress = 0
        status = String(localized: "Ready to upload")
        detail = String(localized: "Your landmark media has not been uploaded yet.")
    }

    // MARK: - Thumbnail Extraction Helpers

    private func extractFirstFrameJPEGData(from videoURL: URL) async -> Data? {
        await Task.detached(priority: .utility) {
            let asset = AVURLAsset(url: videoURL)
            let generator = AVAssetImageGenerator(asset: asset)
            generator.appliesPreferredTrackTransform = true
            generator.maximumSize = CGSize(width: 720, height: 720)
            do {
                let cgImage = try generator.copyCGImage(at: .zero, actualTime: nil)
                let uiImage = UIImage(cgImage: cgImage)
                return uiImage.jpegData(compressionQuality: 0.78)
            } catch {
                print("⚠️ [Thumbnail] Could not extract frame 0: \(error.localizedDescription)")
                return nil
            }
        }.value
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

    private func postThumbnailToS3(presignedPost: S3PresignedPost, jpegData: Data) async throws {
        guard let url = URL(string: presignedPost.url) else { throw UploadError.invalidURL }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = apiTimeout
        request.allowsCellularAccess = true
        request.allowsExpensiveNetworkAccess = true
        request.allowsConstrainedNetworkAccess = true

        let boundary = "Boundary-\(UUID().uuidString)"
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")

        var body = Data()
        for (key, value) in presignedPost.fields {
            body.append("--\(boundary)\r\n".data(using: .utf8)!)
            body.append("Content-Disposition: form-data; name=\"\(key)\"\r\n\r\n".data(using: .utf8)!)
            body.append("\(value)\r\n".data(using: .utf8)!)
        }
        body.append("--\(boundary)\r\n".data(using: .utf8)!)
        body.append("Content-Disposition: form-data; name=\"file\"; filename=\"thumbnail.jpg\"\r\n".data(using: .utf8)!)
        body.append("Content-Type: image/jpeg\r\n\r\n".data(using: .utf8)!)
        body.append(jpegData)
        body.append("\r\n".data(using: .utf8)!)
        body.append("--\(boundary)--\r\n".data(using: .utf8)!)

        let (responseData, response) = try await URLSession.shared.upload(for: request, from: body)
        try validateS3Response(response, data: responseData)
    }

    private func updateStage(_ newStage: PositiveUploadStage, progress newProgress: Double, status newStatus: String, detail newDetail: String) {
        stage = newStage
        self.progress = min(max(newProgress, 0), 1)
        self.status = newStatus
        self.detail = newDetail
    }

    private func getCognitoIDToken() async throws -> String {
        let session = try await Amplify.Auth.fetchAuthSession()
        guard session.isSignedIn else { throw UploadError.notSignedIn }
        guard let tokenProvider = session as? AuthCognitoTokensProvider else { throw UploadError.tokensUnavailable }
        let tokens = try tokenProvider.getCognitoTokens().get()
        return tokens.idToken
    }

    private func addAuthorizationHeader(to request: inout URLRequest) async throws {
        let idToken = try await getCognitoIDToken()
        request.setValue("Bearer \(idToken)", forHTTPHeaderField: "Authorization")
    }

    private func initSubmission(
        _ requestBody: InitSubmissionRequest,
        token: String,
        counterRetryCount: Int = 0,
        hasReattested: Bool = false
    ) async throws -> InitSubmissionResponse {
        await AppAttestGlobalLock.shared.acquire()
        var lockHeld = true
        func releaseLockIfNeeded() async {
            if lockHeld {
                lockHeld = false
                await AppAttestGlobalLock.shared.release()
            }
        }

        let data: Data
        let response: URLResponse
        do {
        let freshToken = (try? await getCognitoIDToken()) ?? token
        if AppAttestService.shared.currentKeyId == nil && !hasReattested {
            await AppAttestService.shared.reauthenticateAndRegisterDevice(idToken: freshToken)
        }

        let url = baseURL.appendingPathComponent("submissions").appendingPathComponent("init")
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = apiTimeout

        request.allowsCellularAccess = true
        request.allowsExpensiveNetworkAccess = true
        request.allowsConstrainedNetworkAccess = true

        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")

        request.setValue("Bearer \(freshToken)", forHTTPHeaderField: "Authorization")

        var activeRequest = requestBody
        if counterRetryCount > 0 || hasReattested {
            activeRequest = InitSubmissionRequest(
                label: requestBody.label,
                landmarkId: requestBody.landmarkId,
                mediaKind: requestBody.mediaKind,
                filename: requestBody.filename,
                contentType: requestBody.contentType,
                nonce: UUID().uuidString
            )
        }

        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let payload = try encoder.encode(activeRequest)
        request.httpBody = payload

        do {
            let assertion = try await AppAttestService.shared.generateAssertion(for: payload)
            if let keyId = AppAttestService.shared.currentKeyId {
                print("✅ [Upload Init] Hardware signature generated! Attaching headers.")
                request.setValue(keyId, forHTTPHeaderField: "X-LookSee-App-Attest-KeyId")
                request.setValue(assertion, forHTTPHeaderField: "X-LookSee-App-Attest")

                let hashString = Data(SHA256.hash(data: payload)).base64EncodedString()
                request.setValue(hashString, forHTTPHeaderField: "X-LookSee-App-Attest-Payload-Hash")
            } else {
                print("❌ [Upload Init] Hardware signature generated, but currentKeyId is missing from memory.")
            }
        } catch {
            print("❌ [Upload Init] FAILED to generate hardware signature: \(error.localizedDescription)")
        }

        (data, response) = try await URLSession.shared.data(for: request)

        if let httpResponse = response as? HTTPURLResponse, httpResponse.statusCode == 403 {
            let bodyString = String(data: data, encoding: .utf8) ?? ""

            let isKeyError = bodyString.contains("Key ID mismatch")
                || bodyString.contains("Device not registered")
                || bodyString.contains("signature missing")
                || bodyString.contains("Unrecognized device")

            if isKeyError && !hasReattested {
                print("⚠️ [Upload Init] Key ID Mismatch / Unregistered Device. Re-attesting device...")
                await AppAttestService.shared.reauthenticateAndRegisterDevice(idToken: freshToken)
                await releaseLockIfNeeded()
                try await Task.sleep(nanoseconds: 250_000_000)
                return try await initSubmission(
                    requestBody,
                    token: token,
                    counterRetryCount: 0,
                    hasReattested: true
                )
            }

            let isCounterError = bodyString.contains("Invalid hardware counter")
                || bodyString.contains("Replay attack detected")

            if isCounterError && counterRetryCount < counterFastForwardSteps.count {
                let steps = counterFastForwardSteps[counterRetryCount]
                print("⚠️ [Upload Init] Hardware counter behind backend (attempt \(counterRetryCount + 1)/\(counterFastForwardSteps.count)). Fast-forwarding by \(steps)...")
                await AppAttestService.shared.fastForwardCounter(steps: steps)
                await releaseLockIfNeeded()
                return try await initSubmission(
                    requestBody,
                    token: token,
                    counterRetryCount: counterRetryCount + 1,
                    hasReattested: hasReattested
                )
            }
        }

        await releaseLockIfNeeded()
        } catch {
            await releaseLockIfNeeded()
            throw error
        }
        try validateAPIResponse(response, data: data, step: "Start landmark media", code: "UPL-INIT")

        do {
            return try JSONDecoder().decode(InitSubmissionResponse.self, from: data)
        } catch {
            throw UploadError.invalidResponse
        }
    }

    private final class S3UploadProgressDelegate: NSObject, URLSessionTaskDelegate {
        let onProgress: @Sendable (Double) -> Void

        init(onProgress: @escaping @Sendable (Double) -> Void) {
            self.onProgress = onProgress
        }

        func urlSession(
            _ session: URLSession,
            task: URLSessionTask,
            didSendBodyData bytesSent: Int64,
            totalBytesSent: Int64,
            totalBytesExpectedToSend: Int64
        ) {
            guard totalBytesExpectedToSend > 0 else { return }
            let fraction = Double(totalBytesSent) / Double(totalBytesExpectedToSend)
            onProgress(min(max(fraction, 0), 1))
        }
    }

    private func postToS3(presignedPost: S3PresignedPost, contentType: String, videoURL: URL?, image: UIImage?) async throws {
        guard let url = URL(string: presignedPost.url) else { throw UploadError.invalidURL }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = mediaUploadTimeout

        request.allowsCellularAccess = true
        request.allowsExpensiveNetworkAccess = true
        request.allowsConstrainedNetworkAccess = true

        let boundary = "Boundary-\(UUID().uuidString)"
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")

        let tempBodyURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("s3_upload_\(UUID().uuidString).multipart")
        FileManager.default.createFile(atPath: tempBodyURL.path, contents: nil)
        defer { try? FileManager.default.removeItem(at: tempBodyURL) }

        let fields = presignedPost.fields
        try await Task.detached(priority: .userInitiated) {
            let outHandle = try FileHandle(forWritingTo: tempBodyURL)
            func writeString(_ s: String) throws {
                if let data = s.data(using: .utf8) {
                    try outHandle.write(contentsOf: data)
                }
            }

            do {
                for (key, value) in fields {
                    try writeString("--\(boundary)\r\n")
                    try writeString("Content-Disposition: form-data; name=\"\(key)\"\r\n\r\n")
                    try writeString("\(value)\r\n")
                }

                if let videoURL = videoURL {
                    guard FileManager.default.fileExists(atPath: videoURL.path) else { throw UploadError.missingFile }
                    let filename = videoURL.lastPathComponent
                    try writeString("--\(boundary)\r\n")
                    try writeString("Content-Disposition: form-data; name=\"file\"; filename=\"\(filename)\"\r\n")
                    try writeString("Content-Type: \(contentType)\r\n\r\n")

                    let inHandle = try FileHandle(forReadingFrom: videoURL)
                    defer { try? inHandle.close() }
                    let chunkSize = 1024 * 1024
                    while true {
                        let chunk: Data = try autoreleasepool {
                            try inHandle.read(upToCount: chunkSize) ?? Data()
                        }
                        if chunk.isEmpty { break }
                        try outHandle.write(contentsOf: chunk)
                    }
                    try writeString("\r\n")
                } else if let image = image {
                    guard let imageData = image.jpegData(compressionQuality: 0.9) else { throw UploadError.missingImageData }
                    try writeString("--\(boundary)\r\n")
                    try writeString("Content-Disposition: form-data; name=\"file\"; filename=\"photo.jpg\"\r\n")
                    try writeString("Content-Type: \(contentType)\r\n\r\n")
                    try outHandle.write(contentsOf: imageData)
                    try writeString("\r\n")
                } else {
                    throw UploadError.noMediaSelected
                }

                try writeString("--\(boundary)--\r\n")
                try outHandle.close()
            } catch {
                try? outHandle.close()
                throw error
            }
        }.value

        let delegate = S3UploadProgressDelegate { [weak self] fraction in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.progress = 0.20 + (fraction * 0.65)
            }
        }

        let (responseData, response) = try await URLSession.shared.upload(
            for: request,
            fromFile: tempBodyURL,
            delegate: delegate
        )
        try validateS3Response(response, data: responseData)
    }

    private func validateS3Response(_ response: URLResponse, data: Data? = nil) throws {
        guard let httpResponse = response as? HTTPURLResponse else { throw UploadError.invalidResponse }
        guard (200...299).contains(httpResponse.statusCode) else {
            if let data = data, let errorString = String(data: data, encoding: .utf8) {
                print("❌ S3 ERROR: \(errorString)")
            }
            throw LookSeeFailure.http(httpResponse.statusCode, "", "Send landmark media", "UPL-SEND", response: httpResponse)
        }
    }

    private func completeSubmission(
        _ requestBody: CompleteSubmissionRequest,
        token: String,
        counterRetryCount: Int = 0,
        hasReattested: Bool = false
    ) async throws {
        await AppAttestGlobalLock.shared.acquire()
        var lockHeld = true
        func releaseLockIfNeeded() async {
            if lockHeld {
                lockHeld = false
                await AppAttestGlobalLock.shared.release()
            }
        }

        let data: Data
        let response: URLResponse
        do {
        let url = baseURL.appendingPathComponent("submissions").appendingPathComponent("complete")
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = apiTimeout

        request.allowsCellularAccess = true
        request.allowsExpensiveNetworkAccess = true
        request.allowsConstrainedNetworkAccess = true

        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")

        let freshToken = (try? await getCognitoIDToken()) ?? token
        request.setValue("Bearer \(freshToken)", forHTTPHeaderField: "Authorization")

        var activeRequest = requestBody
        if counterRetryCount > 0 || hasReattested {
            activeRequest = CompleteSubmissionRequest(
                submissionId: requestBody.submissionId,
                s3Key: requestBody.s3Key,
                label: requestBody.label,
                landmarkId: requestBody.landmarkId,
                landmarkLabel: requestBody.landmarkLabel,
                mediaKind: requestBody.mediaKind,
                shortDescription: requestBody.shortDescription,
                userDescription: requestBody.userDescription,
                latitude: requestBody.latitude,
                longitude: requestBody.longitude,
                horizontalAccuracy: requestBody.horizontalAccuracy,
                altitude: requestBody.altitude,
                verticalAccuracy: requestBody.verticalAccuracy,
                thumbnailS3Key: requestBody.thumbnailS3Key,
                nonce: UUID().uuidString
            )
        }

        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let payload = try encoder.encode(activeRequest)
        request.httpBody = payload

        do {
            let assertion = try await AppAttestService.shared.generateAssertion(for: payload)
            if let keyId = AppAttestService.shared.currentKeyId {
                print("✅ [Upload Complete] Hardware signature generated! Attaching headers.")
                request.setValue(keyId, forHTTPHeaderField: "X-LookSee-App-Attest-KeyId")
                request.setValue(assertion, forHTTPHeaderField: "X-LookSee-App-Attest")

                let hashString = Data(SHA256.hash(data: payload)).base64EncodedString()
                request.setValue(hashString, forHTTPHeaderField: "X-LookSee-App-Attest-Payload-Hash")
            } else {
                print("❌ [Upload Complete] Hardware signature generated, but currentKeyId is missing from memory.")
            }
        } catch {
            print("❌ [Upload Complete] FAILED to generate hardware signature: \(error.localizedDescription)")
        }

        (data, response) = try await URLSession.shared.data(for: request)

        if let httpResponse = response as? HTTPURLResponse, httpResponse.statusCode == 403 {
            let bodyString = String(data: data, encoding: .utf8) ?? ""

            let isKeyError = bodyString.contains("Key ID mismatch")
                || bodyString.contains("Device not registered")
                || bodyString.contains("signature missing")
                || bodyString.contains("Unrecognized device")

            if isKeyError && !hasReattested {
                print("⚠️ [Upload Complete] Key ID Mismatch / Unregistered Device. Re-attesting device...")
                await AppAttestService.shared.reauthenticateAndRegisterDevice(idToken: freshToken)
                await releaseLockIfNeeded()
                try await Task.sleep(nanoseconds: 250_000_000)
                try await completeSubmission(
                    requestBody,
                    token: token,
                    counterRetryCount: 0,
                    hasReattested: true
                )
                return
            }

            let isCounterError = bodyString.contains("Invalid hardware counter")
                || bodyString.contains("Replay attack detected")

            if isCounterError && counterRetryCount < counterFastForwardSteps.count {
                let steps = counterFastForwardSteps[counterRetryCount]
                print("⚠️ [Upload Complete] Hardware counter behind backend. Fast-forwarding by \(steps)...")
                await AppAttestService.shared.fastForwardCounter(steps: steps)
                await releaseLockIfNeeded()
                try await completeSubmission(
                    requestBody,
                    token: token,
                    counterRetryCount: counterRetryCount + 1,
                    hasReattested: hasReattested
                )
                return
            }
        }

        await releaseLockIfNeeded()
        } catch {
            await releaseLockIfNeeded()
            throw error
        }
        try validateAPIResponse(response, data: data, step: "Confirm landmark media", code: "UPL-SAVE")
    }

    private func validateAPIResponse(_ response: URLResponse, data: Data, step: String, code: String) throws {
        guard let httpResponse = response as? HTTPURLResponse else { throw UploadError.invalidResponse }
        let bodyString = String(data: data, encoding: .utf8) ?? ""
        print("🌐 API Response [\(httpResponse.statusCode)]: \(bodyString)")
        guard (200...299).contains(httpResponse.statusCode) else {
            throw LookSeeFailure.http(httpResponse.statusCode, bodyString, step, code, response: httpResponse)
        }
    }
}
