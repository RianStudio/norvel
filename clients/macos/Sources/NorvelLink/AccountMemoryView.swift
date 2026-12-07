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
                Text("设备记忆").font(.headline)
                if let receipt {
                    Text("设备回执 · 版本 " + String(receipt.revision))
                }
                if let issue {
                    Text(issue)
                    if pending != nil {
                        Button("使用原请求确认") { run(.retry) }
                    } else {
                        Button("重试") { load(cursor, target) }
                    }
                } else if let record {
                    Text(record.content)
                    Text("版本 " + String(record.revision)).font(.caption)
                    Text("记录 ID").font(.caption)
                    Text(record.id).font(.system(.caption, design: .monospaced))
                    if !reviewNeeded {
                        Button("删除记忆", role: .destructive) { deleting = true }
                            .alert("删除这条设备记忆？", isPresented: $deleting) {
                                Button("取消", role: .cancel) {}
                                Button("确认删除", role: .destructive) { run(.submit(.delete(record.id))) }
                            }
                    }
                    Button("返回记忆列表") { load(cursor, nil) }
                } else if let page {
                    if page.items.isEmpty { Text("设备暂无记忆") }
                    ForEach(page.items) { item in
                        Button { load(cursor, item.id) } label: { Text(item.content).lineLimit(2) }
                    }
                    if let next = page.nextCursor { Button("下一页") { load(next, nil) } }
                    Button(cursor == nil ? "刷新记忆列表" : "返回首页") { load(nil, nil) }
                    if reviewNeeded {
                        Text("请先在原设备上核对上一次变更。")
                        Button("我已在原设备上核对") {
                            do { try review.clear(); reviewNeeded = false }
                            catch { issue = "无法清除本机核对标记。" }
                        }
                    } else {
                        TextField("新记忆正文", text: $draft)
                        Button("保存到设备") {
                            if let mutation = MemoryMutation.draft(draft) { run(.submit(mutation)) }
                        }.disabled(MemoryMutation.draft(draft) == nil)
                    }
                } else {
                    ProgressView()
                }
                Button("返回设备状态") {
                    browsing = false
                    pending = nil
                    load(nil, nil)
                }
            }
            .task(id: reload) { await fetch() }
        } else {
            Button("查看设备记忆") { load(nil, nil); browsing = true }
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
                issue = "尚未确认设备回执，可使用原请求再次核对。"
            } else if case LinkError.rejected("DEVICE_LOCKED") = error {
                issue = "设备已锁屏，解锁后可读取记忆。"
            } else {
                issue = "暂时无法访问所选设备的记忆。请确认设备已登录并在线。"
            }
        }
    }
}
