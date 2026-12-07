import Darwin
import Foundation

struct MutationReview {
    private let directory: URL

    init(directory: URL = URL.applicationSupportDirectory.appending(
        path: Bundle.main.bundleIdentifier ?? "app.rianstudio.norvel.macos", directoryHint: .isDirectory
    )) {
        self.directory = directory
    }

    static func forAccountDevice(_ device: UUID) -> Self {
        let root = MutationReview().directory.appending(path: "account-memory", directoryHint: .isDirectory)
        return Self(directory: root.appending(path: device.uuidString.lowercased(), directoryHint: .isDirectory))
    }

    private var file: URL { directory.appending(path: "memory-review", directoryHint: .notDirectory) }

    var isRequired: Bool {
        do {
            _ = try file.resourceValues(forKeys: [.isRegularFileKey])
            return true
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile || error.code == .fileNoSuchFile {
            return false
        } catch {
            return true
        }
    }

    func record() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var backupLocation = directory
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try backupLocation.setResourceValues(values)
        // Exclusive creation makes the marker visible before any request can be sent.
        try Data([1]).write(to: file, options: .withoutOverwriting)
    }

    func clear() throws {
        guard unlink(file.path(percentEncoded: false)) != 0 else { return }
        let code = POSIXErrorCode(rawValue: errno) ?? .EIO
        if code != .ENOENT { throw POSIXError(code) }
    }
}
