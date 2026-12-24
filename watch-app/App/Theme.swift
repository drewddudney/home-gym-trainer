import SwiftUI

/// The trainer app's look on a wrist: black, white, greys, and blue for what is on or can be tapped.
enum Theme {
    static let ground = Color.black
    static let accent = Color(hex: 0x50A5FF)
    static let label = Color.white
    static let second = Color(hex: 0x98989F)
    static let raised = Color(hex: 0x2C2C2E)
    static let card = Color(hex: 0x1C1C1E)
    static let unlit = Color(hex: 0x55555A)
    static let bad = Color(hex: 0xFF6961)
    /// The page's first line sits beside the clock.
    static let top: CGFloat = 30

    static func words(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font { .system(size: size, weight: weight) }
    static func figure(_ size: CGFloat) -> Font { .system(size: size, weight: .semibold).monospacedDigit() }

    /// "24:01", "1:02:09".
    static func clock(_ seconds: Double) -> String {
        let seconds = max(0, Int(seconds))
        if seconds >= 3600 { return String(format: "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60) }
        return String(format: "%d:%02d", seconds / 60, seconds % 60)
    }
    static func number(_ value: Double?) -> String { value.map { String(Int($0.rounded())) } ?? "—" }
}

extension Color {
    /// A colour from 0xRRGGBB.
    init(hex: UInt32) {
        self.init(.sRGB, red: Double(hex >> 16 & 0xFF) / 255, green: Double(hex >> 8 & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
}

/// The small line at the top of a page, with a dot when there is something to show by it.
struct Heading: View {
    var text: String
    var dot: Color?
    var body: some View {
        HStack(spacing: 6) {
            if let dot { Circle().fill(dot).frame(width: 7, height: 7) }
            Text(text).font(Theme.words(13, .semibold)).foregroundStyle(Theme.second).lineLimit(1).minimumScaleFactor(0.7)
        }
    }
}

/// A capsule as wide as the screen.
struct WideButton: View {
    var title: String
    var icon: String?
    var busy = false
    var bright = false
    var enabled = true
    var action: () -> Void

    private var ink: Color { !enabled ? Theme.second : bright ? .black : Theme.label }
    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if busy { ProgressView().tint(ink).frame(width: 16, height: 16) }
                else if let icon { Image(systemName: icon).font(Theme.words(14, .bold)) }
                Text(title).font(Theme.words(16, .semibold)).lineLimit(1).minimumScaleFactor(0.7)
            }
            .foregroundStyle(ink)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 40)
            .background(bright && enabled ? Theme.accent : Theme.raised, in: Capsule())
        }
        .buttonStyle(.plain)
    }
}

/// A line of small grey text that takes the height it needs.
struct Remark: View {
    var text: String
    var color = Theme.second
    var body: some View {
        Text(text).font(Theme.words(12)).foregroundStyle(color).fixedSize(horizontal: false, vertical: true)
    }
}
