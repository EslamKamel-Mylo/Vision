import SwiftUI
import PhotosUI
import MyloVision

@main
struct VisionSampleApp: App {
    var body: some Scene {
        WindowGroup { ContentView() }
    }
}

/// One scanner for the app (immutable and thread-safe).
enum Scanner {
    static let shared: EgyptianIdScanner = IosInteropKt.createTestScanner()
}

struct ContentView: View {
    var body: some View {
        TabView {
            ScanTab()
                .tabItem { Label("Scan", systemImage: "viewfinder") }
            PhotosTab()
                .tabItem { Label("Photos", systemImage: "photo.on.rectangle.angled") }
            VerifyTab()
                .tabItem { Label("Verify", systemImage: "checkmark.shield") }
        }
    }
}

// MARK: - Side filter

enum SideFilter: String, CaseIterable, Identifiable {
    case any = "Any", front = "Front", back = "Back"
    var id: String { rawValue }
    var documentSide: DocumentSide? {
        switch self {
        case .any: return nil
        case .front: return DocumentSide.front
        case .back: return DocumentSide.back
        }
    }
}

// MARK: - Scan tab

struct ScanTab: View {
    @State private var side: SideFilter = .any
    @State private var showCorners = false
    @State private var outcome: ScanOutcome?
    @State private var session = UUID()          // new id = fresh scanner
    @State private var pickedItem: PhotosPickerItem?
    @State private var simulatedPhoto: Data?

    var body: some View {
        #if targetEnvironment(simulator)
        simulatorBody
        #else
        cameraBody
        #endif
    }

    // Real device: live camera with auto-capture.
    private var cameraBody: some View {
        ZStack(alignment: .bottom) {
            ScannerView(requiredSide: side.documentSide, showDebugCorners: showCorners) { result in
                deliver(result)
            }
            .id(session)
            .ignoresSafeArea(edges: .top)

            ScanControls(side: $side, showCorners: $showCorners)
                .padding(.bottom, 12)
        }
        .background(Color.black)
        .onChange(of: side) { _ in session = UUID() }
        .onChange(of: showCorners) { _ in session = UUID() }
        .sheet(item: $outcome, onDismiss: { session = UUID() }) { outcome in
            ResultView(outcome: outcome, primaryTitle: "Scan Again") { self.outcome = nil }
        }
    }

    // Simulator: no camera, so a chosen photo is replayed as a live feed through the real scanner.
    private var simulatorBody: some View {
        NavigationStack {
            EmptyStateView(
                symbol: "camera.viewfinder",
                title: "Live Scan",
                message: "The Simulator has no camera. Choose a photo of an ID card and it will be replayed as a live camera feed."
            ) {
                VStack(spacing: 14) {
                    PhotosPicker(selection: $pickedItem, matching: .images) {
                        Label("Choose Photo", systemImage: "photo.on.rectangle")
                            .frame(maxWidth: 280)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .accessibilityIdentifier("simulatePhoto")

                    Picker("Side", selection: $side) {
                        ForEach(SideFilter.allCases) { Text($0.rawValue).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .frame(maxWidth: 280)
                }
            }
            .navigationTitle("Scan")
        }
        .task(id: pickedItem) {
            guard let item = pickedItem, let data = try? await item.loadTransferable(type: Data.self) else { return }
            simulatedPhoto = data
            pickedItem = nil
        }
        .fullScreenCover(isPresented: Binding(get: { simulatedPhoto != nil }, set: { if !$0 { simulatedPhoto = nil } })) {
            if let photo = simulatedPhoto {
                SimulatedScanScreen(photo: photo, requiredSide: side.documentSide, showCorners: $showCorners) { result in
                    simulatedPhoto = nil
                    deliver(result)
                } onClose: {
                    simulatedPhoto = nil
                }
            }
        }
        .sheet(item: $outcome) { outcome in
            ResultView(outcome: outcome, primaryTitle: "Done") { self.outcome = nil }
        }
    }

    private func deliver(_ result: ScanResult) {
        let o = ScanOutcome(result)
        Haptics.notify(o.succeeded ? .success : .error)
        withAnimation(.spring(response: 0.45, dampingFraction: 0.85)) { outcome = o }
    }
}

/// Frosted control bar over the camera.
struct ScanControls: View {
    @Binding var side: SideFilter
    @Binding var showCorners: Bool

    var body: some View {
        HStack(spacing: 12) {
            Picker("Side", selection: $side) {
                ForEach(SideFilter.allCases) { Text($0.rawValue).tag($0) }
            }
            .pickerStyle(.segmented)
            .frame(width: 210)

            Button {
                showCorners.toggle()
            } label: {
                Image(systemName: showCorners ? "scope" : "viewfinder")
                    .font(.system(size: 17, weight: .semibold))
                    .frame(width: 36, height: 36)
                    .foregroundStyle(showCorners ? Color.accentColor : .primary)
            }
            .accessibilityLabel(showCorners ? "Hide debug corners" : "Show debug corners")
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(.ultraThinMaterial, in: Capsule())
        .environment(\.colorScheme, .dark)
    }
}

/// Full-screen simulated camera with a close button.
struct SimulatedScanScreen: View {
    let photo: Data
    let requiredSide: DocumentSide?
    @Binding var showCorners: Bool
    let onResult: (ScanResult) -> Void
    let onClose: () -> Void

    var body: some View {
        ZStack(alignment: .topLeading) {
            SimulatedScannerView(photo: photo, requiredSide: requiredSide, showDebugCorners: showCorners, onResult: onResult)
                .ignoresSafeArea()
            Button(action: onClose) {
                Image(systemName: "xmark")
                    .font(.system(size: 15, weight: .bold))
                    .foregroundStyle(.white)
                    .frame(width: 36, height: 36)
                    .background(.ultraThinMaterial, in: Circle())
            }
            .environment(\.colorScheme, .dark)
            .padding(.leading, 16)
            .padding(.top, 8)
            .accessibilityLabel("Close")
            .accessibilityIdentifier("closeSimulation")
        }
        .background(Color.black)
        .statusBarHidden()
    }
}

// MARK: - Photos tab

struct PhotosTab: View {
    @State private var item: PhotosPickerItem?
    @State private var busy = false
    @State private var outcome: ScanOutcome?

    var body: some View {
        NavigationStack {
            EmptyStateView(
                symbol: "person.text.rectangle",
                title: "Check a Photo",
                message: "Pick a photo of an Egyptian national ID, front or back. It is processed entirely on this device."
            ) {
                PhotosPicker(selection: $item, matching: .images) {
                    Label("Choose Photo", systemImage: "photo.on.rectangle")
                        .frame(maxWidth: 280)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
                .disabled(busy)
                .accessibilityIdentifier("choosePhoto")
            }
            .overlay {
                if busy { ProcessingBadge().transition(.scale(scale: 0.9).combined(with: .opacity)) }
            }
            .animation(.spring(response: 0.35, dampingFraction: 0.8), value: busy)
            .navigationTitle("Photos")
        }
        .task(id: item) { await process(item) }
        .sheet(item: $outcome) { outcome in
            ResultView(outcome: outcome, primaryTitle: "Done") { self.outcome = nil }
        }
    }

    private func process(_ item: PhotosPickerItem?) async {
        guard let item, let data = try? await item.loadTransferable(type: Data.self) else { return }
        busy = true
        IosInteropKt.processPhoto(scanner: Scanner.shared, data: data) { result in
            busy = false
            self.item = nil
            let o = ScanOutcome(result)
            Haptics.notify(o.succeeded ? .success : .error)
            outcome = o
        }
    }
}

struct ProcessingBadge: View {
    var body: some View {
        VStack(spacing: 12) {
            ProgressView().controlSize(.large)
            Text("Processing").font(.subheadline.weight(.medium)).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 28)
        .padding(.vertical, 22)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }
}

// MARK: - Result

/// Plain Swift snapshot of a scan result (the document buffers are wiped right after copying).
struct ScanOutcome: Identifiable {
    struct Metric: Identifiable { let name: String; let value: Double; var id: String { name } }

    let id = UUID()
    let succeeded: Bool
    let image: UIImage?
    let side: String?
    let message: String
    let confidence: Double?
    let output: String?
    let metrics: [Metric]
    let overall: Double?
    let issues: [String]
    let timings: [(String, Int64)]

    init(_ result: ScanResult) {
        if let ok = result as? ScanResult.Success {
            let doc = ok.document
            let q = doc.quality
            succeeded = true
            image = Self.cardOnly(UIImage(data: IosInteropKt.imageData(document: doc)), bounds: doc.cardBounds)
            side = doc.side.name.capitalized
            message = "Captured"
            confidence = Double(ok.detection.confidence)
            output = "\(doc.width) × \(doc.height) \(doc.format.name) · \(doc.image.size / 1024) KB"
            metrics = Self.metrics(q)
            overall = Double(q.overallScore)
            issues = q.issues.map { Self.issueText($0.name) }.sorted()
            let t = doc.timings
            timings = [("Total", t.totalMs), ("Detect", t.detectMs), ("Warp", t.warpMs), ("Enhance", t.enhanceMs), ("Encode", t.encodeMs)]
            doc.wipe()
        } else {
            let fail = result as! ScanResult.Failure
            succeeded = false
            image = nil
            side = fail.detection.map { $0.side.name.capitalized }
            confidence = fail.detection.map { Double($0.confidence) }
            output = nil
            metrics = fail.detection?.quality.map(Self.metrics) ?? []
            overall = fail.detection?.quality.map { Double($0.overallScore) }
            issues = (fail.detection?.quality?.issues.map { Self.issueText($0.name) } ?? []).sorted()
            message = Self.failureText(fail.error, issues: issues, side: side)
            timings = []
        }
    }

    private static func metrics(_ q: DocumentQuality) -> [Metric] {
        [Metric(name: "Sharpness", value: Double(q.sharpnessScore)),
         Metric(name: "Brightness", value: Double(q.brightnessScore)),
         Metric(name: "Glare", value: Double(q.glareScore)),
         Metric(name: "Even lighting", value: Double(q.uniformityScore)),
         Metric(name: "Completeness", value: Double(q.completenessScore)),
         Metric(name: "Resolution", value: Double(q.resolutionScore))]
    }

    /// The output image keeps a margin of real surroundings around the card; the preview shows the card only.
    private static func cardOnly(_ image: UIImage?, bounds: MyloVision.Rect) -> UIImage? {
        guard let image, let cg = image.cgImage else { return image }
        let s = CGFloat(cg.width) / max(image.size.width, 1)
        let r = CGRect(x: CGFloat(bounds.left) * s, y: CGFloat(bounds.top) * s,
                       width: CGFloat(bounds.right - bounds.left) * s, height: CGFloat(bounds.bottom - bounds.top) * s).integral
        guard let cropped = cg.cropping(to: r) else { return image }
        return UIImage(cgImage: cropped, scale: image.scale, orientation: image.imageOrientation)
    }

    /// Plain-language reason, phrased as what to do next.
    private static func failureText(_ error: ScanError, issues: [String], side: String?) -> String {
        switch error {
        case is ScanError.LowQuality:
            return issues.isEmpty ? "Image quality is too low. Try again in better light."
                : "Retake the photo: " + issues.joined(separator: ", ").lowercased() + "."
        case is ScanError.DocumentIncomplete: return "Part of the card is outside the photo. Keep all four corners in view."
        case is ScanError.NoDocumentFound: return "No Egyptian national ID was found in this photo."
        case is ScanError.WrongSide:
            guard let side else { return "This is the other side of the card. Turn it over and try again." }
            let other = side.lowercased() == "front" ? "back" : "front"
            return "You scanned the \(side.lowercased()) of the card. Turn it over and scan the \(other)."
        default: return error.message
        }
    }

    private static func issueText(_ raw: String) -> String {
        let text = raw.replacingOccurrences(of: "_", with: " ").lowercased()
        return text.prefix(1).uppercased() + text.dropFirst()
    }
}

struct ResultView: View {
    let outcome: ScanOutcome
    let primaryTitle: String
    let onPrimary: () -> Void

    var body: some View {
        NavigationStack {
            List {
                // In a header (not a row) so the card floats on the background, with no grouped panel.
                Section {
                } header: {
                    VStack(spacing: 22) {
                        if let image = outcome.image {
                            CardPreview(image: image)
                                .padding(.horizontal, 4)
                        }
                        StatusHeader(outcome: outcome)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 12)
                    .padding(.bottom, 4)
                    .textCase(nil)
                    .foregroundStyle(.primary)
                }

                if let overall = outcome.overall {
                    Section {
                        QualitySummaryRow(overall: overall, issues: outcome.issues, blocking: !outcome.succeeded)
                        ForEach(outcome.metrics) { MetricRow(metric: $0) }
                    } header: {
                        Text("Quality")
                    }
                }

                if outcome.side != nil || outcome.output != nil {
                    Section("Document") {
                        if let side = outcome.side { LabeledContent("Side", value: side) }
                        if let c = outcome.confidence {
                            LabeledContent("Confidence") { Text(c, format: .percent.precision(.fractionLength(0))).monospacedDigit() }
                        }
                        if let output = outcome.output { LabeledContent("Image", value: output) }
                    }
                }

                Section {
                    if !outcome.timings.isEmpty {
                        DisclosureGroup("Technical details") {
                            ForEach(outcome.timings, id: \.0) { name, ms in
                                LabeledContent(name) { Text("\(ms) ms").monospacedDigit() }
                            }
                        }
                    }
                } footer: {
                    Label("Processed entirely on this device. Nothing is uploaded.", systemImage: "lock.fill")
                        .font(.footnote)
                        .padding(.top, 4)
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Scan Result")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if let image = outcome.image {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        ShareLink(item: Image(uiImage: image), preview: SharePreview("National ID", image: Image(uiImage: image)))
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                Button(action: onPrimary) {
                    Text(primaryTitle).font(.headline).frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
                .padding(.horizontal, 20)
                .padding(.top, 10)
                .padding(.bottom, 6)
                .background(.bar)
                .accessibilityIdentifier("primaryAction")
            }
        }
        .presentationDragIndicator(.visible)
    }
}

struct StatusHeader: View {
    let outcome: ScanOutcome

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: outcome.succeeded ? "checkmark.seal.fill" : "exclamationmark.triangle.fill")
                .font(.title2)
                .foregroundStyle(outcome.succeeded ? Color.green : Color.orange)
                .symbolRenderingMode(.hierarchical)
            VStack(alignment: .leading, spacing: 2) {
                Text(outcome.succeeded ? "\(outcome.side ?? "ID") side captured" : "Not captured")
                    .font(.headline)
                Text(outcome.succeeded ? "Cropped and straightened on device" : outcome.message)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 4) // the section header already applies the list's leading inset
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("resultText")
    }
}

/// Verdict first: a ring gauge with a rating and what (if anything) needs attention.
struct QualitySummaryRow: View {
    let overall: Double
    let issues: [String]
    /// The issues stopped the capture (failure) rather than being minor notes on a success.
    let blocking: Bool

    private var verdict: String {
        if issues.isEmpty { return "All checks passed" }
        let list = issues.joined(separator: ", ").lowercased()
        return blocking ? "Needs attention: \(list)" : "Minor: \(list)"
    }

    private var rating: (String, Color) {
        switch overall {
        case 0.9...: return ("Excellent", .green)
        case 0.75..<0.9: return ("Good", .green)
        case 0.5..<0.75: return ("Fair", .orange)
        default: return ("Poor", .red)
        }
    }

    var body: some View {
        HStack(spacing: 14) {
            ZStack {
                Circle().stroke(Color(.systemFill), lineWidth: 5)
                Circle()
                    .trim(from: 0, to: min(max(overall, 0), 1))
                    .stroke(rating.1, style: StrokeStyle(lineWidth: 5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                Text(overall, format: .percent.precision(.fractionLength(0)))
                    .font(.system(size: 13, weight: .semibold, design: .rounded))
                    .monospacedDigit()
            }
            .frame(width: 48, height: 48)
            VStack(alignment: .leading, spacing: 2) {
                Text("\(rating.0) quality").font(.headline)
                Text(verdict)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 6)
        .accessibilityElement(children: .combine)
    }
}

struct MetricRow: View {
    let metric: ScanOutcome.Metric

    private var tint: Color {
        metric.value >= 0.75 ? .green : (metric.value >= 0.45 ? .orange : .red)
    }

    var body: some View {
        HStack(spacing: 12) {
            Text(metric.name)
            Spacer(minLength: 8)
            ProgressView(value: min(max(metric.value, 0), 1))
                .tint(tint)
                .frame(width: 96)
            Text(metric.value, format: .percent.precision(.fractionLength(0)))
                .font(.subheadline)
                .monospacedDigit()
                .foregroundStyle(.secondary)
                .frame(width: 44, alignment: .trailing)
        }
    }
}

// MARK: - Card preview (AR-style presentation)

/// The cropped ID shown like a physical card: springs in with a 3D tilt, then follows the finger with
/// a moving light sheen (Wallet-style).
struct CardPreview: View {
    let image: UIImage
    @State private var appeared = false
    @State private var tilt: CGSize = .zero

    private var aspect: CGFloat { image.size.width / max(image.size.height, 1) }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        Image(uiImage: image)
            .resizable()
            .aspectRatio(aspect, contentMode: .fit)
            .clipShape(shape)
            .overlay {
                // Specular sheen that slides with the tilt.
                LinearGradient(
                    colors: [.white.opacity(0), .white.opacity(0.28), .white.opacity(0)],
                    startPoint: UnitPoint(x: 0.0 - tilt.width / 300, y: 0.0),
                    endPoint: UnitPoint(x: 1.0 - tilt.width / 300, y: 1.0)
                )
                .blendMode(.plusLighter)
                .clipShape(shape)
                .opacity(appeared ? 1 : 0)
            }
            .overlay(shape.strokeBorder(.white.opacity(0.25), lineWidth: 0.5))
            .shadow(color: .black.opacity(0.28), radius: 18, x: tilt.width / 12, y: 14 + tilt.height / 12)
            .rotation3DEffect(.degrees(appeared ? Double(-tilt.height / 9) : 28), axis: (x: 1, y: 0, z: 0), perspective: 0.6)
            .rotation3DEffect(.degrees(Double(tilt.width / 9)), axis: (x: 0, y: 1, z: 0), perspective: 0.6)
            .scaleEffect(appeared ? 1 : 0.82)
            .opacity(appeared ? 1 : 0)
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { v in
                        withAnimation(.interactiveSpring(response: 0.25, dampingFraction: 0.8)) {
                            tilt = CGSize(width: max(-90, min(90, v.translation.width)), height: max(-90, min(90, v.translation.height)))
                        }
                    }
                    .onEnded { _ in
                        withAnimation(.spring(response: 0.55, dampingFraction: 0.55)) { tilt = .zero }
                    }
            )
            .onAppear {
                withAnimation(.spring(response: 0.7, dampingFraction: 0.72).delay(0.08)) { appeared = true }
            }
            .accessibilityLabel("Cropped ID card")
            .accessibilityIdentifier("cardPreview")
    }
}

// MARK: - Shared views

/// Apple-style empty state (ContentUnavailableView look, available on iOS 16).
struct EmptyStateView<Actions: View>: View {
    let symbol: String
    let title: String
    let message: String
    @ViewBuilder let actions: () -> Actions

    var body: some View {
        VStack(spacing: 0) {
            Spacer()
            ZStack {
                Circle()
                    .fill(LinearGradient(colors: [Color.accentColor.opacity(0.22), Color.accentColor.opacity(0.08)], startPoint: .top, endPoint: .bottom))
                    .frame(width: 112, height: 112)
                Image(systemName: symbol)
                    .font(.system(size: 46, weight: .regular))
                    .foregroundStyle(Color.accentColor)
                    .symbolRenderingMode(.hierarchical)
            }
            .padding(.bottom, 24)
            Text(title)
                .font(.title2.weight(.bold))
                .multilineTextAlignment(.center)
            Text(message)
                .font(.body)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: 340)
                .padding(.top, 8)
                .padding(.horizontal, 32)
            actions()
                .padding(.top, 28)
            Spacer()
            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemGroupedBackground))
    }
}

enum Haptics {
    static func notify(_ type: UINotificationFeedbackGenerator.FeedbackType) {
        UINotificationFeedbackGenerator().notificationOccurred(type)
    }
}

// MARK: - Kotlin view controllers

struct ScannerView: UIViewControllerRepresentable {
    let requiredSide: DocumentSide?
    let showDebugCorners: Bool
    let onResult: (ScanResult) -> Void

    func makeUIViewController(context: Context) -> UIViewController {
        VisionScannerViewControllerKt.VisionScannerViewController(
            scanner: Scanner.shared,
            requiredSide: requiredSide,
            showDebugCorners: showDebugCorners,
            onResult: onResult
        )
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct SimulatedScannerView: UIViewControllerRepresentable {
    let photo: Data
    let requiredSide: DocumentSide?
    let showDebugCorners: Bool
    let onResult: (ScanResult) -> Void

    func makeUIViewController(context: Context) -> UIViewController {
        SimulatedScannerViewControllerKt.SimulatedScannerViewController(
            scanner: Scanner.shared,
            photo: photo,
            requiredSide: requiredSide,
            showDebugCorners: showDebugCorners,
            onResult: onResult
        )
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
