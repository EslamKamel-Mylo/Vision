import SwiftUI
import PhotosUI
import MyloVision

// MARK: - Verify tab
//
// Capture the front and the back of the ID on the device, then send both to a ClariVision verification
// server (clarivision-server) and show what it read. The Simulator reaches the Mac at localhost:8000;
// on a device, enter the Mac's Wi-Fi address (`make api` listens there).

/// One captured side: the JPEG that is uploaded and a card-only preview.
struct CapturedSide {
    let jpeg: Data
    let preview: UIImage?
}

@MainActor
final class VerifyModel: ObservableObject {
    enum Phase {
        case idle
        case running(VerificationStatus?)
        case finished(VerificationResult)
        case error(String)
    }

    @Published var front: CapturedSide?
    @Published var back: CapturedSide?
    @Published var phase: Phase = .idle
    @Published var captureMessage: String?

    var isRunning: Bool { if case .running = phase { return true } else { return false } }
    var canVerify: Bool { front != nil && back != nil && !isRunning }

    /// Keeps a successful capture of `side`; explains anything else.
    func accept(_ result: ScanResult, for side: DocumentSide) {
        guard let ok = result as? ScanResult.Success else {
            captureMessage = ScanOutcome(result).message
            Haptics.notify(.error)
            return
        }
        if ok.document.side != side && ok.document.side != .unknown {
            captureMessage = "That is the \(ok.document.side.name.lowercased()) of the card. Use the \(side.name.lowercased())."
            ok.document.wipe()
            Haptics.notify(.error)
            return
        }
        let jpeg = IosInteropKt.imageData(document: ok.document)
        let outcome = ScanOutcome(result) // copies the preview and wipes the document buffers
        let captured = CapturedSide(jpeg: jpeg, preview: outcome.image)
        if side == .front { front = captured } else { back = captured }
        captureMessage = nil
        phase = .idle
        Haptics.notify(.success)
    }

    func verify(serverURL: String) async {
        guard let front, let back else { return }
        let url = serverURL.trimmingCharacters(in: .whitespacesAndNewlines)
        phase = .running(nil)
        let client = ClariVisionVerifyClient_iosKt.createVerifyClient(baseUrl: url)
        defer { client.close() }
        do {
            let result = try await client.verify(frontJpeg: front.jpeg, backJpeg: back.jpeg) { [weak self] status in
                Task { @MainActor in
                    guard let self, self.isRunning else { return }
                    self.phase = .running(status)
                }
            }
            phase = .finished(result)
            Haptics.notify(result.status == .done ? .success : .warning)
        } catch {
            phase = .error(Self.describe(error))
            Haptics.notify(.error)
        }
    }

    func reset() {
        front = nil
        back = nil
        phase = .idle
        captureMessage = nil
    }

    private static func describe(_ error: Error) -> String {
        let kotlin = (error as NSError).userInfo["KotlinException"]
        if kotlin is VerifyException.Timeout { return "The server is still processing. Is its worker running?" }
        if let e = kotlin as? VerifyException { return e.message ?? "Verification failed" }
        return error.localizedDescription
    }
}

struct VerifyTab: View {
    @StateObject private var model = VerifyModel()
    @AppStorage("verifyServerURL") private var serverURL = SampleConfigKt.defaultVerifyServerUrl
    @State private var capturing: DocumentSide?
    @State private var pickedItem: PhotosPickerItem?
    @State private var pickingSide: DocumentSide = .front
    @State private var processing = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    SideRow(title: "Front", captured: model.front) { start(.front) }
                    SideRow(title: "Back", captured: model.back) { start(.back) }
                } header: {
                    Text("Capture")
                } footer: {
                    if let message = model.captureMessage {
                        Label(message, systemImage: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                    }
                }

                Section {
                    LabeledContent("Server") {
                        TextField("http://localhost:8000", text: $serverURL)
                            .multilineTextAlignment(.trailing)
                            .keyboardType(.URL)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .foregroundStyle(.secondary)
                            .disabled(model.isRunning)
                            .accessibilityIdentifier("serverURL")
                    }
                } header: {
                    Text("Server Verification")
                } footer: {
                    Text("Both sides are uploaded to this server only. Use your own ClariVision server.")
                }

                VerificationSections(phase: model.phase)
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Verify")
            .toolbar {
                if model.front != nil || model.back != nil {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Reset") { model.reset() }.disabled(model.isRunning)
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                Button {
                    Task { await model.verify(serverURL: serverURL) }
                } label: {
                    HStack(spacing: 10) {
                        if model.isRunning { ProgressView().tint(.white) }
                        Text(model.isRunning ? "Verifying…" : "Verify with Server").font(.headline)
                    }
                    .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
                .disabled(!model.canVerify)
                .padding(.horizontal, 20)
                .padding(.top, 10)
                .padding(.bottom, 6)
                .background(.bar)
                .accessibilityIdentifier("verifyWithServer")
            }
            .overlay {
                if processing { ProcessingBadge().transition(.scale(scale: 0.9).combined(with: .opacity)) }
            }
        }
        #if targetEnvironment(simulator)
        .photosPicker(isPresented: Binding(get: { capturing != nil }, set: { if !$0 { capturing = nil } }), selection: $pickedItem, matching: .images)
        .task(id: pickedItem) { await processPicked() }
        #else
        .fullScreenCover(isPresented: Binding(get: { capturing != nil }, set: { if !$0 { capturing = nil } })) {
            if let side = capturing {
                CaptureScreen(side: side) { result in
                    capturing = nil
                    model.accept(result, for: side)
                } onClose: {
                    capturing = nil
                }
            }
        }
        #endif
    }

    private func start(_ side: DocumentSide) {
        pickingSide = side
        capturing = side
    }

    /// Simulator: no camera, so a chosen photo goes through the same scanner (crop + checks).
    private func processPicked() async {
        guard let item = pickedItem, let data = try? await item.loadTransferable(type: Data.self) else { return }
        let side = pickingSide
        pickedItem = nil
        processing = true
        IosInteropKt.processPhoto(scanner: Scanner.shared, data: data) { result in
            processing = false
            model.accept(result, for: side)
        }
    }
}

/// Live camera for one side, with a title and a close button.
private struct CaptureScreen: View {
    let side: DocumentSide
    let onResult: (ScanResult) -> Void
    let onClose: () -> Void

    var body: some View {
        ZStack(alignment: .top) {
            ScannerView(requiredSide: side, showDebugCorners: false) { result in
                if result is ScanResult.Success { onResult(result) }
            }
            .ignoresSafeArea()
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
                Text(side == .front ? "Front of the ID" : "Back of the ID")
                    .font(.headline)
                    .foregroundStyle(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(.ultraThinMaterial, in: Capsule())
                Spacer()
                Color.clear.frame(width: 36, height: 36)
            }
            .environment(\.colorScheme, .dark)
            .padding(.horizontal, 16)
            .padding(.top, 8)
        }
        .background(Color.black)
    }
}

/// A side slot: thumbnail (or placeholder) and a capture / retake action.
private struct SideRow: View {
    let title: String
    let captured: CapturedSide?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Group {
                    if let image = captured?.preview {
                        Image(uiImage: image).resizable().scaledToFill()
                    } else {
                        Image(systemName: "person.text.rectangle")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(width: 64, height: 41)
                .background(Color(.tertiarySystemFill))
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))

                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.body).foregroundStyle(.primary)
                    Text(captured == nil ? "Not captured" : "Captured · \(captured!.jpeg.count / 1024) KB")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                Spacer(minLength: 8)
                Text(captured == nil ? "Capture" : "Retake")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Color.accentColor)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("capture\(title)")
    }
}

/// Status while running; then the verdict and the fields per side.
private struct VerificationSections: View {
    let phase: VerifyModel.Phase

    var body: some View {
        switch phase {
        case .idle:
            EmptyView()
        case .running(let status):
            Section {
                HStack(spacing: 12) {
                    ProgressView()
                    Text(Self.progressText(status))
                }
            }
        case .error(let message):
            Section {
                VerdictRow(symbol: "exclamationmark.triangle.fill", tint: .orange, title: "Could not verify", message: message)
            }
        case .finished(let r):
            Section {
                if r.status != .done {
                    VerdictRow(symbol: "xmark.octagon.fill", tint: .red, title: "Not verified",
                               message: r.error.map { e in e.message + (e.side.map { " (\($0.wire))" } ?? "") } ?? "The server could not process the card.")
                } else if r.needsReview {
                    VerdictRow(symbol: "exclamationmark.triangle.fill", tint: .orange, title: "Needs review", message: "Some fields need a person to check them.")
                } else {
                    VerdictRow(symbol: "checkmark.seal.fill", tint: .green, title: "Verified", message: "All fields read with high confidence.")
                }
                LabeledContent("Session") { Text(String(r.id.prefix(8))).monospaced() }
            } header: {
                Text("Result")
            }
            if r.status == .done {
                SideSection(title: "Front", side: r.front)
                SideSection(title: "Back", side: r.back)
                if let checks = r.crossChecks, !checks.isEmpty {
                    Section("Cross Checks") {
                        ForEach(checks.keys.sorted(), id: \.self) { name in
                            LabeledContent(fieldLabel(name), value: String(describing: checks[name]!).prefix(40).description)
                        }
                    }
                }
            }
        }
    }

    private static func progressText(_ status: VerificationStatus?) -> String {
        switch status {
        case nil: return "Creating session…"
        case .awaitingImages?: return "Uploading front and back…"
        case .processing?: return "Reading the card…"
        default: return "Finishing…"
        }
    }
}

private struct SideSection: View {
    let title: String
    let side: SideResult?

    var body: some View {
        if let side {
            Section {
                LabeledContent("Recognised as", value: side.detectedSide ?? "–")
                if let c = side.confidence {
                    LabeledContent("Card confidence") { Text(c.doubleValue, format: .percent.precision(.fractionLength(0))).monospacedDigit() }
                }
                if side.flipped { LabeledContent("Orientation", value: "Turned upright") }
                ForEach(side.fieldList, id: \.name) { FieldRow(field: $0) }
            } header: {
                Text(title)
            } footer: {
                if side.fieldList.isEmpty { Text("This server does not read text fields yet.") }
            }
        }
    }
}

private struct VerdictRow: View {
    let symbol: String
    let tint: Color
    let title: String
    let message: String

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: symbol)
                .font(.title2)
                .foregroundStyle(tint)
                .symbolRenderingMode(.hierarchical)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline)
                Text(message).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("verifyVerdict")
    }
}

/// Name and value, with a confidence / review badge.
private struct FieldRow: View {
    let field: VerifiedField

    private var badge: (String, Color) {
        if field.valid?.boolValue == false { return ("Invalid", .red) }
        if field.needsReview { return ("Review", .orange) }
        return ("\(Int(field.confidence * 100))%", .green)
    }

    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(fieldLabel(field.name)).font(.subheadline).foregroundStyle(.secondary)
                Text(field.value ?? "Unreadable")
                    .foregroundStyle(field.value == nil ? .secondary : .primary)
                    .textSelection(.enabled)
            }
            Spacer(minLength: 8)
            Text(badge.0)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(badge.1)
                .padding(.horizontal, 10)
                .padding(.vertical, 4)
                .background(badge.1.opacity(0.15), in: Capsule())
        }
        .padding(.vertical, 2)
    }
}

private let fieldLabels = [
    "national_id": "National ID", "name": "Name", "address": "Address", "issue_date": "Issue date",
    "expiry_date": "Expiry date", "job": "Job", "gender": "Gender", "religion": "Religion",
    "marital_status": "Marital status",
]

private func fieldLabel(_ name: String) -> String {
    if let label = fieldLabels[name] { return label }
    let text = name.replacingOccurrences(of: "_", with: " ")
    return text.prefix(1).uppercased() + text.dropFirst()
}
