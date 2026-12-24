import SwiftUI

/// The lift that has just ended, until Done.
struct SummaryPage: View {
    var summary: LiftWorkout.Summary
    var done: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Heading(text: "Lift done", dot: Theme.accent)
                Text(Theme.clock(summary.duration)).font(Theme.figure(40)).foregroundStyle(Theme.label)
                    .accessibilityLabel("Time \(Theme.clock(summary.duration))")
                HStack(alignment: .top) {
                    figure(summary.calories, "Calories")
                    figure(summary.averageHeart, "Avg heart")
                    figure(summary.highestHeart, "Max heart")
                }
                .padding(.top, 6)
                Remark(text: summary.saved ? "Saved to Apple Health." : "Not saved to Apple Health.").padding(.top, 10)
                if let note = summary.note { Remark(text: note, color: Theme.accent).padding(.top, 4) }
                WideButton(title: "Done", action: done).padding(.top, 10)
            }
            .padding(.horizontal, 4)
        }
        .background(Theme.ground.ignoresSafeArea())
    }

    private func figure(_ value: Double?, _ unit: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(Theme.number(value)).font(Theme.figure(20)).foregroundStyle(Theme.label)
            Text(unit).font(Theme.words(11)).foregroundStyle(Theme.second).lineLimit(1).minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}
