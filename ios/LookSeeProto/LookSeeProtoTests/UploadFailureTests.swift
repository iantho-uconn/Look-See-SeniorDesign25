import Foundation
import Testing
@testable import LookSeeProto

struct UploadFailureTests {
    @Test func unknownConflictDoesNotInventACause() {
        let error = LookSeeFailure.http(409, #"{"error":"https://example.org/a?token=SECRET"}"#, "Start upload", "UPL-INIT")
        #expect(error.code == "UPL-INIT-409-HTTP")
        #expect(!error.blocked)
        #expect(!error.report.contains("SECRET"))
        #expect(!error.report.contains("already exists"))
        #expect(!error.report.contains("remove"))
    }

    @Test func preserveQueueDeletionPolicy() {
        let body = #"{"error":"Landmark deletion has been requested. Uploads are blocked."}"#
        #expect(LookSeeFailure.http(409, body, "Confirm upload", "UPL-SAVE").blocked)
        #expect(!LookSeeFailure.http(409, body, "Confirm reference", "NEG-SAVE").blocked)
        #expect(!LookSeeFailure.http(403, body, "Confirm upload", "UPL-SAVE").blocked)
    }

    @Test func duplicateHasDistinctReason() {
        let error = LookSeeFailure.http(409, #"{"code":"DUPLICATE_SUBMISSION"}"#, "Start upload", "UPL-INIT")
        #expect(error.code == "UPL-INIT-409-DUPLICATE")
        #expect(!error.blocked)
    }

    @Test func distinguishPermissionAndSession() {
        let auth = LookSeeFailure.http(401, "secret", "Start", "UPL-INIT")
        let storage = LookSeeFailure.http(403, "<html>secret</html>", "Send", "UPL-SEND")
        #expect(auth.code.contains("401"))
        #expect(storage.reason.contains("Storage"))
        #expect(!storage.report.contains("secret"))
    }

    @Test func preserveRequestID() throws {
        let id = UUID().uuidString
        let url = try #require(URL(string: "https://example.org"))
        let response = HTTPURLResponse(url: url, statusCode: 500, httpVersion: nil, headerFields: ["x-amzn-requestid": id])
        let error = LookSeeFailure.http(500, "", "Confirm upload", "UPL-SAVE", response: response)
        #expect(error.report.contains(id))
        #expect(error.reason.contains("history"))
    }

    @Test func offlineAndTimeoutDiffer() {
        let a = LookSeeFailure.local(URLError(.notConnectedToInternet), "Send", "UPL-SEND")
        let b = LookSeeFailure.local(URLError(.timedOut), "Send", "UPL-SEND")
        #expect(a.code != b.code)
        #expect(a.reason != b.reason)
    }
}

extension UploadFailureTests {
    @Test func reportPreservesFullIdentifierAndStage() throws {
        let id = UUID().uuidString
        let failure = LookSeeFailure(step: "Confirm upload", reason: "Conflict", code: "UPL-SAVE-409-HTTP", requestID: id)
        let report = "SIMULATED • LOCAL TEST\n" + failure.report
        let fields = try #require(UploadReportFields(report))
        #expect(fields.simulated)
        #expect(fields.http == "409")
        #expect(fields.stage == "Upload confirmation")
        #expect(fields.request == id)
        #expect(report.contains("UTC: "))
        #expect(report.contains(id))
    }

    @Test func offlineReportHasNoHTTPStatus() throws {
        let error = LookSeeFailure.local(URLError(.notConnectedToInternet), "Send", "UPL-SEND")
        let fields = try #require(UploadReportFields(error.report))
        #expect(fields.http == nil)
        #expect(fields.request == nil)
        #expect(!fields.simulated)
    }

    @Test func legacyReportUsesPlainTextFallback() {
        let legacy = UploadReportFields("Start upload — Conflict\nUPL-INIT-409-HTTP")
        #expect(legacy == nil)
    }
}

extension UploadFailureTests {
    @Test func knownSubmissionConflicts() {
        let cases = [
            ("STATE_CHANGED", "Upload state changed. Retry with a fresh upload."),
            ("LANDMARK_GONE", "Landmark no longer exists. Upload completion is blocked."),
            ("OWNER_CHANGED", "Landmark ownership changed. Upload completion is blocked."),
            ("LEGACY_UPLOAD", "This upload predates the deletion safeguards. Start a fresh upload."),
            ("NO_BINDING", "Submission has no landmark binding. Start a fresh upload."),
            ("ID_MISMATCH", "landmarkId does not match upload initialization."),
            ("BUCKET_CHANGED", "Submission bucket changed. Start a fresh upload."),
        ]
        for (tag, message) in cases {
            for body in ["{\"error\":\"\(message)\"}", "{\"errorCode\":\"\(tag)\"}"] {
                let failure = LookSeeFailure.http(409, body, "Confirm", "UPL-SAVE")
                #expect(failure.code == "UPL-SAVE-409-" + tag)
                #expect(!failure.blocked)
                #expect(LookSeeFailure.http(409, body, "Send", "UPL-SEND").code == "UPL-SEND-409-HTTP")
            }
        }
    }

    @Test func lambdaRequestIDIsValidated() {
        let id = UUID().uuidString
        let valid = LookSeeFailure.http(409, "{\"requestId\":\"\(id)\"}", "Confirm", "UPL-SAVE")
        #expect(valid.requestID == id)
        let bad = LookSeeFailure.http(409, #"{"requestId":"PRIVATE_TEST_MARKER"}"#, "Confirm", "UPL-SAVE")
        #expect(!bad.report.contains("PRIVATE_TEST_MARKER"))
    }
}

extension UploadFailureTests {
    @Test func deployedUploadResponses() {
        let fixtures: [(Int, String, String, String)] = [
            (409, #"{"error": "This landmark is rejected or under manual review. Please resolve or appeal it before uploading new media."}"#, "UPL-INIT", "MODERATION"),
            (409, #"{"error": "This landmark is rejected or under manual review. Upload completion is blocked."}"#, "UPL-SAVE", "MODERATION"),
            (409, #"{"error": "Upload receipt needs review."}"#, "UPL-SAVE", "RECEIPT_REVIEW"),
            (409, #"{"error": "Upload processing state needs review. Completion was not changed."}"#, "UPL-SAVE", "PROCESSING_REVIEW"),
            (409, #"{"error": "Upload binding needs review."}"#, "UPL-SAVE", "BINDING_REVIEW"),
            (409, #"{"error": "Submission media type requires review"}"#, "UPL-SAVE", "MEDIA_REVIEW"),
            (409, #"{"error": "Upload authorization snapshot is required."}"#, "NEG-INIT", "AUTH_SNAPSHOT"),
            (409, #"{"error": "Upload changed. Refresh before retrying."}"#, "NEG-SAVE", "REFERENCE_CHANGED"),
            (403, #"{"error": "ERR_SUBSCRIPTION_EXPIRED"}"#, "UPL-INIT", "SUBSCRIPTION"),
            (400, #"{"error": "Uploaded S3 object is empty."}"#, "UPL-SAVE", "EMPTY_FILE"),
            (400, #"{"error": "Uploaded S3 object was not found"}"#, "UPL-SAVE", "FILE_MISSING"),
            (404, #"{"error": "Submission not found. Start a fresh upload."}"#, "UPL-SAVE", "SUBMISSION_MISSING"),
            (403, #"{"error": "Forbidden: Device verification failed."}"#, "UPL-INIT", "DEVICE"),
        ]
        for (status, body, prefix, tag) in fixtures {
            let failure = LookSeeFailure.http(status, body, "Upload", prefix)
            #expect(failure.code == "\(prefix)-\(status)-\(tag)")
            #expect(!failure.blocked)
            #expect(!failure.report.contains(body))
        }
    }

    @Test func reviewReasonIsScopedToUploads() {
        let body = #"{"error":"Upload receipt needs review."}"#
        for prefix in ["UPL-SEND", "LANDMARK", "MODEL-FILE"] {
            let failure = LookSeeFailure.http(409, body, "Check", prefix)
            #expect(failure.code == "\(prefix)-409-HTTP")
        }
    }
}
