import SwiftUI
import WatchKit

final class AppDelegate: NSObject, WKApplicationDelegate {
    /// watchOS opened the app again after it was stopped in the middle of a workout.
    func handleActiveWorkoutRecovery() { LiftWorkout.shared.recover() }
}

@main
struct HomeGymApp: App {
    @WKApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @StateObject private var lift = LiftWorkout.shared

    var body: some Scene { WindowGroup { Root(lift: lift) } }
}

private struct Root: View {
    @ObservedObject var lift: LiftWorkout
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        Group {
            if lift.active {
                LiftPages(lift: lift, trainer: lift.trainer)
            } else if let summary = lift.summary {
                SummaryPage(summary: summary, done: lift.dismissSummary)
            } else {
                HomePage(lift: lift, trainer: lift.trainer)
            }
        }
        .task { lift.appeared(); lift.prepareHealth() }
        .onChange(of: scenePhase) { _, phase in if phase == .active { lift.appeared() } }
    }
}
