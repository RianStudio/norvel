import Foundation

public enum LinkError: Error, Equatable, Sendable {
    case invalidAddress, invalidCertificate, certificateRejected, secureConnectionFailed, offline, invalidResponse
    case rejected(String)

    init(transportCode: URLError.Code) {
        switch transportCode {
        case .cancelled, .userCancelledAuthentication, .serverCertificateHasBadDate,
             .serverCertificateUntrusted, .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid:
            self = .certificateRejected
        case .secureConnectionFailed:
            self = .secureConnectionFailed
        default:
            self = .offline
        }
    }
}

extension LinkError: LocalizedError {
    public var errorDescription: String? {
        switch self {
        case .invalidAddress:
            "Enter the LAN HTTPS address shown on the device."
        case .invalidCertificate:
            "Please select a valid device leaf certificate file."
        case .certificateRejected:
            "Device certificate verification failed. Check the address and certificate."
        case .secureConnectionFailed:
            "Could not establish a secure connection. Check your network, device service, and certificate."
        case .offline, .rejected("SERVICE_STOPPED"):
            "Device unreachable. Check local network permissions, connection, and the device service."
        case .rejected("REVOKED"), .rejected("SESSION_EXPIRED"), .rejected("UNAUTHENTICATED"):
            "Device authorization was revoked or the session expired. Please pair again."
        case .rejected("PAIRING_EXPIRED"):
            "Pairing expired. Start pairing again on Android."
        case .rejected("DEVICE_LOCKED"):
            "Unlock the Android device and try again."
        case .rejected("FORBIDDEN"):
            "The device has not granted permission for this memory operation."
        case .rejected("NOT_FOUND"):
            "This memory is no longer available. Refresh the list."
        case .rejected("KEY_UNAVAILABLE"), .rejected("STORAGE_UNAVAILABLE"):
            "The Android device is temporarily unable to access memories."
        case .rejected("RATE_LIMITED"):
            "Too many requests. Please wait and try again."
        default:
            "The device returned an unusable response. Please reconnect and try again."
        }
    }
}

public struct PairingChallenge: Decodable, Sendable {
    public let deviceID: String
    public let clientID: String
    public let verification: String
    fileprivate let claim: String

    enum CodingKeys: String, CodingKey {
        case deviceID = "device_id", clientID = "client_id", verification, claim
    }
}

public struct DeviceGrant: Sendable {
    fileprivate let token: String
    public let scopes: Set<String>
    public var canReadMemories: Bool { scopes.contains("memory:read") }
    public var canWriteMemories: Bool { scopes.contains("memory:write") }
    public var canDeleteMemories: Bool { scopes.contains("memory:delete") }
}

public struct DeviceStatus: Decodable, Equatable, Sendable {
    public let deviceID: String
    public let clientID: String
    let state: String

    enum CodingKeys: String, CodingKey {
        case deviceID = "device_id", clientID = "client_id", state
    }
}

public struct DeviceMemory: Decodable, Identifiable, Equatable, Sendable {
    public let id: String
    public let content: String
    public let sourceKind: String
    public let sourceID: String
    public let createdAt: Int64
    public let updatedAt: Int64
    public let revision: Int

    enum CodingKeys: String, CodingKey {
        case id = "memory_id", content, sourceKind = "source_kind", sourceID = "source_id"
        case createdAt = "created_at", updatedAt = "updated_at", revision
    }

    var isValid: Bool {
        isIdentifier(id) && isIdentifier(sourceID) && ["device", "client"].contains(sourceKind) &&
        createdAt > 0 && updatedAt >= createdAt && revision > 0 && content.utf8.count <= 4096 &&
        !content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}

public struct DeviceMemoryPage: Decodable, Sendable {
    public let items: [DeviceMemory]
    public let nextCursor: String?

    enum CodingKeys: String, CodingKey { case items, nextCursor = "next_cursor" }
}

extension DeviceMemoryPage {
    func checked(limit: Int, cursor: String?) throws -> Self {
        guard items.count <= limit, Set(items.map(\.id)).count == items.count, items.allSatisfy(\.isValid),
              nextCursor.map({ isCursor($0) && $0 != cursor && !items.isEmpty }) ?? true else {
            throw LinkError.invalidResponse
        }
        return self
    }
}

public struct MemoryReceipt: Decodable, Equatable, Sendable {
    public enum State: String, Decodable, Sendable { case present, deleted }

    public let id: String
    public let revision: Int
    public let committedAt: Int64
    public let state: State

    enum CodingKeys: String, CodingKey { case id = "memory_id", revision, committedAt = "committed_at", state }

    func matches(_ mutation: MemoryMutation) -> Bool {
        guard isIdentifier(id), revision > 0, committedAt > 0 else { return false }
        if case let .delete(target) = mutation { return id == target && state == .deleted }
        return true
    }
}

enum MemoryMutation: Sendable {
    case create(String)
    case delete(String)

    var operation: String {
        switch self {
        case .create: "memory.create"
        case .delete: "memory.delete"
        }
    }

    func isAllowed(by grant: DeviceGrant) -> Bool {
        switch self {
        case .create: grant.canWriteMemories
        case .delete: grant.canDeleteMemories
        }
    }

    static func draft(_ text: String) -> Self? {
        let content = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...4096).contains(content.utf8.count) else { return nil }
        let mutation = Self.create(content)
        // A v1 request ID always has the same encoded length.
        guard (try? mutation.body(id: "00000000-0000-0000-0000-000000000000")) != nil else { return nil }
        return mutation
    }

    func body(id: String) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        let data: Data
        switch self {
        case let .create(content):
            data = try encoder.encode(MemoryRequest(requestID: id, operation: operation, payload: CreateParameters(content: content)))
        case let .delete(target):
            guard isIdentifier(target) else { throw LinkError.invalidResponse }
            data = try encoder.encode(MemoryRequest(requestID: id, operation: operation, payload: DetailParameters(id: target)))
        }
        guard data.count <= 16 * 1024 else { throw LinkError.rejected("PAYLOAD_TOO_LARGE") }
        return data
    }
}

public final class DeviceClient: Sendable {
    private let origin: DeviceOrigin
    private let session: URLSession
    private let delegate: DeviceTrustDelegate
    private static let pageSize = 10

    public init(origin: DeviceOrigin, leaf: DeviceLeaf) throws {
        _ = try leaf.trust(host: origin.host)
        self.origin = origin
        delegate = DeviceTrustDelegate(origin: origin, leaf: leaf)
        session = URLSession(configuration: DeviceTrustDelegate.configuration(), delegate: delegate, delegateQueue: nil)
    }

    deinit { session.invalidateAndCancel() }

    public func close() { session.invalidateAndCancel() }

    public func beginPairing(code: String) async throws -> PairingChallenge {
        let (status, data) = try await post("pairing/request", authorization: "Pairing", secret: code)
        let challenge: PairingChallenge = try decodeReply(status, expected: 201, data: data)
        guard isIdentifier(challenge.deviceID), isIdentifier(challenge.clientID),
              challenge.verification.utf8.count == 6, challenge.verification.utf8.allSatisfy({ (48...57).contains($0) }),
              isShortSecret(challenge.claim) else { throw LinkError.invalidResponse }
        return challenge
    }

    public func claim(_ challenge: PairingChallenge) async throws -> DeviceGrant? {
        let (status, data) = try await post("pairing/claim", authorization: "Claim", secret: challenge.claim)
        if status == 202 {
            let pending: PendingReply = try decodeReply(status, expected: 202, data: data)
            guard pending.state == "pending" else { throw LinkError.invalidResponse }
            return nil
        }
        let result: GrantReply = try decodeReply(status, expected: 200, data: data)
        let scopes = Set(result.scopes)
        guard isShortSecret(result.token), scopes.count == result.scopes.count, scopes.contains("device:read"),
              scopes.isSubset(of: ["device:read", "memory:read", "memory:write", "memory:delete"]) else {
            throw LinkError.invalidResponse
        }
        return DeviceGrant(token: result.token, scopes: scopes)
    }

    public func status(grant: DeviceGrant, challenge: PairingChallenge) async throws -> DeviceStatus {
        let (status, data) = try await post("device/status", authorization: "Bearer", secret: grant.token)
        let device: DeviceStatus = try decodeReply(status, expected: 200, data: data)
        guard device.deviceID == challenge.deviceID, device.clientID == challenge.clientID, device.state == "ready" else {
            throw LinkError.invalidResponse
        }
        return device
    }

    public func list(grant: DeviceGrant, cursor: String? = nil) async throws -> DeviceMemoryPage {
        guard grant.canReadMemories else { throw LinkError.rejected("FORBIDDEN") }
        if let cursor, !isCursor(cursor) { throw LinkError.invalidResponse }
        let page: DeviceMemoryPage = try await memoryRequest(
            grant: grant, operation: "memory.list", payload: ListParameters(limit: Self.pageSize, cursor: cursor)
        )
        return try page.checked(limit: Self.pageSize, cursor: cursor)
    }

    public func detail(grant: DeviceGrant, id: String) async throws -> DeviceMemory {
        guard grant.canReadMemories else { throw LinkError.rejected("FORBIDDEN") }
        guard isIdentifier(id) else { throw LinkError.invalidResponse }
        let record: DeviceMemory = try await memoryRequest(grant: grant, operation: "memory.get", payload: DetailParameters(id: id))
        guard record.id == id, record.isValid else { throw LinkError.invalidResponse }
        return record
    }

    func prepare(grant: DeviceGrant, mutation: MemoryMutation) async throws -> String {
        guard mutation.isAllowed(by: grant) else { throw LinkError.rejected("FORBIDDEN") }
        let preparation: MutationPreparation = try await memoryRequest(
            grant: grant, operation: "memory.prepare", payload: PrepareParameters(operation: mutation.operation)
        )
        guard isIdentifier(preparation.id), preparation.expiresAt > 0 else { throw LinkError.invalidResponse }
        return preparation.id
    }

    func mutate(grant: DeviceGrant, mutation: MemoryMutation, id: String) async throws -> MemoryReceipt {
        guard mutation.isAllowed(by: grant) else { throw LinkError.rejected("FORBIDDEN") }
        guard isIdentifier(id) else { throw LinkError.invalidResponse }
        let (status, data) = try await post("memory", authorization: "Bearer", secret: grant.token, body: mutation.body(id: id))
        let receipt: MemoryReceipt = try decodeReply(status, expected: 200, data: data, requestID: id)
        guard receipt.matches(mutation) else { throw LinkError.invalidResponse }
        return receipt
    }

    private func memoryRequest<Payload: Encodable, Result: Decodable>(
        grant: DeviceGrant, operation: String, payload: Payload
    ) async throws -> Result {
        let request = MemoryRequest(requestID: UUID().uuidString.lowercased(), operation: operation, payload: payload)
        let data = try JSONEncoder().encode(request)
        let (status, response) = try await post("memory", authorization: "Bearer", secret: grant.token, body: data)
        return try decodeReply(status, expected: 200, data: response, requestID: request.requestID)
    }

    private func post(_ path: String, authorization: String, secret: String, body: Data? = nil) async throws -> (Int, Data) {
        guard isShortSecret(secret) else { throw LinkError.invalidResponse }
        let end = origin.url.appendingPathComponent("api/v1/\(path)")
        var request = URLRequest(url: end, cachePolicy: .reloadIgnoringLocalCacheData)
        request.httpMethod = "POST"
        request.httpBody = body ?? Data()
        request.httpShouldHandleCookies = false
        request.setValue(origin.url.absoluteString, forHTTPHeaderField: "Origin")
        request.setValue("\(authorization) \(secret)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("close", forHTTPHeaderField: "Connection")
        if body != nil { request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        let limit = body == nil ? 16 * 1024 : 256 * 1024
        do {
            let (bytes, response) = try await session.bytes(for: request, delegate: delegate)
            guard let http = response as? HTTPURLResponse, http.url == end,
                  http.expectedContentLength <= Int64(limit) else {
                bytes.task.cancel()
                throw LinkError.invalidResponse
            }
            var received = Data()
            for try await byte in bytes {
                if received.count == limit {
                    bytes.task.cancel()
                    throw LinkError.invalidResponse
                }
                received.append(byte)
            }
            return (http.statusCode, received)
        } catch let failure as URLError {
            try Task.checkCancellation()
            throw LinkError(transportCode: failure.code)
        }
    }
}

func isShortSecret(_ value: String) -> Bool {
    value.utf8.count == 43 && value.utf8.allSatisfy {
        (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || $0 == 45 || $0 == 95
    }
}

func isIdentifier(_ value: String) -> Bool {
    UUID(uuidString: value)?.uuidString.lowercased() == value
}

func isCursor(_ value: String) -> Bool { !value.isEmpty && value.utf8.count <= 1024 }

private struct PendingReply: Decodable { let state: String }
private struct GrantReply: Decodable { let token: String; let scopes: [String] }
struct ListParameters: Encodable { let limit: Int; let cursor: String? }
private struct CreateParameters: Encodable { let content: String }
struct PrepareParameters: Encodable { let operation: String }

struct MutationPreparation: Decodable {
    let id: String
    let expiresAt: Int64

    enum CodingKeys: String, CodingKey { case id = "mutation_request_id", expiresAt = "expires_at" }
}

struct DetailParameters: Encodable {
    let id: String
    enum CodingKeys: String, CodingKey { case id = "memory_id" }
}

struct MemoryRequest<Payload: Encodable>: Encodable {
    let version = 1
    let requestID: String
    let operation: String
    let payload: Payload

    enum CodingKeys: String, CodingKey { case version = "protocol_version", requestID = "request_id", operation, payload }
}

private struct ReplyHeader: Decodable {
    struct Fault: Decodable { let code: String }
    let version: Int
    let ok: Bool
    let requestID: String?
    let error: Fault?

    enum CodingKeys: String, CodingKey { case version = "protocol_version", ok, requestID = "request_id", error }

    init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        version = try fields.decode(Int.self, forKey: .version)
        ok = try fields.decode(Bool.self, forKey: .ok)
        requestID = fields.contains(.requestID) ? try fields.decode(String.self, forKey: .requestID) : nil
        error = try fields.decodeIfPresent(Fault.self, forKey: .error)
    }
}

private struct ResultBody<Value: Decodable>: Decodable { let result: Value }

func decodeReply<Value: Decodable>(_ status: Int, expected: Int, data: Data, requestID: String? = nil) throws -> Value {
    let decoder = JSONDecoder()
    guard let header = try? decoder.decode(ReplyHeader.self, from: data), header.version == 1,
          header.ok == (200...299).contains(status) else { throw LinkError.invalidResponse }
    if !header.ok {
        guard let code = header.error?.code,
              code.utf8.count <= 48, !code.isEmpty,
              code.utf8.allSatisfy({ (65...90).contains($0) || (48...57).contains($0) || $0 == 95 }),
              header.requestID == nil || header.requestID == requestID else { throw LinkError.invalidResponse }
        throw LinkError.rejected(code)
    }
    guard status == expected, header.error == nil, header.requestID == requestID,
          let body = try? decoder.decode(ResultBody<Value>.self, from: data) else { throw LinkError.invalidResponse }
    return body.result
}
