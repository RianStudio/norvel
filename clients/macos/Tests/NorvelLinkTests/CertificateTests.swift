import CryptoKit
import Foundation
import Security
import Testing
import X509
@testable import NorvelLink

@Test func pinnedCertificateRequiresExactIPAddressAndRejectsCA() throws {
    let ip: GeneralName = .ipAddress(.init(contentBytes: [192, 168, 1, 10]))
    let leaf = try DeviceLeaf(encoded: fixtureCertificate(names: [ip]))
    _ = try leaf.trust(host: "192.168.1.10")
    #expect(throws: LinkError.certificateRejected) { try leaf.trust(host: "192.168.1.11") }

    let dnsOnly = try DeviceLeaf(encoded: fixtureCertificate(names: [.dnsName("192.168.1.10")]))
    #expect(throws: LinkError.certificateRejected) { try dnsOnly.trust(host: "192.168.1.10") }

    let ca = try fixtureCertificate(names: [ip], constraints: .isCertificateAuthority(maxPathLength: nil))
    #expect(throws: LinkError.invalidCertificate) { try DeviceLeaf(encoded: ca) }
}

private func fixtureCertificate(names: [GeneralName], constraints: BasicConstraints = .notCertificateAuthority) throws -> Data {
    let key = P256.Signing.PrivateKey()
    let subject = try DistinguishedName { CommonName("Norvel synthetic certificate") }
    let certificate = try Certificate(
        version: .v3,
        serialNumber: .init(),
        publicKey: .init(key.publicKey),
        notValidBefore: .now.addingTimeInterval(-60),
        notValidAfter: .now.addingTimeInterval(600),
        issuer: subject,
        subject: subject,
        signatureAlgorithm: .ecdsaWithSHA256,
        extensions: Certificate.Extensions {
            Critical(constraints)
            KeyUsage(digitalSignature: true)
            try ExtendedKeyUsage([.serverAuth])
            SubjectAlternativeNames(names)
        },
        issuerPrivateKey: .init(key)
    )
    return SecCertificateCopyData(try .makeWithCertificate(certificate)) as Data
}
