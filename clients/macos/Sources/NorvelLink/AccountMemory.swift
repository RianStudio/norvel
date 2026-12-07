import CryptoKit
import Foundation

private extension Data {
    var memoryBase64: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

struct AccountMemoryIdentity {
    private let key = Curve25519.KeyAgreement.PrivateKey()
    private let suite = HPKE.Ciphersuite(kem: .Curve25519_HKDF_SHA256, kdf: .HKDF_SHA256, aead: .AES_GCM_128)
    var publicKey: String { key.publicKey.rawRepresentation.memoryBase64 }

    private func peer(_ encoded: String) throws -> Curve25519.KeyAgreement.PublicKey {
        let base64 = encoded.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        guard encoded.utf8.count == 43, let raw = Data(base64Encoded: base64 + "="),
              raw.count == 32, raw.memoryBase64 == encoded else { throw AccountError.invalidReply }
        return try .init(rawRepresentation: raw)
    }

    func seal(_ body: Data, peer encoded: String, info: Data) throws -> Data {
        var sender = try HPKE.Sender(recipientKey: peer(encoded), ciphersuite: suite, info: info, authenticatedBy: key)
        return sender.encapsulatedKey + (try sender.seal(body))
    }

    func open(_ packet: Data, peer encoded: String, info: Data) throws -> Data {
        guard packet.count > 48 else { throw AccountError.invalidReply }
        var receiver = try HPKE.Recipient(privateKey: key, ciphersuite: suite, info: info,
                                          encapsulatedKey: packet.prefix(32), authenticatedBy: peer(encoded))
        return try receiver.open(packet.dropFirst(32))
    }
}

struct AccountMemoryAccess: Decodable, Equatable {
    let id: UUID
    let deviceID: UUID
    let scopes: Set<String>
    let deviceKey: String
    let clientKey: String

    enum CodingKeys: String, CodingKey {
        case id, scopes, deviceID = "device_id", deviceKey = "device_key", clientKey = "client_key"
    }
}

extension AccountService {
    func openMemory(device: UUID) async throws -> AccountMemoryAccess {
        struct Opened: Decodable { let id: UUID; let device_id: UUID }
        guard let identity = memoryIdentity else { throw AccountError.invalidReply }
        let opened: Opened = try await request("devices/" + device.uuidString.lowercased() + "/memory-access", form: [:])
        guard opened.device_id == device else { throw AccountError.invalidReply }
        let access: AccountMemoryAccess = try await request("memory-access/" + opened.id.uuidString.lowercased() + "/key",
                                                           form: ["key": identity.publicKey])
        guard access.deviceID == device, access.id == opened.id, access.clientKey == identity.publicKey,
              access.scopes == ["memory:read", "memory:write", "memory:delete"] else { throw AccountError.invalidReply }
        return access
    }

    func verifyMemory(_ access: AccountMemoryAccess) async throws {
        let current: AccountMemoryAccess = try await request("memory-access/" + access.id.uuidString.lowercased())
        guard current == access else { throw AccountError.invalidReply }
    }

    func memoryList(_ access: AccountMemoryAccess, cursor: String?) async throws -> DeviceMemoryPage {
        if let cursor, !isCursor(cursor) { throw AccountError.invalidReply }
        let page: DeviceMemoryPage = try await memoryCall(access, operation: "memory.list",
                                                         payload: ListParameters(limit: 10, cursor: cursor))
        return try page.checked(limit: 10, cursor: cursor)
    }

    func memoryDetail(_ access: AccountMemoryAccess, id: String) async throws -> DeviceMemory {
        guard isIdentifier(id) else { throw AccountError.invalidReply }
        let record: DeviceMemory = try await memoryCall(access, operation: "memory.get", payload: DetailParameters(id: id))
        guard record.id == id, record.isValid else { throw AccountError.invalidReply }
        return record
    }

    func prepareMemory(_ access: AccountMemoryAccess, mutation: MemoryMutation) async throws -> String {
        let prepared: MutationPreparation = try await memoryCall(
            access, operation: "memory.prepare", payload: PrepareParameters(operation: mutation.operation)
        )
        guard isIdentifier(prepared.id), prepared.expiresAt > 0 else { throw AccountError.invalidReply }
        return prepared.id
    }

    func commitMemory(_ access: AccountMemoryAccess, mutation: MemoryMutation, id: String) async throws -> MemoryReceipt {
        guard isIdentifier(id) else { throw AccountError.invalidReply }
        let receipt: MemoryReceipt = try await memoryExchange(access, id: id, plain: mutation.body(id: id))
        guard receipt.matches(mutation) else { throw AccountError.invalidReply }
        return receipt
    }

    private func memoryCall<Payload: Encodable, Result: Decodable>(
        _ access: AccountMemoryAccess, operation: String, payload: Payload
    ) async throws -> Result {
        let id = UUID().uuidString.lowercased()
        let plain = try JSONEncoder().encode(MemoryRequest(requestID: id, operation: operation, payload: payload))
        return try await memoryExchange(access, id: id, plain: plain)
    }

    private func memoryExchange<Result: Decodable>(_ access: AccountMemoryAccess, id: String, plain: Data) async throws -> Result {
        guard let identity = memoryIdentity, identity.publicKey == access.clientKey else { throw AccountError.invalidReply }
        let exchange = UUID().uuidString.lowercased()
        let grant = access.id.uuidString.lowercased()
        let route = "memory-access/" + grant + "/exchange/" + exchange
        let prefix = "norvel-account-memory-v1/" + access.deviceID.uuidString.lowercased() + "/" + grant + "/" + exchange + "/"
        let packet = try identity.seal(plain, peer: access.deviceKey, info: Data((prefix + "request").utf8))
        let (accepted, _) = try await transfer(route, payload: packet, binary: true)
        guard accepted == 202 else { throw AccountError.invalidReply }
        let deadline = ContinuousClock.now + .seconds(60)
        while ContinuousClock.now < deadline {
            let (status, data) = try await transfer(route, payload: nil, binary: true)
            if status == 200 {
                let decoded = try identity.open(data, peer: access.deviceKey, info: Data((prefix + "response").utf8))
                guard decoded.count > 2 else { throw AccountError.invalidReply }
                let code = Int(decoded[0]) * 256 + Int(decoded[1])
                return try decodeReply(code, expected: 200, data: Data(decoded.dropFirst(2)), requestID: id)
            }
            try await Task.sleep(for: .milliseconds(900))
        }
        throw URLError(.timedOut)
    }
}
