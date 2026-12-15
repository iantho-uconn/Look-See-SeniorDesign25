import Foundation
import SwiftUI
import UIKit

// Store only display-safe fields. Never serialize response text or NSError.userInfo.
nonisolated struct LookSeeFailure: LocalizedError, Sendable {
    let step: String
    let reason: String
    let code: String
    var requestID: String? = nil
    var blocked = false
    var summary: String { "\(step) — \(reason)" }
    var errorDescription: String? { "\(summary) [\(code)]" }

    private var displayStage: String {
        if code.hasPrefix("UPL-INIT-") { return "Upload initialization" }
        if code.hasPrefix("UPL-SAVE-") { return "Upload confirmation" }
        if code.hasPrefix("UPL-SEND-") { return "Media transfer" }
        return step
    }

    var report: String {
        let app = Bundle.main
        let version = app.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
        let build = app.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?"
        var lines = [reason, "Stage: \(displayStage)", "Code: \(code)",
                     "UTC: \(Date().ISO8601Format())", "App: LookSee \(version) (\(build))"]
        if let requestID { lines.append("Request ID: \(requestID)") }
        return lines.joined(separator: "\n")
    }

    private static func submissionConflict(_ values: [String]) -> (tag: String, reason: String)? {
        for value in values {
            switch value {
            case "STATE_CHANGED", "Upload state changed. Retry with a fresh upload.":
                return ("STATE_CHANGED", "The upload changed while LookSee was saving it. Refresh your landmarks and check upload history before starting a new upload.")
            case "LANDMARK_GONE", "Landmark no longer exists. Upload completion is blocked.":
                return ("LANDMARK_GONE", "This landmark no longer exists. Refresh My Landmarks and choose an available landmark.")
            case "OWNER_CHANGED", "Landmark ownership changed. Upload completion is blocked.":
                return ("OWNER_CHANGED", "The landmark changed owners. Check who manages it before sending more media.")
            case "LEGACY_UPLOAD", "This upload predates the deletion safeguards. Start a fresh upload.":
                return ("LEGACY_UPLOAD", "This upload started under an older version of LookSee. Keep your original media and start a new upload.")
            case "NO_BINDING", "Submission has no landmark binding. Start a fresh upload.":
                return ("NO_BINDING", "This upload has no linked landmark. Keep your media and start a new upload for the intended landmark.")
            case "ID_MISMATCH", "landmarkId does not match upload initialization.":
                return ("ID_MISMATCH", "The selected landmark differs from the one this upload started with. Check the landmark before starting again.")
            case "BUCKET_CHANGED", "Submission bucket changed. Start a fresh upload.":
                return ("BUCKET_CHANGED", "The storage destination changed. Keep the original media and start a new upload.")
            default: continue
            }
        }
        return nil
    }

    private static func uploadReason(_ status: Int, _ values: [String]) -> (tag: String, reason: String)? {
        for value in values {
            switch (status, value) {
            case (409, "MODERATION"), (409, "This landmark is rejected or under manual review. Please resolve or appeal it before uploading new media."), (409, "This landmark is rejected or under manual review. Upload completion is blocked."):
                return ("MODERATION", "This landmark was rejected or is under review. Open My Landmarks to check its status and appeal options.")
            case (409, "RECEIPT_REVIEW"), (409, "Upload receipt needs review."):
                return ("RECEIPT_REVIEW", "LookSee needs to verify the upload receipt. Keep the original media and share the error details with support before retrying.")
            case (409, "PROCESSING_REVIEW"), (409, "Upload processing state needs review. Completion was not changed."):
                return ("PROCESSING_REVIEW", "LookSee could not confirm the processing status. The completion record is unchanged. Check upload history before retrying.")
            case (409, "BINDING_REVIEW"), (409, "Upload binding needs review."):
                return ("BINDING_REVIEW", "LookSee needs to verify which landmark this upload belongs to. Keep your media and send the error details to support.")
            case (409, "MEDIA_REVIEW"), (409, "Submission media type requires review"):
                return ("MEDIA_REVIEW", "LookSee needs to verify whether this submission is a photo or video. Keep the original and send the error details to support.")
            case (409, "AUTH_SNAPSHOT"), (409, "Upload authorization snapshot is required."):
                return ("AUTH_SNAPSHOT", "LookSee could not verify the saved upload permissions. Refresh your account and check your access to this landmark.")
            case (409, "REFERENCE_CHANGED"), (409, "Upload changed. Refresh before retrying."):
                return ("REFERENCE_CHANGED", "The reference upload changed. Refresh the landmark before retrying.")
            case (403, "SUBSCRIPTION"), (403, "ERR_SUBSCRIPTION_EXPIRED"):
                return ("SUBSCRIPTION", "Your subscription has expired. Check your plan in Settings before retrying.")
            case (400, "EMPTY_FILE"), (400, "Uploaded S3 object is empty."), (400, "Uploaded S3 object is empty"):
                return ("EMPTY_FILE", "The uploaded file was empty. Check that your original media opens before uploading again.")
            case (400, "FILE_MISSING"), (400, "Uploaded S3 object was not found"):
                return ("FILE_MISSING", "LookSee could not find the transferred file. Keep the original and check upload history before retrying.")
            case (404, "SUBMISSION_MISSING"), (404, "Submission not found. Start a fresh upload."), (404, "Submission not found"):
                return ("SUBMISSION_MISSING", "LookSee could not find this submission. Keep your media and start a new upload.")
            case (403, "DEVICE"), (403, "Forbidden: Device verification failed."):
                return ("DEVICE", "Device verification failed. Reopen LookSee and try again.")
            default: continue
            }
        }
        return nil
    }

    static func http(_ status: Int, _ body: String, _ step: String, _ prefix: String,
                     response: HTTPURLResponse? = nil) -> Self {
        let json = (try? JSONSerialization.jsonObject(with: Data(body.utf8))) as? [String: Any]
        let deletion = "Landmark deletion has been requested. Uploads are blocked."
        let fields = ["code", "errorCode", "error", "message"].compactMap { json?[$0] as? String }
        let values = fields + [body]
        let transfer = prefix.hasSuffix("-SEND")
        let finish = prefix.hasSuffix("-SAVE")
        let upload = prefix.hasPrefix("UPL-") || prefix.hasPrefix("NEG-")
        let reason: String
        let tag: String
        if status == 409 && values.contains(deletion) {
            reason = "Deletion was requested for this landmark. New uploads are blocked."
            tag = "DELETION"
        } else if status == 409 && values.contains(where: { ["DUPLICATE_SUBMISSION", "Submission already exists", "Submission already exists."].contains($0) }) {
            reason = "This submission already exists. Check upload history before sending it again."
            tag = "DUPLICATE"
        } else if status == 409, prefix == "UPL-INIT" || prefix == "UPL-SAVE",
                  let match = submissionConflict(values) {
            reason = match.reason
            tag = match.tag
        } else if upload, !transfer, let match = uploadReason(status, values) {
            reason = match.reason
            tag = match.tag
        } else if status == 403 && ["Key ID mismatch", "Device not registered", "signature missing", "Unrecognized device", "Invalid hardware counter", "Replay attack detected"].contains(where: { body.contains($0) }) {
            reason = "Device verification failed. Reopen LookSee and try again."
            tag = "DEVICE"
        } else {
            tag = "HTTP"
            switch status {
            case 400, 422:
                reason = transfer ? "Storage rejected the transfer. Check the file and request a new upload link."
                    : "The service rejected the submitted information. Check the required fields."
            case 401 where transfer: reason = "Storage couldn’t authorize this transfer. Retry to request a new link."
            case 401: reason = "The service couldn’t verify your sign-in. Sign in again."
            case 403 where transfer: reason = "Storage rejected the upload link. Retry to request a new link."
            case 403 where prefix.hasPrefix("MODEL-"): reason = "The download was refused. Refresh nearby models to request a new link."
            case 403: reason = "Access was denied. Check your account permissions."
            case 404: reason = "The requested item or service couldn’t be found. Refresh and try again."
            case 408, 504: reason = "The request timed out. Check your connection."
            case 409 where upload: reason = "The server reported a conflict. Check upload history before retrying. Keep your original media."
            case 409: reason = "The server reported a conflict. Refresh the current information before trying again."
            case 413: reason = "The request was too large. Reduce the size and try again."
            case 415: reason = "This format isn’t supported. Choose another file."
            case 429: reason = "Too many requests. Wait a moment before trying again."
            case 500...599: reason = "The service hit a problem. Wait a moment before trying again."
            default: reason = "The service couldn’t complete this request. Try again later."
            }
        }
        // Prefer the Lambda invocation ID for CloudWatch, when available.
        let invocation = (json?["requestId"] as? String).flatMap { UUID(uuidString: $0)?.uuidString }
        let reference = invocation ?? ["x-amzn-requestid", "x-amz-request-id", "x-request-id"]
            .compactMap { response?.value(forHTTPHeaderField: $0) }
            .first { UUID(uuidString: $0) != nil || $0.range(of: "^[A-Z0-9]{16}$", options: .regularExpression) != nil }
        let hint = finish && status != 409 && tag == "HTTP" ? " Check upload history before resending." : ""
        // Preserve the queue's original deletion gate, including its exact error key.
        return Self(step: step, reason: reason + hint, code: "\(prefix)-\(status)-\(tag)",
                    requestID: reference, blocked: prefix.hasPrefix("UPL-") && !transfer && status == 409 && json?["error"] as? String == deletion)
    }

    static func local(_ error: Error, _ step: String, _ prefix: String) -> Self {
        if let known = error as? Self { return known }
        var reason = "The operation couldn’t finish. Try again and share this code if it continues."
        var tag = "UNKNOWN"
        if (error as NSError).domain == "LookSee.HardNegativeDeviceVerification" {
            reason = "Device verification didn’t finish. Reopen LookSee before retrying."
            tag = "DEVICE"
        } else if let network = error as? URLError {
            tag = "NET\(network.code.rawValue)"
            switch network.code {
            case .notConnectedToInternet: reason = "You’re offline. Reconnect before trying again."
            case .timedOut: reason = "The request timed out. Check your connection."
            case .networkConnectionLost: reason = "The connection dropped. Reconnect before trying again."
            case .badServerResponse: reason = "The service returned an unreadable response. Try again shortly."
            case .cancelled: reason = "The request was cancelled."
            case .fileDoesNotExist: reason = "The saved file is missing. Check the original recording."
            default: reason = "Couldn’t reach the service. Check your connection and try again."
            }
        } else if error is DecodingError {
            reason = "LookSee couldn’t read the service response. Report this code if it continues."
            tag = "DECODE"
        } else if error is CancellationError {
            reason = "The request was cancelled."
            tag = "CANCELLED"
        } else if let file = error as? CocoaError {
            tag = "FILE-\(file.code.rawValue)"
            switch file.code {
            case .fileWriteOutOfSpace: reason = "Free up space on this device before trying again."
            case .fileReadNoSuchFile: reason = "The saved file is missing. Check the original recording."
            default: reason = "LookSee couldn’t prepare the data. Try again."
            }
        }
        if prefix.hasSuffix("-SAVE") { reason += " Check upload history before resending." }
        return Self(step: step, reason: reason, code: "\(prefix)-\(tag)")
    }
}

// Parse only the labeled fields we generate. Older saved reports remain readable.
nonisolated struct UploadReportFields {
    let stage: String
    let code: String
    let date: Date
    let app: String
    let request: String?
    let simulated: Bool
    var http: String? {
        let parts = code.split(separator: "-")
        guard parts.count >= 4, let value = Int(parts[2]), (100...599).contains(value) else { return nil }
        return String(value)
    }

    init?(_ report: String) {
        let lines = report.components(separatedBy: "\n")
        func field(_ prefix: String) -> String? {
            lines.first(where: { $0.hasPrefix(prefix) }).map { String($0.dropFirst(prefix.count)) }
        }
        guard let stage = field("Stage: "), let code = field("Code: "),
              let timestamp = field("UTC: "), let date = ISO8601DateFormatter().date(from: timestamp),
              let app = field("App: ") else { return nil }
        self.stage = stage
        self.code = code
        self.date = date
        self.app = app
        request = field("Request ID: ")
        simulated = lines.first == "SIMULATED • LOCAL TEST"
    }
}

struct UploadFailureDetails: View {
    let report: String
    @State private var expanded = false
    @State private var copied = false

    private func row(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).foregroundStyle(.secondary).font(.caption)
            Text(value).font(.footnote.monospacedDigit()).textSelection(.enabled)
                .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Button {
                expanded.toggle()
            } label: {
                Label(expanded ? "Hide technical details" : "View technical details",
                      systemImage: expanded ? "chevron.up" : "chevron.down")
            }
            if expanded {
                Divider()
                if let info = UploadReportFields(report) {
                    if info.simulated { Text("SIMULATED • LOCAL TEST").foregroundStyle(.secondary) }
                    row("Stage", info.stage)
                    if let status = info.http { row("HTTP status", status) }
                    row("Error code", info.code)
                    row("Local time", info.date.formatted(.dateTime.month().day().year().hour().minute().second().timeZone()))
                    row("App version", info.app)
                    if let id = info.request {
                        row("Request ID", id.count > 16 ? String(id.prefix(8)) + "…" + String(id.suffix(4)) : id)
                    }
                } else {
                    Text(report).font(.caption.monospaced()).textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Button {
                    UIPasteboard.general.string = report
                    copied = true
                } label: {
                    Label(copied ? "Copied" : "Copy error details", systemImage: copied ? "checkmark" : "doc.on.doc")
                }
            }
        }
        .font(.caption.bold())
        .buttonStyle(.borderless)
        .onChange(of: report) { _, _ in copied = false; expanded = false }
    }
}
