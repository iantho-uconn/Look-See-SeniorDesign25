#if DEBUG
import SwiftUI
import Foundation

struct LookSeeErrorSimulator: View {
    private enum Scenario: String, CaseIterable {
        case conflict = "409 · Unknown conflict"
        case conflict0 = "409 · Upload state changed"
        case conflict1 = "409 · Landmark removed"
        case conflict2 = "409 · Owner changed"
        case conflict3 = "409 · Older upload"
        case conflict4 = "409 · Missing landmark link"
        case conflict5 = "409 · Landmark mismatch"
        case conflict6 = "409 · Storage changed"
        case sample781 = "409 · Landmark review"
        case sample1013 = "409 · Review at confirmation"
        case sample1023 = "409 · Receipt review"
        case sample1030 = "409 · Processing review"
        case sample1193 = "409 · Landmark link review"
        case sample435 = "409 · Media type review"
        case sample201 = "409 · Reference authorization"
        case sample152 = "409 · Reference changed"
        case sample763 = "403 · Expired subscription"
        case sample1040 = "400 · Empty file"
        case sample1043 = "400 · File missing"
        case sample994 = "404 · Submission missing"
        case sample725 = "403 · Device check failed"
        case duplicate = "409 · Duplicate submission"
        case deletion = "409 · Deletion requested"
        case invalid = "400 · Invalid request"
        case auth = "401 · Sign-in"
        case denied = "403 · Access denied"
        case device = "403 · Device verification"
        case missing = "404 · Missing item"
        case size = "413 · File too large"
        case format = "415 · Unsupported format"
        case limit = "429 · Rate limit"
        case server = "500 · Server error"
        case unavailable = "503 · Service unavailable"
        case storage = "403 · S3 transfer"
        case reference = "500 · Reference video"
        case model = "403 · Model download"
        case timeout = "Network timeout"
        case offline = "Offline"
        case dropped = "Connection lost"

        func makeFailure(confirm: Bool) -> LookSeeFailure {
            let step = confirm ? "Confirm landmark media" : "Start landmark media"
            let prefix = confirm ? "UPL-SAVE" : "UPL-INIT"
            func http(_ status: Int, _ body: String = "", at name: String? = nil,
                      code: String? = nil) -> LookSeeFailure {
                // Construct an in-memory response only. No request is sent.
                let response = URL(string: "https://example.invalid").flatMap { url in
                    HTTPURLResponse(url: url, statusCode: status, httpVersion: nil,
                                    headerFields: ["x-amzn-requestid": UUID().uuidString])
                }
                return LookSeeFailure.http(status, body, name ?? step, code ?? prefix, response: response)
            }
            switch self {
            case .conflict: return http(409, #"{"error":"PRIVATE_TEST_MARKER"}"#)
            case .conflict0: return http(409, #"{"error":"Upload state changed. Retry with a fresh upload."}"#, at: "Confirm landmark media", code: "UPL-SAVE")
            case .conflict1: return http(409, #"{"error":"Landmark no longer exists. Upload completion is blocked."}"#, at: "Confirm landmark media", code: "UPL-SAVE")
            case .conflict2: return http(409, #"{"error":"Landmark ownership changed. Upload completion is blocked."}"#, at: "Confirm landmark media", code: "UPL-SAVE")
            case .conflict3: return http(409, #"{"error":"This upload predates the deletion safeguards. Start a fresh upload."}"#, at: "Confirm landmark media", code: "UPL-SAVE")
            case .conflict4: return http(409, #"{"error":"Submission has no landmark binding. Start a fresh upload."}"#, at: "Confirm landmark media", code: "UPL-SAVE")
            case .conflict5: return http(409, #"{"error":"landmarkId does not match upload initialization."}"#, at: "Confirm landmark media", code: "UPL-SAVE")
            case .conflict6: return http(409, #"{"error":"Submission bucket changed. Start a fresh upload."}"#, at: "Confirm landmark media", code: "UPL-SAVE")
            case .sample781: return http(409, #"{"error": "This landmark is rejected or under manual review. Please resolve or appeal it before uploading new media."}"#, at: "Start upload", code: "UPL-INIT")
            case .sample1013: return http(409, #"{"error": "This landmark is rejected or under manual review. Upload completion is blocked."}"#, at: "Confirm upload", code: "UPL-SAVE")
            case .sample1023: return http(409, #"{"error": "Upload receipt needs review."}"#, at: "Confirm upload", code: "UPL-SAVE")
            case .sample1030: return http(409, #"{"error": "Upload processing state needs review. Completion was not changed."}"#, at: "Confirm upload", code: "UPL-SAVE")
            case .sample1193: return http(409, #"{"error": "Upload binding needs review."}"#, at: "Confirm upload", code: "UPL-SAVE")
            case .sample435: return http(409, #"{"error": "Submission media type requires review"}"#, at: "Confirm upload", code: "UPL-SAVE")
            case .sample201: return http(409, #"{"error": "Upload authorization snapshot is required."}"#, at: "Start reference video", code: "NEG-INIT")
            case .sample152: return http(409, #"{"error": "Upload changed. Refresh before retrying."}"#, at: "Confirm reference video", code: "NEG-SAVE")
            case .sample763: return http(403, #"{"error": "ERR_SUBSCRIPTION_EXPIRED"}"#, at: "Start upload", code: "UPL-INIT")
            case .sample1040: return http(400, #"{"error": "Uploaded S3 object is empty."}"#, at: "Confirm upload", code: "UPL-SAVE")
            case .sample1043: return http(400, #"{"error": "Uploaded S3 object was not found"}"#, at: "Confirm upload", code: "UPL-SAVE")
            case .sample994: return http(404, #"{"error": "Submission not found. Start a fresh upload."}"#, at: "Confirm upload", code: "UPL-SAVE")
            case .sample725: return http(403, #"{"error": "Forbidden: Device verification failed."}"#, at: "Start upload", code: "UPL-INIT")
            case .duplicate: return http(409, #"{"code":"DUPLICATE_SUBMISSION"}"#)
            case .deletion: return http(409, #"{"error":"Landmark deletion has been requested. Uploads are blocked."}"#)
            case .invalid: return http(400)
            case .auth: return http(401)
            case .denied: return http(403)
            case .device: return http(403, "Device not registered")
            case .missing: return http(404)
            case .size: return http(413)
            case .format: return http(415)
            case .limit: return http(429)
            case .server: return http(500)
            case .unavailable: return http(503)
            case .storage: return http(403, at: "Send landmark media", code: "UPL-SEND")
            case .reference: return http(500, at: "Confirm reference video", code: "NEG-SAVE")
            case .model: return http(403, at: "Download recognition model", code: "MODEL-FILE")
            case .timeout: return .local(URLError(.timedOut), step, prefix)
            case .offline: return .local(URLError(.notConnectedToInternet), step, prefix)
            case .dropped: return .local(URLError(.networkConnectionLost), step, prefix)
            }
        }

        var fixedStage: Bool {
            switch self {
            case .conflict, .duplicate, .deletion, .invalid, .auth, .denied, .device,
                 .missing, .size, .format, .limit, .server, .unavailable, .timeout, .offline, .dropped:
                return false
            default: return true
            }
        }
    }

    private struct Sample {
        let failure: LookSeeFailure
        let report: String
        let context: String
        let model: Bool

        init(_ choice: Scenario, confirm: Bool) {
            let value = choice.makeFailure(confirm: confirm)
            let note = value.code.hasPrefix("NEG-") ? "Main upload succeeded. Reference video failed. " : ""
            failure = value
            context = note
            model = choice == .model
            report = "SIMULATED • LOCAL TEST\n" + note + value.report
        }
    }

    @State private var scenario = Scenario.conflict
    @State private var confirm = false
    @State private var sample = Sample(.conflict, confirm: false)

    var body: some View {
        Form {
            Section {
                Picker("Scenario", selection: $scenario) {
                    ForEach(Scenario.allCases, id: \.rawValue) { item in
                        Text(item.rawValue).tag(item)
                    }
                }
                .pickerStyle(.menu)
                if !scenario.fixedStage {
                    Picker("Stage", selection: $confirm) {
                        Text("Start upload").tag(false)
                        Text("Confirm upload").tag(true)
                    }
                    .pickerStyle(.segmented)
                }
            } footer: {
                Text("Local preview only. Request IDs are simulated. Your upload queue and token balance stay unchanged.")
            }

            Section(sample.model ? "Model preview" : "Pending uploads preview") {
                VStack(alignment: .leading, spacing: 10) {
                    Label(sample.model ? "Recognition model" : "Yellowfin Tang",
                          systemImage: sample.model ? "cube" : "video.fill").font(.headline)
                    Label(sample.model ? "Download failed" : (sample.failure.blocked ? "Upload blocked" : "Upload failed"),
                          systemImage: "exclamationmark.triangle.fill")
                        .foregroundStyle(.red).font(.subheadline.bold())
                    Text(sample.context + sample.failure.reason)
                        .foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    UploadFailureDetails(report: sample.report).id(sample.report)
                }
                .padding(.vertical, 6)
            }
        }
        .navigationTitle("Error Simulator")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: scenario) { _, choice in sample = Sample(choice, confirm: confirm) }
        .onChange(of: confirm) { _, value in sample = Sample(scenario, confirm: value) }
    }
}
#endif
