import SwiftUI

struct AccountMemoryView: View {
    private struct Pending {
        let access: AccountMemoryAccess
        let mutation: MemoryMutation
        let id: String
    }

    private enum Action {
        case read
        case submit(MemoryMutation)
        case retry
    }

    let device: UUID
    let service: AccountService
    @State private var browsing = false
    @State private var cursor: String?
    @State private var target: String?
    @State private var reload = UUID()
    @State private var page: DeviceMemoryPage?
    @State private var record: DeviceMemory?
    @State private var issue: String?
    @State private var draft = ""
    @State private var deleting = false
    @State private var action = Action.read
    @State private var pending: Pending?
    @State private var reviewNeeded = false
    @State private var receipt: MemoryReceipt?

    private var review: MutationReview { .forAccountDevice(device) }

    var body: some View {
        if browsing {
            VStack(alignment: .leading, spacing: 12) {
                Text("Device Memories").font(.headline)
                if let receipt {
                    Text("Device receipt · Revision " + String(receipt.revision))
                }
                if let issue {
                    Text(issue)
                    if pending != nil {
                        Button("Confirm with Original Request") { run(.retry) }
                    } else {
                        Button("Retry") { load(cursor, target) }
                    }
                } else if let record {
                    Text(record.content)
                    Text("Revision " + String(record.revision)).font(.caption)
                    Text("Record ID").font(.caption)
                    Text(record.id).font(.system(.caption, design: .monospaced))
                    if !reviewNeeded {
                        Button("Delete Memory", role: .destructive) { deleting = true }
                            .alert("Delete this device memory?", isPresented: $deleting) {
                                Button("Cancel", role: .cancel) {}
                                Button("Confirm Delete", role: .destructive) { run(.submit(.delete(record.id))) }
                            }
                    }
                    Button("Back to Memories") { load(cursor, nil) }
                } else if let page {
                    if page.items.isEmpty { Text("No memories on this device") }
                    ForEach(page.items) { item in
                        Button { load(cursor, item.id) } label: { Text(item.content).lineLimit(2) }
                    }
                    if let next = page.nextCursor { Button("Next Page") { load(next, nil) } }
                    Button(cursor == nil ? "Refresh Memories" : "Back to First Page") { load(nil, nil) }
                    if reviewNeeded {
                        Text("Please review the previous change on the source device first.")
                        Button("I Have Reviewed on Source Device") {
                            do { try review.clear(); reviewNeeded = false }
                            catch { issue = "Unable to clear local review marker." }
                        }
                    } else {
                        TextField("New memory content", text: $draft)
                        Button("Save to Device") {
                            if let mutation = MemoryMutation.draft(draft) { run(.submit(mutation)) }
                        }.disabled(MemoryMutation.draft(draft) == nil)
                    }
                } else {
                    ProgressView()
                }
                Button("Back to Device Status") {
                    browsing = false
                    pending = nil
                    load(nil, nil)
                }
            }
            .task(id: reload) { await fetch() }
        } else {
            Button("View Device Memories") { load(nil, nil); browsing = true }
        }
    }

    private func run(_ next: Action) {
        page = nil
        record = nil
        issue = nil
        receipt = nil
        draft = ""
        deleting = false
        action = next
        reload = UUID()
    }

    private func load(_ next: String?, _ id: String?) {
        cursor = next
        target = id
        run(.read)
    }

    private func takeAction() -> Action {
        let next = action
        action = .read
        return next
    }

    @MainActor
    private func fetch() async {
        do {
            let access: AccountMemoryAccess
            switch takeAction() {
            case .read:
                access = try await service.openMemory(device: device)
            case .submit(let mutation):
                access = try await service.openMemory(device: device)
                let id = try await service.prepareMemory(access, mutation: mutation)
                try Task.checkCancellation()
                try review.record()
                pending = Pending(access: access, mutation: mutation, id: id)
            case .retry:
                guard let pending else { throw AccountError.invalidReply }
                access = pending.access
            }
            if let pending {
                try await service.verifyMemory(pending.access)
                let result = try await service.commitMemory(pending.access, mutation: pending.mutation, id: pending.id)
                try Task.checkCancellation()
                try review.clear()
                self.pending = nil
                receipt = result
                cursor = nil
                target = nil
            }
            reviewNeeded = review.isRequired
            if let target {
                let item = try await service.memoryDetail(access, id: target)
                try Task.checkCancellation()
                record = item
            } else {
                let result = try await service.memoryList(access, cursor: cursor)
                try Task.checkCancellation()
                page = result
            }
            while true {
                try await Task.sleep(for: .seconds(4))
                try await service.verifyMemory(access)
            }
        } catch {
            guard !Task.isCancelled else { return }
            page = nil
            record = nil
            receipt = nil
            draft = ""
            deleting = false
            if case AccountError.http(let status) = error, [401, 403, 404, 409, 410].contains(status) {
                pending = nil
            }
            if case LinkError.rejected = error { pending = nil }
            if pending != nil {
                issue = "Device receipt not yet confirmed. You can retry with the original request."
            } else if case LinkError.rejected("DEVICE_LOCKED") = error {
                issue = "Device is locked. Unlock it to read memories."
            } else {
                issue = "Unable to access memories on the selected device right now. Make sure the device is signed in and online."
            }
        }
    }
}
