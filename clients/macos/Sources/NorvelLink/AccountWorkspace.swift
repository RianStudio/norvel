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
                        Text(selected.online ? "在线" : "离线")
                        if let date = selected.lastSeen { Text("最近联系  " + date.formatted()) }
                        Text("设备编号").font(.caption)
                        Text(selected.id.uuidString.lowercased()).font(.body.monospaced())
                        if let confirmation = selected.confirmation {
                            switch confirmation {
                            case .pending:
                                Text("正在等待设备响应。")
                                    .task(id: issue == nil) {
                                        guard issue == nil else { return }
                                        while !Task.isCancelled {
                                            do { try await Task.sleep(for: .seconds(4)) } catch { return }
                                            guard self.selected?.id == selected.id,
                                                  self.selected?.confirmation == .pending else { return }
                                            if work == nil { show(selected.id, service) }
                                        }
                                    }
                            case .expired: Text("设备未在 45 秒内响应。")
                            case .confirmed(let date): Text("设备已响应，确认时间  " + date.formatted())
                            }
                        }
                        if selected.online {
                            AccountMemoryView(device: selected.id, service: service).id(selected.id)
                        }
                        if selected.canRequestConfirmation == true {
                            Button("请求设备确认") { show(selected.id, service, confirm: true) }
                        }
                        Button("刷新设备状态") { show(selected.id, service) }
                        Button("返回设备列表") { self.selected = nil }
                    } else {
                        Text("我的设备").font(.largeTitle)
                        if devices.isEmpty && work == nil && issue == nil { Text("此账号尚未登记设备") }
                        ForEach(devices) { device in
                            Button { show(device.id, service) } label: {
                                HStack { Text(device.name); Spacer(); Text(device.online ? "在线" : "离线") }
                            }
                        }
                        Button("刷新设备列表") { run { devices = try await service.devices() } }
                    }
                    Button("退出账号") { run { try await service.logout(); clear() } }
                } else {
                    Text("登录 Norvel 账号").font(.largeTitle)
                    TextField("用户名", text: $username).autocorrectionDisabled().textContentType(.username)
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        #endif
                    SecureField("密码", text: $password).textContentType(.password).onSubmit(signIn)
                    Button("登录", action: signIn).buttonStyle(.borderedProminent)
                        .disabled(origin == nil || username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || password.isEmpty)
                    if origin == nil { Text("此构建尚未配置账号服务器。").foregroundStyle(colors.secondary) }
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
                    issue = expired ? "登录已过期，请重新登录。" : "用户名或密码错误。"
                case AccountError.http(404):
                    selected = nil
                    devices = []
                    issue = "当前账号中找不到这台设备。请刷新列表。"
                case AccountError.http(409): issue = "设备状态已变化，请刷新后重试。"
                case AccountError.http(429): issue = "尝试过于频繁，请稍后再试。"
                default: issue = "操作未完成，请检查账号服务后重试。"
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
