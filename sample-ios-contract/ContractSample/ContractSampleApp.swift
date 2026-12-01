import SwiftUI
import UIKit
import MyloContractScanner

@main
struct ContractSampleApp: App {
    var body: some Scene {
        WindowGroup { ContentView() }
    }
}

/// Holds the finished contract (page images stay readable until `release()`).
final class ContractHolder: ObservableObject {
    @Published var contract: ScannedContract?
    @Published var pdfURL: URL?
    @Published var info = ""

    func reset() {
        contract?.release()
        if let url = pdfURL { try? FileManager.default.removeItem(at: url) }
        contract = nil; pdfURL = nil; info = ""
    }
}

struct ContentView: View {
    @StateObject private var holder = ContractHolder()
    // `-autostart` launch argument opens the scanner directly (used for automated smoke tests).
    @State private var scanning = ProcessInfo.processInfo.arguments.contains("-autostart")
    @State private var mode = "COLOR"

    var body: some View {
        NavigationStack {
            if let contract = holder.contract {
                ResultView(contract: contract, holder: holder)
            } else {
                VStack(spacing: 20) {
                    Text("A4 Contract Scanner").font(.title2).bold()
                    Text("Point the camera at each page. Pages are detected, captured, cropped and added automatically.")
                        .font(.subheadline).multilineTextAlignment(.center).foregroundStyle(.secondary)
                    Picker("Output", selection: $mode) {
                        Text("Color").tag("COLOR"); Text("Grayscale").tag("GRAYSCALE"); Text("Document").tag("DOCUMENT")
                    }.pickerStyle(.segmented)
                    #if targetEnvironment(simulator)
                    Text(ScannerView.demoPhotosAvailable
                         ? "Simulator: photos in Documents/contract-demo play as the camera (tap to switch photo)."
                         : "The Simulator has no camera: run on an iPhone, or copy photos to Documents/contract-demo.")
                        .font(.footnote).foregroundStyle(.orange)
                    #endif
                    Button("Start scanning") { scanning = true }.buttonStyle(.borderedProminent)
                }
                .padding(24)
                .fullScreenCover(isPresented: $scanning) {
                    ScannerView(mode: mode, onCompleted: { c in holder.contract = c; scanning = false }, onCancelled: { scanning = false })
                        .ignoresSafeArea()
                }
            }
        }
    }
}

/// Compose Multiplatform scanner (camera + review) hosted in SwiftUI.
struct ScannerView: UIViewControllerRepresentable {
    let mode: String
    let onCompleted: (ScannedContract) -> Void
    let onCancelled: () -> Void

    /// Simulator only: photos copied to the app's Documents/contract-demo play as the camera.
    static var demoDirectory: String {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("contract-demo").path
    }
    static var demoPhotosAvailable: Bool {
        #if targetEnvironment(simulator)
        return !((try? FileManager.default.contentsOfDirectory(atPath: demoDirectory)) ?? []).isEmpty
        #else
        return false
        #endif
    }

    func makeUIViewController(context: Context) -> UIViewController {
        let config = A4IosInteropKt.defaultContractConfig(mode: mode)
        if ScannerView.demoPhotosAvailable {
            return A4IosInteropKt.A4ContractScannerDemoViewController(
                config: config, photosDirectory: ScannerView.demoDirectory,
                onCompleted: { onCompleted($0) }, onCancelled: { onCancelled() })
        }
        return A4IosInteropKt.A4ContractScannerViewController(
            config: config,
            onCompleted: { onCompleted($0) },
            onCancelled: { onCancelled() }
        )
    }

    func updateUIViewController(_ vc: UIViewController, context: Context) {}
}

struct ResultView: View {
    let contract: ScannedContract
    @ObservedObject var holder: ContractHolder
    @State private var exporting = false

    var body: some View {
        List {
            Section("\(contract.pageCount) page(s)") {
                ForEach(Array(contract.pages.enumerated()), id: \.offset) { index, page in
                    HStack {
                        if let img = UIImage(data: A4IosInteropKt.pageImageData(page: page)) {
                            Image(uiImage: img).resizable().scaledToFit().frame(width: 70, height: 100)
                        }
                        VStack(alignment: .leading) {
                            Text("Page \(index + 1): \(page.documentType ?? "Unrecognised")")
                            Text("\(page.width)×\(page.height)\(page.autoRotatedDegrees != 0 ? " · turned \(page.autoRotatedDegrees)°" : "")").font(.caption).foregroundStyle(.secondary)
                            Text(String(format: "quality %.2f", page.quality.overallScore)).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            }
            Section {
                Button(exporting ? "Exporting…" : "Export PDF") {
                    exporting = true
                    A4IosInteropKt.exportContractPdf(contract: contract, fileName: "contract.pdf") { path in
                        exporting = false
                        if let path { holder.pdfURL = URL(fileURLWithPath: path); holder.info = "PDF ready" } else { holder.info = "Export failed" }
                    }
                }.disabled(exporting)
                if let url = holder.pdfURL { ShareLink("Share PDF (testing only)", item: url) }
                if !holder.info.isEmpty { Text(holder.info).font(.footnote) }
                Button("New contract", role: .destructive) { holder.reset() }
            }
        }
        .navigationTitle("Contract")
    }
}
