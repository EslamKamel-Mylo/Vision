import SwiftUI
import MyloVision

// MARK: - Tokens

/// The verify flow's own dark look: near-black canvas, raised surfaces, hairlines, one tint per verdict.
/// Same values as Android's `Nid` tokens.
enum Nid {
    static let canvas = Color(red: 0.039, green: 0.039, blue: 0.047)
    static let surface = Color(red: 0.086, green: 0.086, blue: 0.102)
    static let surfaceRaised = Color(red: 0.133, green: 0.133, blue: 0.153)
    static let hairline = Color.white.opacity(0.09)
    static let secondary = Color(white: 0.92).opacity(0.6)
    static let tertiary = Color(white: 0.92).opacity(0.3)
    static let green = Color(red: 0.188, green: 0.820, blue: 0.345)
    static let orange = Color(red: 1, green: 0.624, blue: 0.039)
    static let red = Color(red: 1, green: 0.271, blue: 0.227)
    static let blue = Color(red: 0.039, green: 0.518, blue: 1)
}

extension Optional where Wrapped == Verdict {
    /// nil = could not verify (network, server).
    var tint: Color {
        switch self {
        case .verified?: return Nid.green
        case .review?: return Nid.orange
        case .rejected?: return Nid.red
        case nil: return Nid.orange
        }
    }
}

// MARK: - Step track

/// Front · Back · Verify on glass; the current step is a white capsule, done steps are ticked.
struct StepTrack: View {
    let current: VerifyStep

    var body: some View {
        HStack(spacing: 2) {
            ForEach(VerifyStep.allCases, id: \.self) { step in
                let active = step == current
                let done = step.rawValue < current.rawValue
                HStack(spacing: 5) {
                    if done {
                        Image(systemName: "checkmark").font(.system(size: 10, weight: .heavy)).foregroundStyle(Nid.green)
                    }
                    Text(step.label).font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(active ? Color.black : done ? Color.white : Color.white.opacity(0.5))
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(active ? Color.white : Color.clear, in: Capsule())
            }
        }
        .padding(4)
        .background(.ultraThinMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(Color.white.opacity(0.2), lineWidth: 0.5))
        .environment(\.colorScheme, .dark)
        .animation(.spring(response: 0.35, dampingFraction: 0.8), value: current)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Step \(current.rawValue + 1) of 3, \(current.label)")
    }
}

// MARK: - Capture

/// A side's slot on the start screen: the captured card, or a dashed outline waiting for it.
struct SideSlot: View {
    let title: String
    let captured: CapturedSide?
    let current: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ZStack {
                RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Nid.surface)
                if let image = captured?.preview {
                    Image(uiImage: image).resizable().scaledToFill()
                } else {
                    Image(systemName: title == "Front" ? "person.text.rectangle" : "barcode")
                        .font(.system(size: 24, weight: .light))
                        .foregroundStyle(current ? Color.white : Nid.tertiary)
                }
            }
            .aspectRatio(1.585, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .strokeBorder(current && captured == nil ? Color.white.opacity(0.7) : Nid.hairline,
                                  style: StrokeStyle(lineWidth: current && captured == nil ? 1.5 : 0.5, dash: captured == nil ? [6, 5] : []))
            )
            .overlay(alignment: .topTrailing) {
                if captured != nil {
                    Image(systemName: "checkmark.circle.fill")
                        .font(.system(size: 20))
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, Nid.green)
                        .offset(x: 6, y: -6)
                        .transition(.scale.combined(with: .opacity))
                }
            }
            Text(title).font(.subheadline.weight(.medium)).foregroundStyle(.white).padding(.leading, 2)
        }
    }
}

// MARK: - Verifying

/// Both sides laid like real cards; a thin line sweeps the front while the server reads it.
struct ScanningCards: View {
    let front: UIImage?
    let back: UIImage?
    var scanning: Bool
    var tint: Color = Nid.blue

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            ZStack {
                if let back {
                    card(back)
                        .frame(width: w * 0.68)
                        .opacity(0.6)
                        .rotationEffect(.degrees(-6))
                        .offset(x: -24, y: -12)
                }
                if let front {
                    TimelineView(.animation(paused: !scanning)) { context in
                        card(front)
                            .overlay { if scanning { beam(at: context.date) } }
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    }
                    .frame(width: w * 0.74)
                    .rotationEffect(.degrees(3))
                    .offset(x: 16, y: 8)
                }
            }
            .frame(width: w, height: geo.size.height)
        }
        .aspectRatio(1.75, contentMode: .fit)
        .accessibilityHidden(true)
    }

    private func card(_ image: UIImage) -> some View {
        Image(uiImage: image).resizable().scaledToFill()
            .aspectRatio(1.585, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(Color.white.opacity(0.2), lineWidth: 0.5))
    }

    /// Ping-pong position from the clock (1.5 s each way).
    private func beam(at date: Date) -> some View {
        GeometryReader { g in
            let t = date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 3) / 1.5
            let y = g.size.height * (t <= 1 ? t : 2 - t)
            Rectangle().fill(tint).frame(height: 2).offset(y: y - 1)
                .frame(maxHeight: .infinity, alignment: .top)
        }
    }
}

/// The three server stages: done ones ticked, the current one spinning, the rest waiting.
struct StageTimeline: View {
    let current: VerifyStage

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(VerifyStage.allCases, id: \.self) { stage in
                let done = stage.rawValue < current.rawValue
                let active = stage == current
                HStack(spacing: 12) {
                    ZStack {
                        if done {
                            Circle().fill(Nid.green)
                            Image(systemName: "checkmark").font(.system(size: 11, weight: .heavy)).foregroundStyle(.white)
                        } else if active {
                            ProgressView().tint(.white)
                        } else {
                            Circle().fill(Nid.tertiary).frame(width: 10, height: 10)
                        }
                    }
                    .frame(width: 24, height: 24)
                    Text(stage.title)
                        .font(.system(size: 16, weight: active ? .semibold : .regular))
                        .foregroundStyle(done || active ? Color.white : Nid.tertiary)
                }
                .frame(minHeight: 40)
                if stage != VerifyStage.allCases.last {
                    Rectangle().fill(done ? Nid.green.opacity(0.6) : Nid.hairline)
                        .frame(width: 1, height: 10)
                        .padding(.leading, 11.5)
                }
            }
        }
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .animation(.easeInOut(duration: 0.25), value: current)
    }
}

// MARK: - Result

/// The verdict mark on a soft disc in the verdict colour.
struct VerdictBadge: View {
    let verdict: Verdict?
    var size: CGFloat = 72

    private var symbol: String {
        switch verdict {
        case .verified?: return "checkmark"
        case .rejected?: return "xmark"
        default: return "exclamationmark"
        }
    }

    var body: some View {
        let tint = verdict.tint
        Image(systemName: symbol)
            .font(.system(size: size * 0.36, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(tint.opacity(0.16), in: Circle())
            .accessibilityHidden(true)
    }
}

/// Small capsule label in a tint.
struct TintChip: View {
    let text: String
    let tint: Color

    var body: some View {
        Text(text)
            .font(.system(size: 12, weight: .semibold))
            .foregroundStyle(tint)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(tint.opacity(0.16), in: Capsule())
    }
}

/// The holder at a glance: name, the ID number in its groups, and what the number encodes.
struct IdentityCard: View {
    let report: VerifyReport

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(report.holderName ?? "Name not read")
                .font(.system(size: 22, weight: .semibold))
                .foregroundStyle(report.holderName == nil ? Nid.secondary : .white)
            Group {
                if let text = report.nationalId?.formatted ?? report.rawNationalId {
                    Text(text).font(.system(size: 19, weight: .medium, design: .monospaced)).tracking(1.2).foregroundStyle(.white)
                } else {
                    Text("ID number not read").foregroundStyle(Nid.secondary)
                }
            }
            .padding(.top, 4)
            .textSelection(.enabled)

            if let id = report.nationalId {
                PanelDivider().padding(.vertical, 16)
                HStack(alignment: .top, spacing: 8) {
                    fact("Born", Self.birthText(id)).layoutPriority(1.3)
                    fact("Age", report.age.map(String.init) ?? "–")
                    fact("Sex", id.isMale ? "Male" : "Female")
                    fact("Region", id.governorate ?? "Code \(id.governorateCode)").layoutPriority(1.2)
                }
            }
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Nid.surface, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(Nid.hairline, lineWidth: 0.5))
    }

    private func fact(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.footnote).foregroundStyle(Nid.secondary)
            Text(value).font(.system(size: 15, weight: .medium)).foregroundStyle(.white).lineLimit(2).minimumScaleFactor(0.85)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private static let months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
    private static func birthText(_ id: EgyptianNationalId) -> String {
        "\(id.birthDay) \(months[Int(id.birthMonth) - 1]) \(id.birthYear)"
    }
}

/// Titled surface: a quiet title outside, rounded panel inside.
struct NidPanel<Content: View, Trailing: View>: View {
    let title: String?
    @ViewBuilder var trailing: Trailing
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let title {
                HStack {
                    Text(title).font(.footnote.weight(.semibold)).foregroundStyle(Nid.secondary)
                    Spacer()
                    trailing
                }
                .padding(.horizontal, 4)
            }
            VStack(alignment: .leading, spacing: 0) { content }
                .padding(.horizontal, 16)
                .padding(.vertical, 4)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Nid.surface, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 22, style: .continuous).strokeBorder(Nid.hairline, lineWidth: 0.5))
        }
    }
}

extension NidPanel where Trailing == EmptyView {
    init(title: String?, @ViewBuilder content: () -> Content) {
        self.init(title: title, trailing: { EmptyView() }, content: content)
    }
}

struct PanelDivider: View {
    var body: some View { Rectangle().fill(Nid.hairline).frame(height: 0.5) }
}

struct CheckRow: View {
    let check: VerifyCheck

    var body: some View {
        let (symbol, tint): (String, Color) = switch check.passed {
            case true?: ("checkmark", Nid.green)
            case false?: ("exclamationmark", Nid.orange)
            case nil: ("minus", Nid.tertiary)
        }
        HStack(spacing: 12) {
            Image(systemName: symbol)
                .font(.system(size: 12, weight: .heavy))
                .foregroundStyle(tint)
                .frame(width: 26, height: 26)
                .background(tint.opacity(0.16), in: Circle())
            VStack(alignment: .leading, spacing: 1) {
                Text(check.title).font(.system(size: 16, weight: .semibold)).foregroundStyle(.white)
                Text(check.detail).font(.footnote).foregroundStyle(Nid.secondary)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 12)
        .accessibilityElement(children: .combine)
    }
}

/// Label with its confidence (or a flag), then the value.
struct FieldRow: View {
    let field: VerifyFieldItem

    var body: some View {
        let tint: Color = switch field.flag {
            case .ok: Nid.green
            case .review: Nid.orange
            case .invalid, .unreadable: Nid.red
        }
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(field.label).font(.footnote).foregroundStyle(Nid.secondary)
                Spacer()
                switch field.flag {
                case .ok: Text("\(Int(field.confidence * 100))%").font(.footnote.monospacedDigit()).foregroundStyle(Nid.secondary)
                case .review: TintChip(text: "Review", tint: tint)
                case .invalid: TintChip(text: "Invalid", tint: tint)
                case .unreadable: TintChip(text: "Unreadable", tint: tint)
                }
            }
            Text(field.value ?? "—")
                .font(.system(size: 17))
                .foregroundStyle(field.value == nil ? Nid.tertiary : .white)
                .textSelection(.enabled)
                .padding(.top, 4)
        }
        .padding(.vertical, 12)
    }
}

/// Two captured sides side by side.
struct CapturedPair: View {
    let front: CapturedSide?
    let back: CapturedSide?

    var body: some View {
        HStack(spacing: 12) {
            tile("Front", front)
            tile("Back", back)
        }
        .padding(.vertical, 16)
    }

    private func tile(_ label: String, _ side: CapturedSide?) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            ZStack {
                Nid.surfaceRaised
                if let image = side?.preview { Image(uiImage: image).resizable().scaledToFill() }
            }
            .aspectRatio(1.585, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Nid.hairline, lineWidth: 0.5))
            HStack {
                Text(label).font(.system(size: 14, weight: .medium)).foregroundStyle(.white)
                Spacer()
                if let side { Text("\(side.jpeg.count / 1024) KB").font(.caption).foregroundStyle(Nid.secondary) }
            }
            .padding(.horizontal, 2)
        }
        .frame(maxWidth: .infinity)
    }
}

/// Editable server address row.
struct ServerRow: View {
    @Binding var url: String

    var body: some View {
        HStack(spacing: 16) {
            Text("Server").foregroundStyle(.white)
            TextField("http://192.168.1.4:8000", text: $url)
                .multilineTextAlignment(.trailing)
                .font(.system(size: 14, design: .monospaced))
                .foregroundStyle(Nid.secondary)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.done)
                .accessibilityIdentifier("serverURL")
        }
        .frame(minHeight: 52)
    }
}

// MARK: - Buttons

/// White capsule with black text: the one main action on a dark screen.
struct NidPrimaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(.black)
            .frame(maxWidth: .infinity, minHeight: 54)
            .background(Color.white, in: Capsule())
            .opacity(configuration.isPressed ? 0.8 : 1)
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
            .animation(.easeOut(duration: 0.15), value: configuration.isPressed)
    }
}

struct NidSecondaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity, minHeight: 54)
            .background(Nid.surfaceRaised, in: Capsule())
            .opacity(configuration.isPressed ? 0.8 : 1)
    }
}

struct NidTextButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 16, weight: .medium))
            .foregroundStyle(Nid.secondary)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .opacity(configuration.isPressed ? 0.5 : 1)
    }
}
