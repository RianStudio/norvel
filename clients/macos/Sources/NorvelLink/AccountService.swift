import Foundation

enum DeviceConfirmation: Decodable, Equatable {
    case pending, expired, confirmed(Date)

    private enum Keys: String, CodingKey { case state, confirmedAt = "confirmed_at" }
    private enum State: String, Decodable { case pending, expired, confirmed }

    init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: Keys.self)
        switch try fields.decode(State.self, forKey: .state) {
        case .pending: self = .pending
        case .expired: self = .expired
        case .confirmed: self = .confirmed(try fields.decode(Date.self, forKey: .confirmedAt))
        }
    }
}

struct AccountDevice: Decodable, Identifiable, Equatable {
    let id: UUID
    let name: String
    let online: Bool
    let lastSeen: Date?

    let canRequestConfirmation: Bool?
    let confirmation: DeviceConfirmation?

    enum CodingKeys: String, CodingKey {
        case id, name, online, confirmation, lastSeen = "last_seen", canRequestConfirmation = "can_request_confirmation"
    }
}

enum AccountError: Error, Equatable {
    case invalidReply, http(Int)
}

private final class AccountRedirectPolicy: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

@MainActor
final class AccountService {
    static func origin(_ raw: String) -> URL? {
        guard var parts = URLComponents(string: raw), parts.scheme == "https",
              let host = parts.host, !host.isEmpty, parts.user == nil, parts.password == nil,
              parts.query == nil, parts.fragment == nil, ["", "/"].contains(parts.percentEncodedPath),
              parts.port.map({ (1...65535).contains($0) }) ?? true else { return nil }
        parts.path = ""
        return parts.url
    }

    private let origin: URL
    private let redirectPolicy = AccountRedirectPolicy()
    private let session: URLSession
    private var csrf = ""
    private var closed = false
    private(set) var memoryIdentity: AccountMemoryIdentity?
    private struct LoginReply: Decodable { let csrf: String }
    private struct Directory: Decodable { let devices: [AccountDevice] }
    private struct EmptyReply: Decodable {}

    init(origin: URL) {
        self.origin = origin
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.urlCredentialStorage = nil
        config.timeoutIntervalForResource = 8
        session = URLSession(configuration: config, delegate: redirectPolicy, delegateQueue: nil)
    }

    func login(username: String, password: String) async throws {
        let initial: LoginReply = try await request("session")
        csrf = initial.csrf
        let result: LoginReply = try await request("login", form: ["username": username, "password": password])
        csrf = result.csrf
        memoryIdentity = AccountMemoryIdentity()
    }

    func devices() async throws -> [AccountDevice] {
        let directory: Directory = try await request("devices")
        return directory.devices
    }

    func detail(_ id: UUID, requestConfirmation: Bool = false) async throws -> AccountDevice {
        let path = "devices/" + id.uuidString.lowercased()
        let result: AccountDevice = requestConfirmation
            ? try await request(path + "/confirm", form: [:])
            : try await request(path)
        guard result.id == id else { throw AccountError.invalidReply }
        return result
    }

    func logout() async throws {
        let _: EmptyReply = try await request("logout", form: [:])
    }

    func close() {
        closed = true
        memoryIdentity = nil
        session.invalidateAndCancel()
    }

    func request<T: Decodable>(_ path: String, form: [String: String]? = nil) async throws -> T {
        let payload = try form.map { try JSONEncoder().encode($0) }
        let (_, body) = try await transfer(path, payload: payload, binary: false)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .custom { decoder in
            let value = try decoder.singleValueContainer().decode(String.self)
            if let date = try? Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse(value) { return date }
            return try Date.ISO8601FormatStyle().parse(value)
        }
        try Task.checkCancellation()
        return try decoder.decode(T.self, from: body)
    }

    func transfer(_ path: String, payload: Data?, binary: Bool) async throws -> (Int, Data) {
        guard !closed else { throw CancellationError() }
        let url = origin.appendingPathComponent("v1/account/" + path)
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        let mime = binary ? "application/octet-stream" : "application/json"
        request.setValue(mime, forHTTPHeaderField: "Accept")
        if let payload {
            request.httpMethod = "POST"
            request.httpBody = payload
            request.setValue(mime, forHTTPHeaderField: "Content-Type")
            request.setValue(origin.absoluteString, forHTTPHeaderField: "Origin")
            request.setValue(csrf, forHTTPHeaderField: "X-CSRFToken")
        }
        let (bytes, response) = try await session.bytes(for: request, delegate: redirectPolicy)
        defer { bytes.task.cancel() }
        guard let http = response as? HTTPURLResponse, http.url == url else { throw AccountError.invalidReply }
        guard http.statusCode == 200 || (binary && http.statusCode == 202) else { throw AccountError.http(http.statusCode) }
        if binary && payload == nil && http.statusCode == 200 && http.mimeType != mime { throw AccountError.invalidReply }
        let limit = binary ? 512 * 1024 : 256 * 1024
        guard http.expectedContentLength <= limit else { throw AccountError.invalidReply }
        var body = Data()
        for try await byte in bytes {
            guard body.count < limit else { throw AccountError.invalidReply }
            body.append(byte)
        }
        try Task.checkCancellation()
        guard !closed else { throw CancellationError() }
        return (http.statusCode, body)
    }
}
