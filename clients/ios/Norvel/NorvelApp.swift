import RianAppearance
import NorvelLink
import SwiftUI
import UniformTypeIdentifiers

@main
struct NorvelApp: App {
    var body: some Scene {
        WindowGroup {
            #if NORVEL_LEGACY_WORKSPACE
            Workspace()
            #else
            AccountWorkspace()
            #endif
        }
    }
}

private struct Workspace: View {
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.colorScheme) private var appearance
    @Environment(\.colorSchemeContrast) private var contrast
    @State private var session = DeviceSession()
    @State private var importingCertificate = false
    @State private var importFailed = false
    @State private var confirmingDeletion = false

    private var palette: RianColors { .resolve(dark: appearance == .dark, high: contrast == .increased) }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    switch session.phase {
                    case .setup:
                        pairing
                    case .connecting:
                        ProgressView("Connecting to device")
                        Button("Cancel") { session.disconnect() }
                    case let .confirm(code):
                        Text("Verify the code on your Android device and approve.")
                        Text(code).font(.largeTitle.monospacedDigit()).accessibilityLabel("Pairing verification code \(code)")
                        Button("Cancel") { session.disconnect() }
                    case let .connected(status, canReadMemories):
                        connected(status, canReadMemories: canReadMemories)
                    }
                }
                .frame(maxWidth: 560, alignment: .leading)
                .padding(20)
                .frame(maxWidth: .infinity)
            }
            .background(palette.background)
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Norvel")
            .navigationBarTitleDisplayMode(.inline)
        }
        .foregroundStyle(palette.ink)
        .tint(palette.primary)
        .accessibilityHidden(scenePhase != .active)
        .overlay {
            if scenePhase != .active { palette.background.ignoresSafeArea() }
        }
        .onChange(of: scenePhase) { _, state in
            if state != .active { confirmingDeletion = false }
            if state == .background {
                session.suspend()
                importingCertificate = false
                importFailed = false
            }
        }
        .fileImporter(isPresented: $importingCertificate, allowedContentTypes: [.data]) { result in
            guard scenePhase != .background else { return }
            guard case let .success(url) = result else {
                importFailed = true
                return
            }
            let accessed = url.startAccessingSecurityScopedResource()
            defer { if accessed { url.stopAccessingSecurityScopedResource() } }
            importFailed = false
            session.importLeaf(at: url)
        }
    }

    private var pairing: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Connect Android Device").font(.title2).accessibilityAddTraits(.isHeader)
            if importFailed { error(.invalidCertificate) }
            if let fault = session.fault { error(fault) }
            TextField("Device HTTPS Address", text: $session.address, prompt: Text("https://192.168.1.10:18443"))
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textFieldStyle(.roundedBorder)
                .accessibilityIdentifier("address")
            Button(session.leaf == nil ? "Import Device Certificate" : "Change Device Certificate") { importingCertificate = true }
                .buttonStyle(.bordered)
                .tint(palette.primary)
            if let leaf = session.leaf {
                Text("SHA-256 Fingerprint").font(.caption).foregroundStyle(palette.secondary)
                Text(leaf.fingerprint).font(.footnote.monospaced()).textSelection(.enabled)
                Toggle("I have verified the fingerprint shown on the device", isOn: $session.fingerprintConfirmed)
            }
            SecureField("One-Time Pairing Code", text: $session.pairingCode)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .textFieldStyle(.roundedBorder)
                .accessibilityIdentifier("pairingCode")
            Button("Request Pairing") { session.connect() }
                .buttonStyle(.borderedProminent)
                .disabled(!session.canConnect)
        }
    }

    private func connected(_ status: DeviceStatus, canReadMemories: Bool) -> some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack {
                Label("Device Connected", systemImage: "checkmark.circle.fill").foregroundStyle(palette.success)
                Spacer()
                Button("Disconnect") { session.disconnect() }
            }
            Text("Device ID \(status.deviceID)").font(.footnote.monospaced()).textSelection(.enabled)
            mutationStatus
            if session.canWriteMemories && session.selected == nil && !session.requiresReview {
                memoryDraft
            }
            if canReadMemories {
                Divider()
                if let record = session.selected {
                    Button("Back to Memories") { session.closeMemory() }.disabled(session.submitting)
                    Text("Memory Details").font(.title2).accessibilityAddTraits(.isHeader)
                    Text(record.content).textSelection(.enabled)
                    metadata(record)
                    if session.canDeleteMemories {
                        Button("Delete Memory…", role: .destructive) { confirmingDeletion = true }
                            .buttonStyle(.bordered)
                            .tint(palette.error)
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
                        if let cursor = page.nextCursor {
                            Button("Next Page") { session.loadPage(cursor: cursor) }.disabled(session.loading || session.submitting)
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

    private var memoryDraft: some View {
        VStack(alignment: .leading, spacing: 10) {
            TextField("New Memory", text: $session.draft, axis: .vertical)
                .lineLimit(2...5)
                .textFieldStyle(.roundedBorder)
                .disabled(session.submitting)
            Button("Save to Device") { session.submitDraft() }
                .buttonStyle(.borderedProminent)
                .disabled(!session.canSubmitDraft)
        }
    }

    @ViewBuilder
    private var mutationStatus: some View {
        if session.submitting { ProgressView("Submitting change to device") }
        if let receipt = session.receipt {
            Label(receipt.state == .present ? "Device saved memory" : "Device confirmed memory deleted", systemImage: "checkmark.circle")
                .foregroundStyle(palette.success)
        }
        if session.reviewStorageFailed {
            Label("Unable to update local review state. Please check available storage.", systemImage: "exclamationmark.circle")
                .foregroundStyle(palette.error)
        }
        if let fault = session.mutationFault, !session.requiresReview { error(fault) }
        if session.requiresReview && !session.submitting {
            if session.hasPendingMutation {
                Text("Device receipt not yet received. You can retry with the same request.")
                Button("Retry Original Request") { session.retryMutation() }
                    .buttonStyle(.bordered)
                    .disabled(!session.canRetryMutation)
            } else {
                Text("Please verify the previous change on the source Android device before submitting a new one.")
                Button("I Have Reviewed on Source Device") { session.completeReview() }
                    .buttonStyle(.bordered)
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
