import CFNetwork
import CryptoKit
import Foundation
import Network
import Security
import X509

public struct DeviceOrigin: Equatable, Sendable {
    public let host: String
    public let url: URL

    public init(_ text: String) throws {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let expression = #"^https://([0-9]{1,3}(?:\.[0-9]{1,3}){3}):18443/?$"#
        guard let match = value.range(of: expression, options: .regularExpression), match == (value.startIndex..<value.endIndex),
              let components = URLComponents(string: value), let host = components.host else {
            throw LinkError.invalidAddress
        }
        let pieces = host.split(separator: ".", omittingEmptySubsequences: false)
        let octets = pieces.compactMap { UInt8($0) }
        guard octets.count == 4, octets.map(String.init).joined(separator: ".") == host,
              octets[0] == 10 || (octets[0] == 172 && (16...31).contains(octets[1])) ||
                (octets[0] == 192 && octets[1] == 168),
              let url = URL(string: "https://\(host):18443") else {
            throw LinkError.invalidAddress
        }
        self.host = host
        self.url = url
    }
}

public struct DeviceLeaf: Sendable {
    private let der: Data
    private let addresses: [Data]
    private static let maximumSize = 16_384

    public var fingerprint: String {
        SHA256.hash(data: der).map { String(format: "%02X", $0) }.joined(separator: ":")
    }

    public init(contentsOf url: URL) throws {
        guard url.isFileURL else { throw LinkError.invalidCertificate }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        try self.init(encoded: file.read(upToCount: Self.maximumSize + 1) ?? Data())
    }

    public init(encoded: Data) throws {
        guard !encoded.isEmpty, encoded.count <= Self.maximumSize else { throw LinkError.invalidCertificate }
        let plain = SecCertificateCreateWithData(nil, encoded as CFData)
        let certificate: SecCertificate
        if let plain, SecCertificateCopyData(plain) as Data == encoded {
            certificate = plain
        } else {
            let begin = "-----BEGIN CERTIFICATE-----"
            let end = "-----END CERTIFICATE-----"
            guard let text = String(data: encoded, encoding: .ascii)?.trimmingCharacters(in: .whitespacesAndNewlines),
                  text.hasPrefix(begin), text.hasSuffix(end),
                  let decoded = Data(base64Encoded: text.dropFirst(begin.count).dropLast(end.count)
                    .filter { !$0.isWhitespace }),
                  let parsed = SecCertificateCreateWithData(nil, decoded as CFData),
                  SecCertificateCopyData(parsed) as Data == decoded else {
                throw LinkError.invalidCertificate
            }
            certificate = parsed
        }
        guard Self.isCurrent(certificate) else {
            throw LinkError.invalidCertificate
        }
        do {
            let extensions = try Certificate(certificate).extensions
            if case .isCertificateAuthority = try extensions.basicConstraints {
                throw LinkError.invalidCertificate
            }
            addresses = try extensions.subjectAlternativeNames?.compactMap { name in
                guard case let .ipAddress(ip) = name else { return nil }
                return Data(ip.bytes)
            } ?? []
        } catch {
            throw LinkError.invalidCertificate
        }
        der = SecCertificateCopyData(certificate) as Data
    }

    func trust(host: String, serverTrust: SecTrust? = nil) throws -> SecTrust {
        guard let certificate = SecCertificateCreateWithData(nil, der as CFData), Self.isCurrent(certificate),
              let address = IPv4Address(host), addresses.contains(address.rawValue) else {
            throw LinkError.certificateRejected
        }

        let policy = SecPolicyCreateSSL(true, host as CFString)
        var trust: SecTrust?
        if let serverTrust {
            guard SecTrustSetPolicies(serverTrust, policy) == errSecSuccess else {
                throw LinkError.certificateRejected
            }
            trust = serverTrust
        } else if SecTrustCreateWithCertificates(certificate, policy, &trust) != errSecSuccess {
            throw LinkError.certificateRejected
        }
        guard let trust, SecTrustSetNetworkFetchAllowed(trust, false) == errSecSuccess,
              SecTrustSetAnchorCertificates(trust, [certificate] as CFArray) == errSecSuccess,
              SecTrustSetAnchorCertificatesOnly(trust, true) == errSecSuccess,
              let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
              let peer = chain.first, SecCertificateCopyData(peer) as Data == der,
              SecTrustEvaluateWithError(trust, nil) else {
            throw LinkError.certificateRejected
        }
        return trust
    }

    private static func isCurrent(_ certificate: SecCertificate) -> Bool {
        guard let before = SecCertificateCopyNotValidBeforeDate(certificate) as Date?,
              let after = SecCertificateCopyNotValidAfterDate(certificate) as Date? else { return false }
        let now = Date.now
        return before <= now && now < after
    }

}

final class DeviceTrustDelegate: NSObject, URLSessionTaskDelegate, Sendable {
    let origin: DeviceOrigin
    let leaf: DeviceLeaf

    init(origin: DeviceOrigin, leaf: DeviceLeaf) {
        self.origin = origin
        self.leaf = leaf
    }

    func urlSession(
        _ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping @Sendable (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        authenticate(challenge, completionHandler)
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping @Sendable (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        authenticate(challenge, completionHandler)
    }

    private func authenticate(
        _ challenge: URLAuthenticationChallenge,
        _ completionHandler: (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let space = challenge.protectionSpace
        guard space.authenticationMethod == NSURLAuthenticationMethodServerTrust, space.host == origin.host,
              space.port == 18443, let presentedTrust = space.serverTrust,
              let trust = try? leaf.trust(host: origin.host, serverTrust: presentedTrust) else {
            completionHandler(.cancelAuthenticationChallenge, nil)
            return
        }
        completionHandler(.useCredential, URLCredential(trust: trust))
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
        completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }

    static func configuration() -> URLSessionConfiguration {
        let settings = URLSessionConfiguration.ephemeral
        settings.urlCache = nil
        settings.httpCookieStorage = nil
        settings.urlCredentialStorage = nil
        settings.httpShouldSetCookies = false
        settings.tlsMinimumSupportedProtocolVersion = .TLSv12
        settings.timeoutIntervalForRequest = 5
        settings.timeoutIntervalForResource = 8
        #if os(macOS)
        settings.connectionProxyDictionary = [kCFNetworkProxiesExceptionsList as String: ["*"]]
        #else
        settings.connectionProxyDictionary = [:]
        #endif
        settings.proxyConfigurations = []
        return settings
    }
}
