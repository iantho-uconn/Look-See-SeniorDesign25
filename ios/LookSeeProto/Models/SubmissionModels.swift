//
//  SubmissionModels.swift
//  LookSeeProto
//
//  Created by Ian Thompson on 2/15/26.
//  Updated to include upload metadata (location + descriptions + userEmail + landmark tracking + thumbnail).
//

import Foundation

// 🚀 NEW: Parses the AWS Presigned POST dictionary
struct S3PresignedPost: Codable {
    let url: String
    let fields: [String: String]
}

enum MediaKind: String, Codable {
    case video
    case photo
}

struct InitSubmissionRequest: Codable {
    let label: String
    let landmarkId: String?     // 🚀 THE FIX: This tells AWS to use the existing S3 folder!
    let mediaKind: MediaKind
    let filename: String
    let contentType: String
    let nonce: String // 🚀 FIX: Injects a unique ID so retries never trigger a 403 Replay Attack
}

struct InitSubmissionResponse: Codable {
    let submissionId: String
    let uploadUrl: S3PresignedPost // 🚀 CHANGED from String
    let s3Key: String
    let thumbnailUploadUrl: S3PresignedPost?
    let thumbnailS3Key: String?
    let thumbnailUrl: String?
}

// Sent on /submissions/complete after POST upload succeeds.
struct CompleteSubmissionRequest: Codable {
    let submissionId: String
    let s3Key: String

    let label: String
    let landmarkId: String?
    let landmarkLabel: String?
    let mediaKind: MediaKind

    let shortDescription: String?
    let userDescription: String?

    let latitude: Double?
    let longitude: Double?
    let horizontalAccuracy: Double?
    let altitude: Double?
    let verticalAccuracy: Double?
    let thumbnailS3Key: String?
    let nonce: String // 🚀 FIX: Injects a unique ID so retries never trigger a 403 Replay Attack
}

// Returned locally after the positive submission has completed.
// This is not decoded directly from the backend.
struct PositiveSubmissionResult {
    let submissionId: String
    let landmarkId: String?
    let mediaKind: MediaKind
    let s3Key: String
}
