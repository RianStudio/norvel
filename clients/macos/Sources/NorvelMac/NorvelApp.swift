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
                    Text("Connecting to device").font(.title2).accessibilityAddTraits(.isHeader)
                    ProgressView()
                    Button("Cancel") { session.disconnect() }
                case let .confirm(code):
                    Text("Waiting for device approval").font(.title2).accessibilityAddTraits(.isHeader)
                    Text("Verify the code on your Android device and approve.")
                    Text(code).font(.system(.largeTitle, design: .monospaced)).accessibilityLabel("Pairing verification code \(code)")
                    Button("Cancel") { session.disconnect() }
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
            Text("Connect Android Device").font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
            if let fault = session.fault { error(fault) }
            if connectionInterrupted {
                Text("Connection interrupted. Re-enter the device address, import the certificate, and pair again.")
            }
            if connectionInterrupted || session.fault == .offline {
                Text("To allow local network access, check System Settings › Privacy & Security › Local Network.")
                    .foregroundStyle(palette.secondary)
            }
            VStack(alignment: .leading, spacing: 12) {
                TextField("Device HTTPS Address", text: $session.address, prompt: Text("https://192.168.1.10:18443"))
                    .textFieldStyle(.roundedBorder)
                Button(session.leaf == nil ? "Import Device Certificate…" : "Change Device Certificate…") { selectingCertificate = true }
                if let leaf = session.leaf {
                    Text("SHA-256 Fingerprint").font(.caption).foregroundStyle(palette.secondary)
                    Text(leaf.fingerprint).font(.footnote.monospaced()).textSelection(.enabled)
                    Toggle("I have verified the fingerprint shown on the device", isOn: $session.fingerprintConfirmed)
                }
                SecureField("One-Time Pairing Code", text: $session.pairingCode)
                    .textFieldStyle(.roundedBorder)
                Button {
                    connectionInterrupted = false
                    session.connect()
                } label: {
                    Text("Request Pairing").foregroundStyle(session.canConnect ? palette.onPrimary : palette.secondary)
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
                Label("Device Connected", systemImage: "checkmark.circle.fill")
                    .font(.headline)
                    .foregroundStyle(palette.success)
                Spacer()
                Button("Disconnect") { session.disconnect() }
            }
            Text("Device ID  \(status.deviceID)").font(.footnote.monospaced()).textSelection(.enabled)
            mutationStatus
            if session.canWriteMemories && session.selected == nil && !session.requiresReview {
                VStack(alignment: .leading, spacing: 8) {
                    TextField("New Memory", text: $session.draft, axis: .vertical)
                        .lineLimit(2...5)
                        .textFieldStyle(.roundedBorder)
                        .disabled(session.submitting)
                    Button("Save to Device") { session.submitDraft() }
                        .disabled(!session.canSubmitDraft)
                }
            }
            if canReadMemories {
                Divider()
                if let record = session.selected {
                    Button("Back to Memories") { session.closeMemory() }.disabled(session.submitting)
                    Text("Memory Details").font(.title2).accessibilityAddTraits(.isHeader)
                    Text(record.content).frame(maxWidth: .infinity, alignment: .leading)
                    metadata(record)
                    Text("Record ID  \(record.id)").font(.footnote.monospaced()).textSelection(.enabled)
                    Text("Source ID  \(record.sourceID)").font(.footnote.monospaced()).textSelection(.enabled)
                    if session.canDeleteMemories {
                        Button("Delete Memory…", role: .destructive) { confirmingDeletion = true }
                            .disabled(!session.canConfirmDeletion)
                    }
                } else {
                    HStack {
                        Text("Device Memories").font(.title2).accessibilityAddTraits(.isHeader)
                        Spacer()
                        Button("Refresh") { session.loadPage() }.disabled(session.loading || session.submitting)
                    }
                    if let fault = session.memoryFault { error(fault) }
                    if session.loading { ProgressView() }
                    if let page = session.page {
                        if page.items.isEmpty { Text("No memories on this device").foregroundStyle(palette.secondary) }
                        ForEach(page.items) { record in
                            VStack(alignment: .leading, spacing: 8) {
                                Text(record.content).lineLimit(3)
                                metadata(record)
                                Button("View Details") { session.openMemory(record.id) }.disabled(session.loading || session.submitting)
                            }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(palette.panel, in: RoundedRectangle(cornerRadius: 12))
                        }
                        if let next = page.nextCursor {
                            Button("Next Page") { session.loadPage(cursor: next) }.disabled(session.loading || session.submitting)
                        }
                    }
                }
            } else if !session.canWriteMemories {
                Text("This session only granted status read permission.").foregroundStyle(palette.secondary)
            }
        }
        .alert("Delete this device memory?", isPresented: $confirmingDeletion, presenting: session.selected) { record in
            Button("Delete", role: .destructive) { session.deleteMemory(record.id) }
            Button("Cancel", role: .cancel) {}
        } message: { record in
            Text(String(record.content.prefix(100)))
        }
        .onChange(of: session.selected?.id) { confirmingDeletion = false }
    }

    @ViewBuilder
    private var mutationStatus: some View {
        if session.submitting { ProgressView("Submitting change to device") }
        if let receipt = session.receipt {
            Label(receipt.state == .present ? "Device saved memory" : "Device confirmed memory deleted", systemImage: "checkmark.circle")
                .foregroundStyle(palette.success)
        }
        if session.reviewStorageFailed {
            Label("Mac could not update local review state. Please check local storage.", systemImage: "exclamationmark.circle")
                .foregroundStyle(palette.error)
        }
        if let fault = session.mutationFault, !session.requiresReview { error(fault) }
        if session.requiresReview && !session.submitting {
            if session.hasPendingMutation {
                Text("Device receipt not yet received. You can retry with the same request.")
                Button("Retry Original Request") { session.retryMutation() }.disabled(!session.canRetryMutation)
            } else {
                Text("Please verify the previous change on the source Android device before submitting a new one.")
                Button("I Have Reviewed on Source Device") { session.completeReview() }
                    .disabled(!session.canCompleteReview)
            }
        }
    }

    private func metadata(_ record: DeviceMemory) -> some View {
        let origin = record.sourceKind == "device" ? "device" : "client"
        return Text("From \(origin) · Revision \(record.revision) · \(Date(timeIntervalSince1970: Double(record.updatedAt) / 1000).formatted())")
            .font(.caption).foregroundStyle(palette.secondary)
    }

    private func error(_ failure: LinkError) -> some View {
        Label(failure.localizedDescription, systemImage: "exclamationmark.circle").foregroundStyle(palette.error)
    }
}
