import AppKit
import RianAppearance
import NorvelLink
import SwiftUI
import UniformTypeIdentifiers

@main
struct NorvelApp: App {
    var body: some Scene {
        Window("Norvel", id: "norvel") {
            Group {
            #if NORVEL_LEGACY_WORKSPACE
            Workspace()
            #else
            AccountWorkspace()
            #endif
            }
            .frame(minWidth: 530, minHeight: 440)
        }
        .defaultSize(width: 700, height: 570)
    }
}

private struct Workspace: View {
    @State private var session = DeviceSession()
    @State private var selectingCertificate = false
    @State private var confirmingDeletion = false
    @State private var connectionInterrupted = false
    @Environment(\.colorScheme) private var appearance
    @Environment(\.colorSchemeContrast) private var contrast

    private var palette: RianColors { .resolve(dark: appearance == .dark, high: contrast == .increased) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                switch session.phase {
                case .setup:
                    pairing
                case .connecting:
                    Text("正在连接设备").font(.title2).accessibilityAddTraits(.isHeader)
                    ProgressView()
                    Button("取消") { session.disconnect() }
                case let .confirm(code):
                    Text("等待设备批准").font(.title2).accessibilityAddTraits(.isHeader)
                    Text("在 Android 设备上核对数字并批准。")
                    Text(code).font(.system(.largeTitle, design: .monospaced)).accessibilityLabel("配对核对码 \(code)")
                    Button("取消") { session.disconnect() }
                case let .connected(status, canReadMemories):
                    connected(status, canReadMemories: canReadMemories)
                }
            }
            .frame(maxWidth: 640, alignment: .leading)
            .frame(maxWidth: .infinity)
            .padding(28)
        }
        .background(palette.background)
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .fileImporter(isPresented: $selectingCertificate, allowedContentTypes: [.data]) { result in
            if case let .success(url) = result {
                let accessed = url.startAccessingSecurityScopedResource()
                defer { if accessed { url.stopAccessingSecurityScopedResource() } }
                session.importLeaf(at: url)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didResignActiveNotification)) { _ in
            confirmingDeletion = false
            switch session.phase {
            case .connecting, .confirm:
                connectionInterrupted = true
            case .setup where session.fault == .offline:
                connectionInterrupted = true
            default:
                break
            }
            session.suspend()
        }
        .onDisappear { session.suspend() }
    }

    private var pairing: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("连接 Android 设备").font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
            if let fault = session.fault { error(fault) }
            if connectionInterrupted {
                Text("连接已中断。请重新填写设备地址、导入证书并配对。")
            }
            if connectionInterrupted || session.fault == .offline {
                Text("如需允许局域网访问，请查看「系统设置 › 隐私与安全性 › 本地网络」。")
                    .foregroundStyle(palette.secondary)
            }
            VStack(alignment: .leading, spacing: 12) {
                TextField("设备 HTTPS 地址", text: $session.address, prompt: Text("https://192.168.1.10:18443"))
                    .textFieldStyle(.roundedBorder)
                Button(session.leaf == nil ? "导入设备证书…" : "更换设备证书…") { selectingCertificate = true }
                if let leaf = session.leaf {
                    Text("SHA-256 指纹").font(.caption).foregroundStyle(palette.secondary)
                    Text(leaf.fingerprint).font(.footnote.monospaced()).textSelection(.enabled)
                    Toggle("我已核对设备显示的指纹", isOn: $session.fingerprintConfirmed)
                }
                SecureField("设备一次性配对码", text: $session.pairingCode)
                    .textFieldStyle(.roundedBorder)
                Button {
                    connectionInterrupted = false
                    session.connect()
                } label: {
                    Text("请求配对").foregroundStyle(session.canConnect ? palette.onPrimary : palette.secondary)
                }
                    .buttonStyle(.borderedProminent)
                    .keyboardShortcut(.defaultAction)
                    .disabled(!session.canConnect)
            }
            .padding(20)
            .background(palette.panel, in: RoundedRectangle(cornerRadius: 12))
        }
    }

    private func connected(_ status: DeviceStatus, canReadMemories: Bool) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Label("设备已连接", systemImage: "checkmark.circle.fill")
                    .font(.headline)
                    .foregroundStyle(palette.success)
                Spacer()
                Button("断开连接") { session.disconnect() }
            }
            Text("设备 ID  \(status.deviceID)").font(.footnote.monospaced()).textSelection(.enabled)
            mutationStatus
            if session.canWriteMemories && session.selected == nil && !session.requiresReview {
                VStack(alignment: .leading, spacing: 8) {
                    TextField("新的记忆", text: $session.draft, axis: .vertical)
                        .lineLimit(2...5)
                        .textFieldStyle(.roundedBorder)
                        .disabled(session.submitting)
                    Button("保存到设备") { session.submitDraft() }
                        .disabled(!session.canSubmitDraft)
                }
            }
            if canReadMemories {
                Divider()
                if let record = session.selected {
                    Button("返回记忆列表") { session.closeMemory() }.disabled(session.submitting)
                    Text("记忆详情").font(.title2).accessibilityAddTraits(.isHeader)
                    Text(record.content).frame(maxWidth: .infinity, alignment: .leading)
                    metadata(record)
                    Text("记录 ID  \(record.id)").font(.footnote.monospaced()).textSelection(.enabled)
                    Text("来源 ID  \(record.sourceID)").font(.footnote.monospaced()).textSelection(.enabled)
                    if session.canDeleteMemories {
                        Button("删除记忆…", role: .destructive) { confirmingDeletion = true }
                            .disabled(!session.canConfirmDeletion)
                    }
                } else {
                    HStack {
                        Text("设备记忆").font(.title2).accessibilityAddTraits(.isHeader)
                        Spacer()
                        Button("刷新") { session.loadPage() }.disabled(session.loading || session.submitting)
                    }
                    if let fault = session.memoryFault { error(fault) }
                    if session.loading { ProgressView() }
                    if let page = session.page {
                        if page.items.isEmpty { Text("设备暂无记忆").foregroundStyle(palette.secondary) }
                        ForEach(page.items) { record in
                            VStack(alignment: .leading, spacing: 8) {
                                Text(record.content).lineLimit(3)
                                metadata(record)
                                Button("查看详情") { session.openMemory(record.id) }.disabled(session.loading || session.submitting)
                            }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(palette.panel, in: RoundedRectangle(cornerRadius: 12))
                        }
                        if let next = page.nextCursor {
                            Button("下一页") { session.loadPage(cursor: next) }.disabled(session.loading || session.submitting)
                        }
                    }
                }
            } else if !session.canWriteMemories {
                Text("设备只授予了状态读取权限。").foregroundStyle(palette.secondary)
            }
        }
        .alert("删除这条设备记忆？", isPresented: $confirmingDeletion, presenting: session.selected) { record in
            Button("删除", role: .destructive) { session.deleteMemory(record.id) }
            Button("取消", role: .cancel) {}
        } message: { record in
            Text(String(record.content.prefix(100)))
        }
        .onChange(of: session.selected?.id) { confirmingDeletion = false }
    }

    @ViewBuilder
    private var mutationStatus: some View {
        if session.submitting { ProgressView("正在向设备提交变更") }
        if let receipt = session.receipt {
            Label(receipt.state == .present ? "设备已保存记忆" : "设备确认记忆已删除", systemImage: "checkmark.circle")
                .foregroundStyle(palette.success)
        }
        if session.reviewStorageFailed {
            Label("Mac 无法更新变更核对状态。请检查本机存储。", systemImage: "exclamationmark.circle")
                .foregroundStyle(palette.error)
        }
        if let fault = session.mutationFault, !session.requiresReview { error(fault) }
        if session.requiresReview && !session.submitting {
            if session.hasPendingMutation {
                Text("尚未收到设备回执。你可以用同一请求再次核对。")
                Button("重试原请求") { session.retryMutation() }.disabled(!session.canRetryMutation)
            } else {
                Text("请在原 Android 设备上核对上一次变更，再提交新的变更。")
                Button("我已在原设备上核对") { session.completeReview() }
                    .disabled(!session.canCompleteReview)
            }
        }
    }

    private func metadata(_ record: DeviceMemory) -> some View {
        let origin = record.sourceKind == "device" ? "设备" : "客户端"
        return Text("来自\(origin) · 版本 \(record.revision) · \(Date(timeIntervalSince1970: Double(record.updatedAt) / 1000).formatted())")
            .font(.caption).foregroundStyle(palette.secondary)
    }

    private func error(_ failure: LinkError) -> some View {
        Label(failure.localizedDescription, systemImage: "exclamationmark.circle").foregroundStyle(palette.error)
    }
}
