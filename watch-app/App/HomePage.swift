import LiftCore
import SwiftUI

/// Before and between lifts: whose watch this is, a start button, and how the link to the trainer stands.
struct HomePage: View {
    @ObservedObject var lift: LiftWorkout
    @ObservedObject var trainer: TrainerLink
    @State private var settings = HomePage.openSettings

    var body: some View {
        if lift.wearer.slot == nil {
            PlacePage(lift: lift)
        } else {
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        Button(action: lift.start) {
                            VStack(spacing: 6) {
                                Image(systemName: "dumbbell.fill").font(Theme.words(24, .semibold))
                                Text("Start lift").font(Theme.words(19, .semibold))
                            }
                            .foregroundStyle(.black)
                            .frame(maxWidth: .infinity, minHeight: 88)
                            .background(Theme.accent, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                        }
                        .buttonStyle(.plain)
                        Button { trainer.reconnect() } label: { Heading(text: status, dot: trainer.connected ? Theme.accent : Theme.unlit) }
                            .buttonStyle(.plain)
                            .disabled(trainer.connected || !trainer.notice.canRetry)
                            .padding(.top, 10)
                        Remark(text: lift.notice ?? remark, color: lift.notice == nil ? Theme.second : Theme.accent).padding(.top, 4)
                    }
                    .padding(.horizontal, 4)
                }
                .background(Theme.ground.ignoresSafeArea())
                .navigationTitle(lift.wearer.name)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) {
                        Button { settings = true } label: { Image(systemName: "gearshape.fill") }.accessibilityLabel("Settings")
                    }
                }
                .navigationDestination(isPresented: $settings) { SettingsPage(lift: lift) }
            }
        }
    }

    private var status: String { trainer.connected ? "Trainer connected" : trainer.notice.title }
    private var remark: String {
        trainer.connected || trainer.notice.canRetry ? "Starts by itself with your workout on the trainer, while this app is open."
                                                     : trainer.notice.detail
    }

    private static var openSettings: Bool {
        #if DEBUG
        return Demo.scene == .settings
        #else
        return false
        #endif
    }
}

/// Asked once, on the first start.
private struct PlacePage: View {
    @ObservedObject var lift: LiftWorkout
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 8) {
                Text("Whose watch is this?").font(Theme.words(18, .semibold)).foregroundStyle(Theme.label)
                Remark(text: "Each person has a place on your gym’s server. Choose yours.")
                ForEach(Wearer.places, id: \.self) { place in WideButton(title: place.name) { lift.choose(place) } }
            }
            .padding(.horizontal, 4)
        }
        .background(Theme.ground.ignoresSafeArea())
    }
}

private struct SettingsPage: View {
    @ObservedObject var lift: LiftWorkout
    var body: some View {
        List {
            Section {
                ForEach(Wearer.places, id: \.self) { place in
                    Button { lift.choose(place) } label: {
                        HStack {
                            Text(place.name)
                            Spacer()
                            if lift.wearer == place { Image(systemName: "checkmark").foregroundStyle(Theme.accent) }
                        }
                    }
                    .accessibilityAddTraits(lift.wearer == place ? .isSelected : [])
                }
            } header: { Text("This watch") } footer: { Text("Your place on your gym’s server.") }
            Section {
                Toggle("Countdown taps", isOn: $lift.countdownTaps).tint(Theme.accent)
            } footer: { Text("A tap for each of the last reps or seconds of a set.") }
            Section { Text(Self.version).font(Theme.words(12)).foregroundStyle(Theme.second).listRowBackground(Color.clear) }
        }
        .navigationTitle("Settings")
    }
    private static var version: String {
        let info = Bundle.main.infoDictionary
        return "Home Gym \(info?["CFBundleShortVersionString"] as? String ?? "") (\(info?["CFBundleVersion"] as? String ?? ""))"
    }
}
