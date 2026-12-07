import Foundation
import MyloVision

/// The overall answer.
enum Verdict { case verified, review, rejected }

/// One line of the checklist: passed, failed, or not checked (the server did not say).
struct VerifyCheck: Identifiable {
    let title: String
    let passed: Bool?
    let detail: String
    var id: String { title }
}

struct VerifyFieldItem: Identifiable {
    enum Flag { case ok, review, invalid, unreadable }
    let side: VerifySide
    let name: String
    let label: String
    let value: String?
    let confidence: Double
    let flag: Flag
    var id: String { "\(side.wire).\(name)" }
}

/// A finished verification in the form the result screen shows: verdict, who the card belongs to (with
/// what the ID number itself encodes), a checklist, and every field read. Mirrors Android's NidReport.
struct VerifyReport {
    let sessionId: String
    let verdict: Verdict
    let headline: String
    let message: String
    let holderName: String?
    let nationalId: EgyptianNationalId?
    /// The number as read, when it could not be decoded.
    let rawNationalId: String?
    let age: Int?
    let checks: [VerifyCheck]
    let fields: [VerifyFieldItem]

    /// A session that ended without a verdict (failed / expired): the phone knows only why.
    init(rejected sessionId: String, message: String) {
        self.sessionId = sessionId
        verdict = .rejected
        headline = "Not verified"
        self.message = message
        holderName = nil; nationalId = nil; rawNationalId = nil; age = nil; checks = []; fields = []
    }

    /// From the full result, which only the company backend can read (here: the demo backend).
    init(_ r: VerificationResult) {
        sessionId = r.id
        guard r.status == .done else {
            verdict = .rejected
            headline = "Not verified"
            message = r.error.map { $0.message.isEmpty ? "Error \($0.code)" : $0.message } ?? "The server could not process this card."
            holderName = nil; nationalId = nil; rawNationalId = nil; age = nil; checks = []; fields = []
            return
        }

        let idField = r.fields(side: .front)["national_id"] ?? r.fields(side: .back)["national_id"]
        let id = EgyptianNationalId.companion.parse(value: idField?.value)
        let fields: [VerifyFieldItem] = [(VerifySide.front, r.front), (VerifySide.back, r.back)].flatMap { side, result in
            (result?.fieldList ?? []).map { f in
                let flag: VerifyFieldItem.Flag
                if f.value == nil { flag = .unreadable }
                else if f.valid?.boolValue == false { flag = .invalid }
                else if f.needsReview { flag = .review }
                else { flag = .ok }
                return VerifyFieldItem(side: side, name: f.name, label: fieldLabel(f.name), value: f.value, confidence: f.confidence, flag: flag)
            }
        }

        var checks = [Self.sideCheck(r.front, side: .front), Self.sideCheck(r.back, side: .back)]
        if idField?.value == nil {
            checks.append(VerifyCheck(title: "ID number", passed: fields.isEmpty ? nil : false,
                                      detail: fields.isEmpty ? "Not read by this server" : "Could not be read"))
        } else if idField?.valid?.boolValue == false {
            checks.append(VerifyCheck(title: "ID number", passed: false, detail: "Check digit does not match"))
        } else if id == nil {
            checks.append(VerifyCheck(title: "ID number", passed: false, detail: "Not a valid 14-digit number"))
        } else {
            checks.append(VerifyCheck(title: "ID number", passed: true,
                                      detail: idField?.valid?.boolValue == true ? "Valid, check digit matches" : "Well-formed"))
        }
        if !fields.isEmpty {
            let weak = fields.filter { $0.flag != .ok }.count
            checks.append(VerifyCheck(title: "Text fields", passed: weak == 0,
                                      detail: weak == 0 ? "All \(fields.count) read with confidence" : "\(weak) of \(fields.count) need a look"))
        }

        let verdict: Verdict = checks.contains { $0.passed == false } || r.needsReview ? .review : .verified
        self.verdict = verdict
        headline = verdict == .verified ? "Identity verified" : "Needs review"
        message = verdict == .verified ? "" : "A person should look at the highlighted items."
        holderName = r.fields(side: .front)["name"]?.value
        nationalId = id
        rawNationalId = id == nil ? idField?.value : nil
        if let id {
            let today = Calendar.current.dateComponents([.year, .month, .day], from: Date())
            age = Int(id.ageOn(year: Int32(today.year!), month: Int32(today.month!), day: Int32(today.day!)))
        } else {
            age = nil
        }
        self.checks = checks
        self.fields = fields
    }

    private static func sideCheck(_ s: SideResult?, side: VerifySide) -> VerifyCheck {
        let name = side == .front ? "Front side" : "Back side"
        guard let s else { return VerifyCheck(title: name, passed: nil, detail: "Not reported") }
        switch s.detectedSide {
        case side.wire?: return VerifyCheck(title: name, passed: true, detail: "Recognised")
        case nil, "unknown"?: return VerifyCheck(title: name, passed: false, detail: "Layout not recognised")
        case let other?: return VerifyCheck(title: name, passed: false, detail: "Looks like the \(other) side")
        }
    }
}

private let fieldLabels = [
    "national_id": "National ID", "name": "Name", "address": "Address", "issue_date": "Issue date",
    "expiry_date": "Expiry date", "job": "Job", "gender": "Gender", "religion": "Religion",
    "marital_status": "Marital status", "birth_date": "Birth date",
]

func fieldLabel(_ name: String) -> String {
    if let label = fieldLabels[name] { return label }
    let text = name.replacingOccurrences(of: "_", with: " ")
    return text.prefix(1).uppercased() + text.dropFirst()
}
