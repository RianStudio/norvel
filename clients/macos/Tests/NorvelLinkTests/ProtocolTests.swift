import Foundation
import Testing
@testable import NorvelLink

@Test func distinguishesSecureConnectionCertificateAndNetworkFailures() {
    #expect(LinkError(transportCode: .secureConnectionFailed) == .secureConnectionFailed)
    #expect(LinkError(transportCode: .serverCertificateUntrusted) == .certificateRejected)
    #expect(LinkError(transportCode: .cancelled) == .certificateRejected)
    #expect(LinkError(transportCode: .networkConnectionLost) == .offline)
    #expect(LinkError(transportCode: .cannotConnectToHost) == .offline)
}

@Test func acceptsOnlyCanonicalPrivateDeviceOrigin() throws {
    let origin = try DeviceOrigin(" https://192.168.1.10:18443/ ")
    #expect(origin.host == "192.168.1.10")
    #expect(origin.url.absoluteString == "https://192.168.1.10:18443")
    #expect(throws: LinkError.invalidAddress) { try DeviceOrigin("https://192.168.01.10:18443") }
    #expect(throws: LinkError.invalidAddress) { try DeviceOrigin("https://public.example:18443") }
    #expect(throws: LinkError.invalidAddress) { try DeviceOrigin("https://100.64.0.1:18443") }
    #expect(throws: LinkError.invalidAddress) { try DeviceOrigin("http://192.168.1.10:18443") }
    #expect(throws: LinkError.invalidAddress) { try DeviceOrigin("https://192.168.1.10:18443/path") }
    #expect(throws: LinkError.invalidAddress) { try DeviceOrigin("https://192.168.1.10:18443?origin=other") }
    #expect(throws: LinkError.invalidAddress) { try DeviceOrigin("https://192.168.1.10:18443#fragment") }
}

@Test func bindsSuccessfulMemoryResponseToOutstandingRequest() throws {
    let fixture = Data(#"{"protocol_version":1,"ok":true,"request_id":"00000000-0000-4000-8000-000000000001","result":{"items":[],"next_cursor":null}}"#.utf8)
    let request = "00000000-0000-4000-8000-000000000001"
    let page: DeviceMemoryPage = try decodeReply(200, expected: 200, data: fixture, requestID: request)
    #expect(page.items.isEmpty)
    #expect(page.nextCursor == nil)
    #expect(throws: LinkError.invalidResponse) {
        let _: DeviceMemoryPage = try decodeReply(200, expected: 200, data: fixture, requestID: "different")
    }
}

@Test func rejectsAnInvalidRequestIDOnMemoryErrors() throws {
    let current = "10000000-0000-4000-8000-000000000001"
    func decodeConflict(_ id: Any) throws -> DeviceMemoryPage {
        let body = try JSONSerialization.data(withJSONObject: [
            "protocol_version": 1, "ok": false, "request_id": id, "error": ["code": "CONFLICT"]
        ])
        return try decodeReply(409, expected: 200, data: body, requestID: current)
    }
    #expect(throws: LinkError.rejected("CONFLICT")) { try decodeConflict(current) }
    #expect(throws: LinkError.invalidResponse) { try decodeConflict("10000000-0000-4000-8000-000000000002") }
    #expect(throws: LinkError.invalidResponse) { try decodeConflict(NSNull()) }
    #expect(throws: LinkError.invalidResponse) { try decodeConflict(12) }
}

@Test func preservesRevocationWithoutAcceptingAnErrorEnvelopeAsSuccess() throws {
    let fixture = Data(#"{"protocol_version":1,"ok":false,"error":{"code":"REVOKED"}}"#.utf8)
    #expect(throws: LinkError.rejected("REVOKED")) {
        let _: DeviceStatus = try decodeReply(403, expected: 200, data: fixture)
    }
    #expect(throws: LinkError.rejected("REVOKED")) {
        let _: DeviceMemoryPage = try decodeReply(403, expected: 200, data: fixture,
                                                  requestID: "10000000-0000-4000-8000-000000000001")
    }
    #expect(throws: LinkError.invalidResponse) {
        let _: DeviceStatus = try decodeReply(200, expected: 200, data: fixture)
    }
}

@Test func acceptsOnlyFortyThreeBase64URLCredentialBytes() {
    #expect(isShortSecret(String(repeating: "z", count: 42) + "_"))
    #expect(!isShortSecret(String(repeating: "z", count: 42) + ":"))
    #expect(!isShortSecret(String(repeating: "z", count: 42) + "é"))
}

@Test func encodesTheSameNormalizedMutationForTheSameTicket() throws {
    let request = "00000000-0000-4000-8000-000000000001"
    let mutation = try #require(MemoryMutation.draft(" \nSynthetic memory / test\n "))
    let body = try mutation.body(id: request)
    #expect(body == (try mutation.body(id: request)))
    let envelope = try #require(JSONSerialization.jsonObject(with: body) as? [String: Any])
    #expect(envelope["request_id"] as? String == request)
    #expect((envelope["payload"] as? [String: String])?["content"] == "Synthetic memory / test")
    #expect(MemoryMutation.draft("\n ") == nil)
    #expect(MemoryMutation.draft(String(repeating: "é", count: 2048)) != nil)
    #expect(MemoryMutation.draft(String(repeating: "é", count: 2049)) == nil)
    #expect(MemoryMutation.draft(String(repeating: "\u{01}", count: 4096)) == nil)
}

@Test func receiptValidatesDeletionTargetAndAllowsReplayAfterRecordWasDeleted() throws {
    let record = "00000000-0000-4000-8000-000000000001"
    let other = "00000000-0000-4000-8000-000000000002"
    let fixture = Data(#"{"memory_id":"00000000-0000-4000-8000-000000000001","revision":1,"committed_at":2,"state":"deleted"}"#.utf8)
    let receipt = try JSONDecoder().decode(MemoryReceipt.self, from: fixture)
    #expect(receipt.matches(.delete(record)))
    #expect(!receipt.matches(.delete(other)))
    #expect(receipt.matches(.create("Synthetic memory")))
    let missingTime = MemoryReceipt(id: record, revision: 1, committedAt: 0, state: .deleted)
    #expect(!missingTime.matches(.delete(record)))
    let present = MemoryReceipt(id: record, revision: 1, committedAt: 2, state: .present)
    #expect(!present.matches(.delete(record)))
}

@MainActor
@Test func reviewSurvivesNewSessionAndPreventsOverwritingExistingMarker() throws {
    let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    defer { try? FileManager.default.removeItem(at: directory) }
    let review = MutationReview(directory: directory)
    #expect(!DeviceSession(review: review).requiresReview)
    try review.record()
    let session = DeviceSession(review: review)
    #expect(session.requiresReview)
    #expect(!session.canRetryMutation)
    session.completeReview()
    #expect(review.isRequired)
    #expect(throws: CocoaError.self) { try review.record() }
    #expect(try Data(contentsOf: directory.appending(path: "memory-review")) == Data([1]))
    try review.clear()
    #expect(!DeviceSession(review: review).requiresReview)
    let unexpectedDirectory = directory.appending(path: "memory-review", directoryHint: .isDirectory)
    try FileManager.default.createDirectory(at: unexpectedDirectory, withIntermediateDirectories: false)
    #expect(throws: POSIXError.self) { try review.clear() }
    #expect(review.isRequired)
}
