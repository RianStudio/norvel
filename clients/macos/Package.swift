// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "NorvelMac",
    platforms: [.macOS(.v15), .iOS(.v18)],
    products: [
        .executable(name: "NorvelMac", targets: ["NorvelMac"]),
        .library(name: "NorvelLink", targets: ["NorvelLink"]),
        .library(name: "RianAppearance", targets: ["RianAppearance"]),
    ],
    dependencies: [
        .package(url: "https://github.com/apple/swift-certificates.git", exact: "1.21.1"),
    ],
    targets: [
        .target(name: "NorvelLink", dependencies: ["RianAppearance", .product(name: "X509", package: "swift-certificates")]),
        .target(name: "RianAppearance"),
        .executableTarget(name: "NorvelMac", dependencies: ["NorvelLink", "RianAppearance"]),
        .testTarget(name: "NorvelLinkTests", dependencies: ["NorvelLink", .product(name: "X509", package: "swift-certificates")]),
    ]
)
