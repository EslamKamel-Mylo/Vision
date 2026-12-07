import SwiftUI
import PhotosUI
import MyloVision

// MARK: - Verify tab
//
// Guided NID check: scan the front, scan the back (the camera stays open between the two), then both
// sides go to a ClariVision verification server (clarivision-server) and the verdict is shown. In the
// Simulator there is no camera, so each side is a chosen photo run through the same scanner.

struct VerifyTab: View {
    @StateObject private var model = VerifyModel()
    @AppStorage("verifyServerURL") private var serverURL = SampleConfigKt.defaultVerifyServerUrl
    @State private var capturing = false
    @State private var pickedItem: PhotosPickerItem?
    @State private var processing = false

    var body: some View {
        ZStack {
            Nid.canvas.ignoresSafeArea()

            ScrollView {
                VStack(spacing: 0) {
                    header
                    Group {
                        if model.step == .verify { verifyContent } else { startContent }
                    }
                    .frame(maxWidth: 560)
                    .padding(.horizontal, 20)
                }
                .padding(.bottom, 24)
            }
            .scrollDismissesKeyboard(.interactively)

            if processing { ProcessingBadge().transition(.scale(scale: 0.9).combined(with: .opacity)) }
        }
        .environment(\.colorScheme, .dark)
        .animation(.spring(response: 0.45, dampingFraction: 0.85), value: model.step)
        .animation(.spring(response: 0.45, dampingFraction: 0.85), value: phaseKey)
        #if targetEnvironment(simulator)
        .photosPicker(isPresented: $capturing, selection: $pickedItem, matching: .images)
        .task(id: pickedItem) { await processPicked() }
        #else
        .fullScreenCover(isPresented: $capturing) {
            CaptureScreen(step: model.step, message: model.captureMessage) { result in
                model.accept(result, serverURL: serverURL)
                if model.step == .verify { capturing = false }
            } onClose: {
                capturing = false
            }
        }
        #endif
    }

    // MARK: Header

    private var header: some View {
        ZStack {
            StepTrack(current: model.step)
            HStack {
                if model.front != nil {
                    Button(action: model.restart) {
                        Image(systemName: "xmark")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundStyle(.white)
                            .frame(width: 36, height: 36)
                            .background(Nid.surfaceRaised, in: Circle())
                    }
                    .accessibilityLabel("Start over")
                    .transition(.opacity)
                }
                Spacer()
                if case .done(let report) = model.phase {
                    Text("#\(String(report.sessionId.prefix(6)))")
                        .font(.caption.monospaced())
                        .foregroundStyle(Nid.tertiary)
                }
            }
        }
        .frame(height: 56)
        .padding(.horizontal, 20)
        .padding(.top, 4)
    }

    // MARK: Capture steps

    private var startContent: some View {
        VStack(spacing: 0) {
            hero(model.front == nil ? "Verify a national ID" : "Now the back")
                .padding(.top, 24)

            HStack(spacing: 14) {
                SideSlot(title: "Front", captured: model.front, current: model.step == .front)
                SideSlot(title: "Back", captured: model.back, current: model.step == .back)
            }
            .padding(.top, 32)

            if let message = model.captureMessage {
                Label(message, systemImage: "exclamationmark.triangle.fill")
                    .font(.footnote)
                    .foregroundStyle(Nid.orange)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.top, 16)
            }

            Button { capturing = true } label: {
                Label(captureTitle, systemImage: Self.isSimulator ? "photo.on.rectangle" : "camera.viewfinder")
            }
            .buttonStyle(NidPrimaryButtonStyle())
            .padding(.top, 24)
            .accessibilityIdentifier("captureSide")

            NidPanel(title: "Connection") { ServerRow(url: $serverURL) }
                .padding(.top, 32)
            Text("Both sides are sent only to this server.")
                .font(.caption)
                .foregroundStyle(Nid.tertiary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 4)
                .padding(.top, 8)
        }
    }

    private var captureTitle: String {
        let side = model.step == .front ? "front" : "back"
        return Self.isSimulator ? "Choose the \(side) photo" : "Scan the \(side)"
    }

    // MARK: Verify step

    @ViewBuilder
    private var verifyContent: some View {
        switch model.phase {
        case .running(let stage): verifying(stage)
        case .idle: ready
        case .failed(let message): couldNotVerify(message)
        case .retake(let message, let sides, let attemptsLeft): retakeNeeded(message, sides, attemptsLeft)
        case .done(let report): result(report)
        }
    }

    /// The server could not use a photo (blurred, glare, cropped, wrong side...): take it again, same session.
    private func retakeNeeded(_ message: String, _ sides: [VerifySide], _ attemptsLeft: Int) -> some View {
        let which = sides.count == 1 ? (sides[0] == .front ? "the front" : "the back") : "both sides"
        return VStack(spacing: 0) {
            ScanningCards(front: model.front?.preview, back: model.back?.preview, scanning: false)
                .padding(.horizontal, 8)
                .padding(.top, 24)
            hero("Retake \(which)", "\(message). Hold the card flat, fill the frame, and avoid reflections.")
                .padding(.top, 32)
            Text(attemptsLeft == 1 ? "1 attempt left" : "\(attemptsLeft) attempts left")
                .font(.caption)
                .foregroundStyle(Nid.tertiary)
                .padding(.top, 12)
            Button("Retake \(which)") { model.startRetake(); capturing = true }
                .buttonStyle(NidPrimaryButtonStyle())
                .padding(.top, 24)
            Button("Start over", action: model.restart)
                .buttonStyle(NidTextButtonStyle())
                .padding(.top, 10)
        }
    }

    private func verifying(_ stage: VerifyStage) -> some View {
        VStack(spacing: 0) {
            ScanningCards(front: model.front?.preview, back: model.back?.preview, scanning: true)
                .padding(.horizontal, 8)
                .padding(.top, 24)
            hero("Verifying identity")
                .padding(.top, 32)
            NidPanel(title: nil) { StageTimeline(current: stage) }
                .padding(.top, 24)
            Text(Self.hostLabel(serverURL))
                .font(.caption.monospaced())
                .foregroundStyle(Nid.tertiary)
                .padding(.top, 10)
            Button("Cancel", action: model.cancelVerification)
                .buttonStyle(NidTextButtonStyle())
                .padding(.top, 16)
        }
    }

    /// Back from a cancel: both sides captured, nothing sent yet.
    private var ready: some View {
        VStack(spacing: 0) {
            ScanningCards(front: model.front?.preview, back: model.back?.preview, scanning: false)
                .padding(.horizontal, 8)
                .padding(.top, 24)
            hero("Ready to verify", "Both sides are sent only to this server.")
                .padding(.top, 32)
            NidPanel(title: "Connection") { ServerRow(url: $serverURL) }
                .padding(.top, 24)
            Button("Verify identity") { model.verify(serverURL: serverURL) }
                .buttonStyle(NidPrimaryButtonStyle())
                .padding(.top, 24)
            Button("Retake the back", action: model.retakeBack)
                .buttonStyle(NidTextButtonStyle())
                .padding(.top, 10)
        }
    }

    private func couldNotVerify(_ message: String) -> some View {
        VStack(spacing: 0) {
            VerdictBadge(verdict: nil).padding(.top, 24)
            hero("Couldn’t verify", message).padding(.top, 20)
            NidPanel(title: "Connection") { ServerRow(url: $serverURL) }
                .padding(.top, 24)
            Text("Use the server computer’s Wi-Fi address, with this device on the same network. The Simulator can use localhost.")
                .font(.caption)
                .foregroundStyle(Nid.tertiary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 4)
                .padding(.top, 8)
            Button("Try again") { model.verify(serverURL: serverURL) }
                .buttonStyle(NidPrimaryButtonStyle())
                .padding(.top, 24)
            Button("Retake the back") { model.retakeBack(); capturing = true }
                .buttonStyle(NidSecondaryButtonStyle())
                .padding(.top, 10)
        }
    }

    private func result(_ report: VerifyReport) -> some View {
        VStack(spacing: 24) {
            VStack(spacing: 16) {
                VerdictBadge(verdict: report.verdict)
                hero(report.headline, report.message)
            }
            .padding(.top, 16)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("verifyVerdict")

            if report.verdict != .rejected { IdentityCard(report: report) }

            if !report.checks.isEmpty {
                NidPanel(title: "Checks") {
                    ForEach(Array(report.checks.enumerated()), id: \.element.id) { i, check in
                        if i > 0 { PanelDivider() }
                        CheckRow(check: check)
                    }
                }
            }

            ForEach([VerifySide.front, VerifySide.back], id: \.self) { side in
                let fields = report.fields.filter { $0.side == side }
                if !fields.isEmpty {
                    NidPanel(title: side == .front ? "Read from the front" : "Read from the back") {
                        ForEach(Array(fields.enumerated()), id: \.element.id) { i, field in
                            if i > 0 { PanelDivider() }
                            FieldRow(field: field)
                        }
                    }
                }
            }
            if report.verdict != .rejected && report.fields.isEmpty {
                Text("This server checks the card but does not read its text yet.")
                    .font(.footnote).foregroundStyle(Nid.tertiary).multilineTextAlignment(.center)
            }

            NidPanel(title: "Captured") { CapturedPair(front: model.front, back: model.back) }

            VStack(spacing: 10) {
                Button(report.verdict == .verified ? "Scan another ID" : "Start over", action: model.restart)
                    .buttonStyle(NidPrimaryButtonStyle())
                Button("Verify again") { model.verify(serverURL: serverURL) }
                    .buttonStyle(NidTextButtonStyle())
            }
        }
    }

    // MARK: Parts

    private func hero(_ title: String, _ message: String? = nil) -> some View {
        VStack(spacing: 8) {
            Text(title).font(.system(size: 28, weight: .bold)).foregroundStyle(.white)
            if let message, !message.isEmpty {
                Text(message).font(.system(size: 16)).foregroundStyle(Nid.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 12)
            }
        }
        .multilineTextAlignment(.center)
    }

    private var phaseKey: Int {
        switch model.phase {
        case .idle: return 0
        case .running: return 1
        case .failed: return 2
        case .done: return 3
        case .retake: return 4
        }
    }

    private static var isSimulator: Bool {
        #if targetEnvironment(simulator)
        return true
        #else
        return false
        #endif
    }

    private static func hostLabel(_ url: String) -> String {
        var s = url.trimmingCharacters(in: .whitespacesAndNewlines)
        for prefix in ["http://", "https://"] where s.hasPrefix(prefix) { s.removeFirst(prefix.count) }
        while s.hasSuffix("/") { s.removeLast() }
        return s
    }

    /// Simulator: no camera, so a chosen photo goes through the same scanner (crop + checks).
    private func processPicked() async {
        guard let item = pickedItem, let data = try? await item.loadTransferable(type: Data.self) else { return }
        pickedItem = nil
        processing = true
        IosInteropKt.processPhoto(scanner: Scanner.shared, data: data) { result in
            processing = false
            model.accept(result, serverURL: serverURL)
        }
    }
}

// MARK: - Camera

/// Live camera for the current side. Stays open from the front to the back (the scanner is rebuilt for
/// each side); the step track shows where the flow is.
private struct CaptureScreen: View {
    let step: VerifyStep
    let message: String?
    let onResult: (ScanResult) -> Void
    let onClose: () -> Void

    var body: some View {
        ZStack {
            ScannerView(requiredSide: step == .back ? .back : .front, showDebugCorners: false) { result in
                if result is ScanResult.Success { onResult(result) }
            }
            .id(step)
            .ignoresSafeArea()

            VStack(spacing: 0) {
                ZStack {
                    StepTrack(current: step)
                    HStack {
                        Button(action: onClose) {
                            Image(systemName: "xmark")
                                .font(.system(size: 15, weight: .bold))
                                .foregroundStyle(.white)
                                .frame(width: 36, height: 36)
                                .background(.ultraThinMaterial, in: Circle())
                        }
                        .accessibilityLabel("Close")
                        Spacer()
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                Spacer()
                VStack(spacing: 4) {
                    Text(step == .back ? "Back of the ID" : "Front of the ID")
                        .font(.system(size: 22, weight: .bold))
                    Text(message ?? "Hold the card inside the frame. It captures by itself.")
                        .font(.footnote)
                        .foregroundStyle(message == nil ? Color.white.opacity(0.75) : Nid.orange)
                        .multilineTextAlignment(.center)
                }
                .foregroundStyle(.white)
                .padding(.horizontal, 32)
                .padding(.top, 40)
                .padding(.bottom, 28)
                .frame(maxWidth: .infinity)
                .background(LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
            }
            .environment(\.colorScheme, .dark)
        }
        .background(Color.black)
        .animation(.easeInOut(duration: 0.25), value: step)
    }
}
