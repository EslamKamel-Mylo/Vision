import SwiftUI
import MyloVision

// MARK: - Verify flow model
//
// The NID check as one flow: scan the front, scan the back, then the ClariVision server verifies both
// sides and the result is shown. Same flow and wording as the Android sample's NidCheckModel.
//
// Server round-trip, as a real app would do it:
//   1. the backend creates a session (here the demo backend, with the demo API key) → id + upload token;
//   2. the app uploads both sides with the token and gets a status only (no card data);
//   3. retake_required → photograph the named side(s) again, upload them to the same session;
//   4. done → the backend reads the result (here the demo backend again); failed/expired → a new session.
//
// Demo API key: set CLARIVISION_DEMO_API_KEY=cvk_... in the Run scheme's environment (Product → Scheme →
// Edit Scheme → Run → Arguments), on the server `make company NAME="Demo" CREDIT=100`. Never in a real app.
//
//   VerifyModel       flow state and the server round-trip
//   VerifyReport      server result → verdict, identity, checklist, fields
//   VerifyTab         the screens of each step
//   VerifyComponents  the flow's design tokens and components

enum VerifyStep: Int, CaseIterable {
    case front, back, verify

    var label: String {
        switch self {
        case .front: return "Front"
        case .back: return "Back"
        case .verify: return "Verify"
        }
    }
}

/// Where the server round-trip is, in the words the verifying screen shows.
enum VerifyStage: Int, CaseIterable {
    case connecting, uploading, reading

    var title: String {
        switch self {
        case .connecting: return "Opening a session"
        case .uploading: return "Uploading both sides"
        case .reading: return "Reading and checking the card"
        }
    }
}

/// One captured side: the JPEG that is uploaded and a card-only preview.
struct CapturedSide {
    let jpeg: Data
    let preview: UIImage?
}

@MainActor
final class VerifyModel: ObservableObject {
    enum Phase {
        case idle
        case running(VerifyStage)
        /// The server asks for new photos of `sides` in the same session.
        case retake(message: String, sides: [VerifySide], attemptsLeft: Int)
        case done(VerifyReport)
        case failed(String)
    }

    @Published private(set) var step: VerifyStep = .front
    @Published private(set) var front: CapturedSide?
    @Published private(set) var back: CapturedSide?
    @Published private(set) var phase: Phase = .idle
    @Published var captureMessage: String?

    /// The open server session (id + upload token), kept across retakes.
    private var session: VerifySession?
    /// Sides being photographed again for the open session; uploaded once all are captured.
    private var retaking: [VerifySide] = []
    private var task: Task<Void, Never>?

    private static var demoApiKey: String {
        (ProcessInfo.processInfo.environment["CLARIVISION_DEMO_API_KEY"] ?? "").trimmingCharacters(in: .whitespaces)
    }

    var isRunning: Bool { if case .running = phase { return true } else { return false } }
    /// The side the next capture is for.
    var currentSide: DocumentSide { step == .back ? .back : .front }

    /// Keeps a successful capture of the current side and moves on; explains anything else.
    func accept(_ result: ScanResult, serverURL: String) {
        let side = currentSide
        guard let ok = result as? ScanResult.Success else {
            captureMessage = ScanOutcome(result).message
            Haptics.notify(.error)
            return
        }
        if ok.document.side != side && ok.document.side != .unknown {
            captureMessage = "That is the \(ok.document.side.name.lowercased()) of the card. Scan the \(side.name.lowercased())."
            ok.document.wipe()
            Haptics.notify(.error)
            return
        }
        let jpeg = IosInteropKt.imageData(document: ok.document)
        let outcome = ScanOutcome(result) // copies the preview and wipes the document buffers
        let captured = CapturedSide(jpeg: jpeg, preview: outcome.image)
        captureMessage = nil
        Haptics.notify(.success)
        if side == .front { front = captured } else { back = captured }
        let verifySide: VerifySide = side == .front ? .front : .back
        if !retaking.isEmpty {
            let pending = retaking
            retaking.removeAll { $0 == verifySide }
            if let next = retaking.first {
                step = next == .front ? .front : .back
            } else {
                step = .verify
                upload(pending, serverURL: serverURL)
            }
        } else if side == .front {
            step = .back
        } else {
            step = .verify
            verify(serverURL: serverURL) // both sides in hand: verification is the next step
        }
    }

    /// Uploads both sides: to the open session, or to a new one.
    func verify(serverURL: String) {
        upload([.front, .back], serverURL: serverURL)
    }

    /// The server asked for new photos (`.retake`): capture those sides again.
    func startRetake() {
        guard case .retake(_, let sides, _) = phase, let first = sides.first else { return }
        retaking = sides
        if sides.contains(.front) { front = nil }
        if sides.contains(.back) { back = nil }
        phase = .idle
        captureMessage = nil
        step = first == .front ? .front : .back
    }

    private func upload(_ sides: [VerifySide], serverURL: String) {
        guard let front, let back else { return }
        let url = serverURL.trimmingCharacters(in: .whitespacesAndNewlines)
        let key = Self.demoApiKey
        task?.cancel()
        guard !key.isEmpty else {
            phase = .failed("No demo API key. Create one on the server (make company NAME=\"Demo\" CREDIT=100) and set CLARIVISION_DEMO_API_KEY in the Run scheme's environment. A real app gets its session from its backend.")
            return
        }
        phase = .running(.connecting)
        let open = session
        task = Task { [weak self] in
            guard let self else { return }
            let company = ClariVisionVerifyClient_iosKt.createCompanyClient(baseUrl: url, apiKey: key)
            let client = ClariVisionVerifyClient_iosKt.createVerifyClient(baseUrl: url)
            defer { client.close(); company.close() }
            do {
                var state: SessionState
                do {
                    state = try await self.send(client, company, open, sides, front, back)
                } catch let error as NSError where open != nil && Self.sessionUnusable(error) {
                    // The open session expired or ended meanwhile: start a new one with both photos.
                    state = try await self.send(client, company, nil, [.front, .back], front, back)
                }
                guard !Task.isCancelled else { return }
                switch state.status {
                case .done:
                    self.phase = .running(.reading)
                    self.session = nil
                    let report = VerifyReport(try await company.session(sessionId: state.sessionId))
                    guard !Task.isCancelled else { return }
                    self.phase = .done(report)
                    Haptics.notify(report.verdict == .verified ? .success : .warning)
                case .retakeRequired:
                    self.phase = .retake(message: state.error?.message ?? "Please take the photo again.", sides: state.retakeSides, attemptsLeft: Int(state.attemptsLeft))
                    Haptics.notify(.warning)
                case .failed, .expired:
                    self.session = nil // final: the next try needs a new session
                    self.phase = .done(VerifyReport(rejected: state.sessionId, message: Self.rejection(state)))
                    Haptics.notify(.error)
                default:
                    self.phase = .failed(state.error?.message ?? "The server is not ready (\(state.status.wire)). Try again.")
                }
            } catch {
                guard !Task.isCancelled else { return }
                self.phase = .failed(Self.describe(error, url: url))
                Haptics.notify(.error)
            }
        }
    }

    /// Creates a session when there is none, then uploads `sides` to it with its upload token.
    private func send(
        _ client: ClariVisionVerifyClient, _ company: ClariVisionCompanyClient, _ open: VerifySession?,
        _ sides: [VerifySide], _ front: CapturedSide, _ back: CapturedSide
    ) async throws -> SessionState {
        let s: VerifySession
        if let open { s = open } else { s = try await company.createSession(); session = s }
        phase = .running(.uploading)
        let onStatus: (VerificationStatus) -> Void = { status in
            Task { @MainActor in
                guard self.isRunning, status == .processing else { return }
                self.phase = .running(.reading)
            }
        }
        if sides.count == 1, let side = sides.first {
            return try await client.retake(session: s, side: side, jpegData: side == .front ? front.jpeg : back.jpeg, onStatus: onStatus)
        }
        return try await client.verify(session: s, frontJpeg: front.jpeg, backJpeg: back.jpeg, onStatus: onStatus)
    }

    private static func sessionUnusable(_ error: NSError) -> Bool {
        (error.userInfo["KotlinException"] as? VerifyException.Http)?.sessionUnusable ?? false
    }

    private static func rejection(_ s: SessionState) -> String {
        guard let e = s.error else { return "The server could not verify this card." }
        switch e.code {
        case 4003: return "Too many unclear photos. Start again with a new session."
        case 4008: return "The session expired before both photos arrived. Start again."
        case 3010: return "This ID card has expired."
        case 3101: return "The ID numbers on the front and back do not match."
        default: return e.message
        }
    }

    func cancelVerification() {
        task?.cancel()
        phase = .idle
    }

    /// Retake the back only, keeping the front.
    func retakeBack() {
        task?.cancel()
        back = nil
        phase = .idle
        captureMessage = nil
        step = .back
    }

    /// Back to the first step. The session is dropped.
    func restart() {
        task?.cancel()
        session = nil
        retaking = []
        front = nil
        back = nil
        phase = .idle
        captureMessage = nil
        step = .front
    }

    private static func describe(_ error: Error, url: String) -> String {
        let kotlin = (error as NSError).userInfo["KotlinException"]
        if kotlin is VerifyException.Timeout { return "The server took too long. Is its worker running?" }
        if kotlin is VerifyException.Network { return "Could not reach \(url). Check the address and that the server is running." }
        if let e = kotlin as? VerifyException.Http {
            switch e.errorCode?.intValue {
            case 4001: return "The server refused the demo API key or upload token. Check CLARIVISION_DEMO_API_KEY."
            case 4002: return "The demo company has no verifications left. Add credit on the server (make credit COMPANY=\"Demo\" AMOUNT=100)."
            case 4009, 4010: return "Too many verifications at once. Wait a minute and try again."
            default: return e.message ?? "Verification failed."
            }
        }
        if let e = kotlin as? VerifyException { return e.message ?? "Verification failed." }
        return error.localizedDescription
    }
}
