import Foundation
import Observation

public enum DevicePhase: Equatable, Sendable {
    case setup
    case connecting
    case confirm(String)
    case connected(DeviceStatus, canReadMemories: Bool)
}

@MainActor
@Observable
public final class DeviceSession {
    public var address = ""
    public var pairingCode = ""
    public var fingerprintConfirmed = false
    public private(set) var leaf: DeviceLeaf?
    public private(set) var phase = DevicePhase.setup
    public private(set) var fault: LinkError?
    public private(set) var page: DeviceMemoryPage?
    public private(set) var selected: DeviceMemory?
    public private(set) var memoryFault: LinkError?
    public private(set) var loading = false
    public var draft = ""
    public private(set) var canWriteMemories = false
    public private(set) var canDeleteMemories = false
    public private(set) var submitting = false
    public private(set) var requiresReview: Bool
    public private(set) var receipt: MemoryReceipt?
    public private(set) var mutationFault: LinkError?
    public private(set) var reviewStorageFailed = false

    @ObservationIgnored private let review: MutationReview
    @ObservationIgnored private let supportsMutations: Bool
    @ObservationIgnored private var client: DeviceClient?
    @ObservationIgnored private var grant: DeviceGrant?
    @ObservationIgnored private var pairingTask: Task<Void, Never>?
    @ObservationIgnored private var memoryTask: Task<Void, Never>?
    @ObservationIgnored private var mutationTask: Task<Void, Never>?
    private var pending: PendingMutation?

    private struct PendingMutation {
        let id: String
        let mutation: MemoryMutation
    }

    public convenience init(supportsMutations: Bool = true) {
        self.init(review: MutationReview(), supportsMutations: supportsMutations)
    }

    init(review: MutationReview, supportsMutations: Bool = true) {
        self.review = review
        self.supportsMutations = supportsMutations
        requiresReview = supportsMutations && review.isRequired
    }

    public var canConnect: Bool {
        leaf != nil && fingerprintConfirmed && isShortSecret(pairingCode.trimmingCharacters(in: .whitespacesAndNewlines))
    }

    public func importLeaf(at url: URL) {
        disconnect()
        leaf = nil
        do {
            leaf = try DeviceLeaf(contentsOf: url)
        } catch {
            fault = .invalidCertificate
        }
    }

    public func connect() {
        guard phase == .setup, let leaf, canConnect else { return }
        fault = nil
        do {
            let device = try DeviceClient(origin: DeviceOrigin(address), leaf: leaf)
            let code = pairingCode.trimmingCharacters(in: .whitespacesAndNewlines)
            pairingCode = ""
            client = device
            phase = .connecting
            pairingTask = Task { [weak self] in
                do {
                    let pending = try await device.beginPairing(code: code)
                    try Task.checkCancellation()
                    self?.phase = .confirm(pending.verification)
                    let clock = ContinuousClock()
                    let deadline = clock.now + .seconds(120)
                    var approved: DeviceGrant?
                    while clock.now < deadline {
                        if let result = try await device.claim(pending) {
                            approved = result
                            break
                        }
                        try await Task.sleep(for: .seconds(2))
                    }
                    guard let approved else { throw LinkError.rejected("PAIRING_EXPIRED") }
                    let status = try await device.status(grant: approved, challenge: pending)
                    try Task.checkCancellation()
                    self?.grant = approved
                    guard let supportsMutations = self?.supportsMutations else { return }
                    self?.canWriteMemories = supportsMutations && approved.canWriteMemories
                    self?.canDeleteMemories = supportsMutations && approved.canDeleteMemories
                    self?.phase = .connected(status, canReadMemories: approved.canReadMemories)
                    if approved.canReadMemories { self?.loadPage() }
                    while !Task.isCancelled {
                        try await Task.sleep(for: .seconds(5))
                        _ = try await device.status(grant: approved, challenge: pending)
                    }
                } catch {
                    guard !Task.isCancelled else { return }
                    self?.disconnect(fault: error as? LinkError ?? .offline)
                }
            }
        } catch {
            fault = error as? LinkError ?? .offline
        }
    }

    public func loadPage(cursor: String? = nil) {
        guard !submitting else { return }
        selected = nil
        memoryWork { device, grant in
            let result = try await device.list(grant: grant, cursor: cursor)
            try Task.checkCancellation()
            self.page = result
        }
    }

    public func openMemory(_ id: String) {
        memoryWork { device, grant in
            let record = try await device.detail(grant: grant, id: id)
            try Task.checkCancellation()
            self.selected = record
        }
    }

    public func closeMemory() {
        memoryTask?.cancel()
        memoryTask = nil
        loading = false
        selected = nil
        memoryFault = nil
    }

    public func suspend() {
        disconnect()
        address = ""
        leaf = nil
    }

    public func disconnect(fault: LinkError? = nil) {
        pairingTask?.cancel()
        pairingTask = nil
        closeMemory()
        mutationTask?.cancel()
        mutationTask = nil
        submitting = false
        pending = nil
        receipt = nil
        draft = ""
        canWriteMemories = false
        canDeleteMemories = false
        mutationFault = nil
        reviewStorageFailed = false
        client?.close()
        client = nil
        grant = nil
        phase = .setup
        pairingCode = ""
        fingerprintConfirmed = false
        page = nil
        self.fault = fault
    }

    public var canSubmitDraft: Bool {
        canWriteMemories && !requiresReview && !loading && !submitting && MemoryMutation.draft(draft) != nil
    }

    public var canConfirmDeletion: Bool {
        canDeleteMemories && selected != nil && !requiresReview && !loading && !submitting
    }

    public var hasPendingMutation: Bool { pending != nil }
    public var canRetryMutation: Bool { hasPendingMutation && !loading && !submitting }

    public var canCompleteReview: Bool {
        requiresReview && pending == nil && page != nil && selected == nil && !loading && !submitting
    }

    public func submitDraft() {
        guard let mutation = MemoryMutation.draft(draft) else { return }
        startMutation(mutation)
    }

    public func deleteMemory(_ id: String) {
        guard canConfirmDeletion, selected?.id == id else { return }
        startMutation(.delete(id))
    }

    public func retryMutation() {
        guard canRetryMutation, let pending, let client, let grant else { return }
        submitting = true
        mutationFault = nil
        mutationTask = Task { [weak self] in
            await self?.sendMutation(pending, client: client, grant: grant)
        }
    }

    public func completeReview() {
        guard canCompleteReview else { return }
        clearReview()
        if !requiresReview { mutationFault = nil }
    }

    private func startMutation(_ mutation: MemoryMutation) {
        guard supportsMutations, !loading, !submitting, !requiresReview, let client, let grant,
              mutation.isAllowed(by: grant) else { return }
        submitting = true
        mutationFault = nil
        receipt = nil
        mutationTask = Task { [weak self] in
            do {
                let id = try await client.prepare(grant: grant, mutation: mutation)
                try Task.checkCancellation()
                guard let self else { return }
                do {
                    try review.record()
                } catch {
                    requiresReview = review.isRequired
                    reviewStorageFailed = true
                    submitting = false
                    return
                }
                reviewStorageFailed = false
                requiresReview = true
                if case .create = mutation { draft = "" }
                let request = PendingMutation(id: id, mutation: mutation)
                pending = request
                await sendMutation(request, client: client, grant: grant)
            } catch {
                guard !Task.isCancelled else { return }
                self?.mutationFailure(error)
            }
        }
    }

    private func sendMutation(_ request: PendingMutation, client: DeviceClient, grant: DeviceGrant) async {
        do {
            let result = try await client.mutate(grant: grant, mutation: request.mutation, id: request.id)
            try Task.checkCancellation()
            submitting = false
            receipt = result
            pending = nil
            clearReview()
            page = nil
            if grant.canReadMemories { loadPage() }
        } catch {
            guard !Task.isCancelled else { return }
            mutationFailure(error)
        }
    }

    private func mutationFailure(_ error: Error) {
        let failure = error as? LinkError ?? .offline
        switch failure {
        case .certificateRejected, .rejected("REVOKED"), .rejected("UNAUTHENTICATED"),
             .rejected("SESSION_EXPIRED"), .rejected("SERVICE_STOPPED"):
            disconnect(fault: failure)
            return
        case .rejected("CONFLICT"), .rejected("REQUEST_EXPIRED"), .rejected("FORBIDDEN"):
            pending = nil
            if requiresReview {
                selected = nil
                page = nil
            }
        default:
            break
        }
        mutationFault = failure
        submitting = false
    }

    private func clearReview() {
        do {
            try review.clear()
            requiresReview = false
            reviewStorageFailed = false
        } catch {
            reviewStorageFailed = true
        }
    }

    private func memoryWork(_ work: @escaping @MainActor (DeviceClient, DeviceGrant) async throws -> Void) {
        guard !submitting, let client, let grant, grant.canReadMemories else { return }
        memoryTask?.cancel()
        loading = true
        memoryFault = nil
        memoryTask = Task { [weak self] in
            do {
                try await work(client, grant)
                try Task.checkCancellation()
                self?.loading = false
            } catch {
                guard !Task.isCancelled, let self else { return }
                loading = false
                selected = nil
                page = nil
                let failure = error as? LinkError ?? .offline
                switch failure {
                case .rejected("FORBIDDEN"), .rejected("NOT_FOUND"), .rejected("DEVICE_LOCKED"),
                     .rejected("KEY_UNAVAILABLE"), .rejected("STORAGE_UNAVAILABLE"), .rejected("RATE_LIMITED"):
                    memoryFault = failure
                default:
                    disconnect(fault: failure)
                }
            }
        }
    }
}
