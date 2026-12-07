import RianAppearance
import SwiftUI

public struct AccountWorkspace: View {
    @Environment(\.scenePhase) private var phase
    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @State private var username = ""
    @State private var password = ""
    @State private var signedIn = false
    @State private var devices = [AccountDevice]()
    @State private var selected: AccountDevice?
    @State private var service: AccountService?
    @State private var work: Task<Void, Never>?
    @State private var issue: String?
    private let origin: URL?

    public init() {
        origin = AccountService.origin(Bundle.main.object(forInfoDictionaryKey: "NorvelAccountOrigin") as? String ?? "")
    }

    public var body: some View {
        let colors = RianColors.resolve(dark: scheme == .dark, high: contrast == .increased)
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if signedIn, let service {
                    Text(username).foregroundStyle(colors.secondary)
                    if let selected {
                        Text(selected.name).font(.largeTitle)
                        Text(selected.online ? "Online" : "Offline")
                        if let date = selected.lastSeen { Text("Last seen  " + date.formatted()) }
                        Text("Device ID").font(.caption)
                        Text(selected.id.uuidString.lowercased()).font(.body.monospaced())
                        if let confirmation = selected.confirmation {
                            switch confirmation {
                            case .pending:
                                Text("Waiting for device response.")
                                    .task(id: issue == nil) {
                                        guard issue == nil else { return }
                                        while !Task.isCancelled {
                                            do { try await Task.sleep(for: .seconds(4)) } catch { return }
                                            guard self.selected?.id == selected.id,
                                                  self.selected?.confirmation == .pending else { return }
                                            if work == nil { show(selected.id, service) }
                                        }
                                    }
                            case .expired: Text("Device did not respond within 45 seconds.")
                            case .confirmed(let date): Text("Device responded, confirmed at  " + date.formatted())
                            }
                        }
                        if selected.online {
                            AccountMemoryView(device: selected.id, service: service).id(selected.id)
                        }
                        if selected.canRequestConfirmation == true {
                            Button("Request Device Confirmation") { show(selected.id, service, confirm: true) }
                        }
                        Button("Refresh Device Status") { show(selected.id, service) }
                        Button("Back to Devices") { self.selected = nil }
                    } else {
                        Text("My Devices").font(.largeTitle)
                        if devices.isEmpty && work == nil && issue == nil { Text("No devices registered to this account") }
                        ForEach(devices) { device in
                            Button { show(device.id, service) } label: {
                                HStack { Text(device.name); Spacer(); Text(device.online ? "Online" : "Offline") }
                            }
                        }
                        Button("Refresh Devices") { run { devices = try await service.devices() } }
                    }
                    Button("Sign Out") { run { try await service.logout(); clear() } }
                } else {
                    Text("Sign in to Norvel").font(.largeTitle)
                    TextField("Username", text: $username).autocorrectionDisabled().textContentType(.username)
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        #endif
                    SecureField("Password", text: $password).textContentType(.password).onSubmit(signIn)
                    Button("Sign In", action: signIn).buttonStyle(.borderedProminent)
                        .disabled(origin == nil || username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || password.isEmpty)
                    if origin == nil { Text("Account server is not configured in this build.").foregroundStyle(colors.secondary) }
                }
                if work != nil { ProgressView() }
                if let issue { Text(issue).foregroundStyle(colors.error) }
            }
            .textFieldStyle(.roundedBorder)
            .frame(maxWidth: 580, alignment: .leading).frame(maxWidth: .infinity).padding(24)
            .disabled(work != nil)
        }
        .tint(colors.primary).background(colors.background).foregroundStyle(colors.ink)
        .onChange(of: phase) { _, next in if next != .active { clear() } }
        .onDisappear { clear() }
    }

    private func signIn() {
        guard let origin, work == nil, !password.isEmpty else { return }
        let secret = password
        password = ""
        let name = username.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return }
        let api = AccountService(origin: origin)
        service?.close()
        service = api
        run {
            try await api.login(username: name, password: secret)
            try Task.checkCancellation()
            signedIn = true
            devices = try await api.devices()
        }
    }

    private func show(_ id: UUID, _ api: AccountService, confirm: Bool = false) {
        run {
            let device = try await api.detail(id, requestConfirmation: confirm)
            try Task.checkCancellation()
            selected = device
            devices = devices.map { $0.id == id ? device : $0 }
        }
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard work == nil else { return }
        issue = nil
        work = Task { @MainActor in
            defer { if !Task.isCancelled { work = nil } }
            do {
                try await action()
            } catch {
                guard !Task.isCancelled else { return }
                switch error {
                case AccountError.http(401):
                    let expired = signedIn
                    clear()
                    issue = expired ? "Session expired. Please sign in again." : "Incorrect username or password."
                case AccountError.http(404):
                    selected = nil
                    devices = []
                    issue = "Device not found in this account. Please refresh the list."
                case AccountError.http(409): issue = "Device state changed. Please refresh and try again."
                case AccountError.http(429): issue = "Too many attempts. Please try again later."
                default: issue = "Operation did not complete. Please check the account service and try again."
                }
            }
        }
    }

    private func clear() {
        work?.cancel()
        work = nil
        service?.close()
        service = nil
        signedIn = false
        selected = nil
        devices = []
        password = ""
        username = ""
        issue = nil
    }
}
