import Foundation
import Testing
@testable import NorvelLink

@MainActor @Test func accountServerAcceptsOnlyHTTPSOrigins() {
    #expect(AccountService.origin("https://account.example:8443/")?.absoluteString == "https://account.example:8443")
    for invalid in ["", "http://account.example", "https://account.example:65536", "https://alice:pass@account.example",
                    "https://account.example/api", "https://account.example?key=1", "https://account.example/#fragment"] {
        #expect(AccountService.origin(invalid) == nil)
    }
}

@Test func memoryEnvelopeRequiresTheBoundPeerAndDirection() throws {
    let client = AccountMemoryIdentity()
    let device = AccountMemoryIdentity()
    let other = AccountMemoryIdentity()
    let request = Data("synthetic memory request".utf8)
    let info = Data("norvel-account-memory-v1/device/access/exchange/request".utf8)
    let packet = try client.seal(request, peer: device.publicKey, info: info)
    #expect(try device.open(packet, peer: client.publicKey, info: info) == request)
    #expect(throws: (any Error).self) { try other.open(packet, peer: client.publicKey, info: info) }
    #expect(throws: (any Error).self) { try device.open(packet, peer: other.publicKey, info: info) }
    #expect(throws: (any Error).self) { try device.open(packet, peer: client.publicKey, info: Data("response".utf8)) }
}
