import Combine
import CoreBluetooth
import Foundation
import LiftCore
import OSLog
import WatchKit

/// The watch's Bluetooth link to the trainer, without a phone in between (TrainerLinkProtocol has the packets).
///
/// The trainer app advertises the link service, and this connects to the first trainer it finds as soon as the app is open.
/// The link says whose watch it is, reads the workout, the weight, the movement, the music and the countdown, and sends the
/// heart rate and the wearer's commands. Each command is answered or refused with a reason. None is ever sent twice.
///
/// watchOS keeps Bluetooth going while the app is open or a workout runs; the link comes back whenever the app opens.
final class TrainerLink: NSObject, ObservableObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    enum Status: Equatable {
        case idle, searching, connecting, connected, bluetoothOff, unauthorized
    }
    @Published private(set) var status: Status = .idle
    /// What the trainer says it's doing; nil until it says.
    @Published private(set) var state: TrainerLinkState?
    /// The weight, workout and music right now.
    @Published private(set) var live: TrainerLive?
    /// The movement and the track that go with `live`.
    @Published private(set) var words: TrainerWords?
    /// A timed rest between sets on the trainer, on this watch's clock. Kept through a short link drop while it runs.
    @Published private(set) var rest: RestCountdown?
    /// When the link went while a rest was kept (nil while the trainer is heard).
    private var restDroppedAt: Date?
    /// The countdown at the end of a set (2, 1, 0 left).
    let cues = PassthroughSubject<TrainerCue, Never>()
    /// When the trainer's player was last heard playing.
    private var musicPlayedAt: Date?
    /// The trainer's player is the music to control: playing now, or within the last 5 minutes (paused from the watch,
    /// say). A track that is only loaded doesn't count: then the music page shows what plays elsewhere.
    var musicActive: Bool {
        if live?.musicPlaying == true { return true }
        return musicPlayedAt.map { Date().timeIntervalSince($0) < 300 } ?? false
    }
    var connected: Bool { status == .connected }
    /// How the link stands, for a lift's pages while there's no trainer to control.
    var notice: LinkNotice {
        switch status {
        case .idle: return .make(.notConnected)
        case .searching: return .make(.looking)
        case .connecting: return .make(.connecting)
        case .connected: return .make(.withoutControls)
        case .bluetoothOff: return .make(.bluetoothOff)
        case .unauthorized: return .make(.bluetoothNotAllowed)
        }
    }
    /// The trainer takes the watch's controls.
    var takesControls: Bool {
        #if DEBUG
        if previewing { return true }
        #endif
        return connected && commandCharacteristic != nil && live != nil
    }

    private let service = CBUUID(string: TrainerLinkProtocol.service)
    private let heartIn = CBUUID(string: TrainerLinkProtocol.heartIn)
    private let stateOut = CBUUID(string: TrainerLinkProtocol.stateOut)
    private let liveOut = CBUUID(string: TrainerLinkProtocol.liveOut)
    private let commandIn = CBUUID(string: TrainerLinkProtocol.commandIn)
    private let wordsOut = CBUUID(string: TrainerLinkProtocol.wordsOut)
    private let cueOut = CBUUID(string: TrainerLinkProtocol.cueOut)
    private let helloIn = CBUUID(string: TrainerLinkProtocol.helloIn)
    private var central: CBCentralManager?
    private var peripheral: CBPeripheral?
    private var heartCharacteristic: CBCharacteristic?
    private var commandCharacteristic: CBCharacteristic?
    private var wordsCharacteristic: CBCharacteristic?
    private var helloCharacteristic: CBCharacteristic?
    // Keep a slow connection from accumulating stale telemetry and long reads.
    // Only the next fresh reading matters. Commands are never retried here.
    private var heartPending: CBCharacteristic?
    private var wordsPending: CBCharacteristic?
    /// Whose watch this is right now.
    var wearer: () -> Wearer = { .unassigned }
    /// What the trainer was last told, so the hello goes again only when it changes or the link is new.
    private var helloSent: Data?
    private var onGate = TrainerOnGate()
    private var offer: Data?
    private var liveCharacteristic: CBCharacteristic?
    /// Commands written and not yet answered, oldest first (writes with response are answered in order).
    private var answers: [(TrainerCommand, (Result<Void, TrainerRefusal>) -> Void)] = []
    private var confirmOn: ((Result<Void, TrainerRefusal>) -> Void)?
    private var lastCue: UInt8?
    private var wanted = false
    private var attemptTimeout: DispatchWorkItem?
    private var search = TrainerSearch()
    private var fallbackRadio: CBPeripheral?
    private var selectionTimer: DispatchWorkItem?
    /// A restart or timeout is draining the old connection before the next scan.
    private var restarting = false
    private var restartFallback: DispatchWorkItem?
    private var lastRediscovery = Date.distantPast

    /// Lets go of the link and starts from nothing: this watch has changed hands.
    func reset() {
        wanted = false
        attemptTimeout?.cancel()
        selectionTimer?.cancel()
        restartFallback?.cancel()
        restarting = false
        central?.delegate = nil
        peripheral?.delegate = nil
        if let central, central.state == .poweredOn {
            central.stopScan()
            if let peripheral { central.cancelPeripheralConnection(peripheral) }
        }
        central = nil
        peripheral = nil
        fallbackRadio = nil
        clearLink()
        status = .idle
    }
    /// How long a connected trainer may take to show its service.
    private static let serviceWait: TimeInterval = 8
    /// What to do about a link that stays down.
    private var rescue = LinkRescue()
    /// When the link last became usable and when it last went down, for the log.
    private var readyAt: Date?
    private var downAt: Date?
    private static let log = Logger(subsystem: Bundle.main.bundleIdentifier ?? "HomeGym", category: "link")

    /// Connects (the app opened or came back): scans for the trainer's link service.
    func resume() {
        #if targetEnvironment(simulator)
        return   // no Bluetooth in the simulator
        #else
        guard wearer().slot != nil else { return }
        wanted = true
        if central == nil { central = CBCentralManager(delegate: self, queue: nil) } else { connectOrScan() }
        #endif
    }

    /// The wearer's button: lets go of whatever link or attempt there is and looks again from the start, so a link that came
    /// up without its controls, or an attempt that's stuck, isn't waited on.
    func reconnect(by who: String = "button") {
        #if targetEnvironment(simulator)
        return   // no Bluetooth in the simulator
        #else
        guard wearer().slot != nil else { return }
        wanted = true
        guard let central else { central = CBCentralManager(delegate: self, queue: nil); return }
        guard central.state == .poweredOn, !restarting else { return }
        note("search again (\(who))")
        if let peripheral {
            search.missed(peripheral.identifier, connectedFor: readyAt.map { Date().timeIntervalSince($0) } ?? 0)
        }
        cancelAndScan(central)
        #endif
    }

    private func cancelAndScan(_ central: CBCentralManager) {
        clearSelection()
        if status == .connected { downAt = Date() }
        attemptTimeout?.cancel(); restartFallback?.cancel()
        central.stopScan()
        guard let old = peripheral else {
            peripheral = nil; clearLink(); scan()
            return
        }
        // The old link's disconnect arrives first (`lost`), then the scan starts: the trainer isn't opened twice.
        restarting = true
        status = .searching
        old.delegate = nil
        clearLink()
        central.cancelPeripheralConnection(old)
        let fallback = DispatchWorkItem { [weak self] in
            guard let self, self.restarting else { return }
            self.rebuild(by: "cancel did not finish")
        }
        restartFallback = fallback
        DispatchQueue.main.asyncAfter(deadline: .now() + 3, execute: fallback)
    }

    /// Once a second: rescues a link that has stayed down.
    func tend(now: Date) {
        #if !targetEnvironment(simulator)
        if let step = rescue.step(linked: connected, able: wanted && central?.state == .poweredOn, now: now) {
            let who = "auto after \(Int(rescue.down(at: now))) s"
            switch step {
            case .restartSearch: reconnect(by: who)
            case .rebuildBluetooth: rebuild(by: who)
            }
        }
        #endif
        tendRest(now: now)
    }

    /// Lets go of a rest that has run out, or one kept through a link drop for too long (RestCountdown.kept).
    private func tendRest(now: Date) {
        guard let current = rest else { restDroppedAt = nil; return }
        let next: RestCountdown?
        if let droppedAt = restDroppedAt {
            next = RestCountdown.kept(current, droppedAt: droppedAt, now: now)
        } else {
            next = current.showing(at: now) ? current : nil
        }
        if next != current { rest = next }
        if next == nil { restDroppedAt = nil }
    }

    /// Throws away the app's Bluetooth session and makes a new one: the nearest an app gets to turning Bluetooth off and on.
    private func rebuild(by who: String) {
        clearSelection()
        note("new Bluetooth session (\(who))")
        attemptTimeout?.cancel(); restartFallback?.cancel(); restarting = false
        if let central {
            if central.state == .poweredOn {
                central.stopScan()
                if let peripheral { central.cancelPeripheralConnection(peripheral) }
            }
            central.delegate = nil
        }
        peripheral?.delegate = nil
        peripheral = nil
        clearLink()
        status = .idle
        central = CBCentralManager(delegate: self, queue: nil)   // its first state report connects
    }

    /// One line in the system log, to look into links that drop.
    private func note(_ line: String) { Self.log.notice("\(line, privacy: .public)") }

    /// The wearer's heart rate. With a response, so a stale characteristic is noticed and found again.
    func sendHeart(_ bpm: Double, wearer: Wearer) {
        guard let peripheral, connected, let data = TrainerLinkProtocol.heart(bpm: bpm, wearer: wearer) else { return }
        guard let c = heartCharacteristic, c.service != nil else { rediscover(peripheral); return }
        guard heartPending == nil else { return }
        heartPending = c
        peripheral.writeValue(data, for: c, type: .withResponse)
    }

    /// One command. `done` runs on the main queue with the trainer's answer.
    func send(_ command: TrainerCommand, wearer: Wearer, shown: TrainerLive? = nil, done: @escaping (Result<Void, TrainerRefusal>) -> Void = { _ in }) {
        guard let peripheral, connected, let c = commandCharacteristic, c.service != nil else {
            done(.failure(.failed)); return
        }
        guard let data = onGate.packet(command, wearer: wearer, shown: shown) else {
            done(.failure(.notNow)); return
        }
        // Keep a timed-out write's FIFO slot so a late answer cannot complete another tap.
        if command == .weight(on: true) {
            guard confirmOn == nil else { done(.failure(.notNow)); return }
            var waiting = true
            let finish: (Result<Void, TrainerRefusal>) -> Void = { [weak self] result in
                guard waiting else { return }
                waiting = false
                self?.confirmOn = nil
                done(result)
            }
            // ATT success only acknowledges the request. Wait for the live weight flag too.
            var accepted = false
            confirmOn = { result in
                if case .success = result, !accepted { return }
                finish(result)
            }
            answers.append((command, { [weak self] result in
                if case .failure = result { finish(result); return }
                accepted = true
                if self?.live?.weightOn == true { finish(.success(())) }
            }))
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) { finish(.failure(.notNow)) }
        } else {
            answers.append((command, done))
        }
        peripheral.writeValue(data, for: c, type: .withResponse)
        if command == .weight(on: false) || command == .pause { confirmOn?(.failure(.notNow)) }
    }

    #if DEBUG
    /// A made-up trainer for the simulator. Its packets go through the same decoders as the radio's. There is no command
    /// characteristic, so nothing can be sent.
    func pretend(state packet: [UInt8], live picture: [UInt8]?, words text: String, status: Status = .connected) {
        self.status = status
        state = TrainerLinkProtocol.state(Data(packet))
        live = picture.flatMap { TrainerLinkProtocol.live(Data($0)) }
        words = TrainerLinkProtocol.words(Data([6, 0, 0]) + Data(text.utf8))
        rest = RestCountdown.heard(live?.rest, at: Date(), previous: rest)
        if live?.musicPlaying == true { musicPlayedAt = Date() }
        previewing = live != nil
    }
    private var previewing = false
    #endif

    // MARK: Connecting

    /// Looks for the trainer by scanning, straight away: it advertises under a new address after every link, so an old one is
    /// no use.
    private func connectOrScan() {
        guard let central, central.state == .poweredOn, wanted else { return }
        guard peripheral == nil, !restarting, !central.isScanning else { return }
        scan()
    }

    private func clearSelection() {
        selectionTimer?.cancel()
        selectionTimer = nil
        fallbackRadio = nil
    }

    private func scan() {
        guard let central, central.state == .poweredOn else { return }
        clearSelection()
        status = .searching
        note("scan")
        central.scanForPeripherals(withServices: [service], options: nil)
    }

    private func open(_ trainer: CBPeripheral, how: String) {
        clearSelection()
        central?.stopScan()
        attemptTimeout?.cancel()
        peripheral = trainer
        trainer.delegate = self
        status = .connecting
        note("connect (\(how))")
        central?.connect(trainer, options: nil)
        let wait = search.connectWait(trainer.identifier)
        let timeout = DispatchWorkItem { [weak self, weak trainer] in
            guard let self, let trainer, self.peripheral === trainer, self.status == .connecting,
                  let central = self.central else { return }
            self.note("no connection in \(Int(wait)) s")
            self.search.missed(trainer.identifier)
            self.cancelAndScan(central)
        }
        attemptTimeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + wait, execute: timeout)
    }

    private func lost(_ trainer: CBPeripheral, error: Error? = nil) {
        guard peripheral === trainer else { return }
        attemptTimeout?.cancel()
        let why = (error as NSError?).map { "\($0.domain) \($0.code): \($0.localizedDescription)" } ?? "no error given"
        if status == .connected, !restarting {
            let now = Date()
            downAt = now
            let up = Int(readyAt.map { now.timeIntervalSince($0) } ?? 0)
            note("lost after \(up) s: \(why)")
        } else if !restarting {
            note("failed while \(status): \(why)")
        }
        if !restarting {
            search.missed(trainer.identifier, connectedFor: readyAt.map { Date().timeIntervalSince($0) } ?? 0)
        }
        trainer.delegate = nil
        peripheral = nil
        clearLink()
        status = .idle
        guard wanted else { return }
        if restarting {
            restarting = false; restartFallback?.cancel()
            scan()
            return
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in self?.connectOrScan() }
    }

    /// Forgets everything the link gave: its characteristics, the trainer's state, and commands still waiting. They fail and
    /// are not sent again. A running rest is kept for a short while (`tendRest`): it goes on on the trainer.
    private func clearLink() {
        heartPending = nil; wordsPending = nil
        heartCharacteristic = nil; state = nil
        commandCharacteristic = nil; wordsCharacteristic = nil; live = nil; words = nil; lastCue = nil
        helloCharacteristic = nil; helloSent = nil; liveCharacteristic = nil; onGate = TrainerOnGate(); offer = nil
        readyAt = nil
        if rest != nil, restDroppedAt == nil { restDroppedAt = Date() }
        failAnswers()
    }

    /// Finds the link service again, at most every 15 s.
    private func rediscover(_ trainer: CBPeripheral) {
        guard trainer.state == .connected, Date().timeIntervalSince(lastRediscovery) >= 15 else { return }
        lastRediscovery = Date()
        trainer.discoverServices([service])
    }

    // MARK: CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard central === self.central else { return }   // a session thrown away by `rebuild`
        switch central.state {
        case .poweredOn:
            note("Bluetooth on")
            connectOrScan()
        case .poweredOff, .resetting:
            // Every peripheral this session handed out is void now: forget the link, and look again when it's back on.
            note(central.state == .poweredOff ? "Bluetooth off" : "Bluetooth resetting")
            clearSelection()
            if status == .connected { downAt = Date() }
            attemptTimeout?.cancel(); restartFallback?.cancel(); restarting = false
            peripheral = nil
            clearLink()
            status = central.state == .poweredOff ? .bluetoothOff : .idle
        case .unauthorized:
            note("Bluetooth not allowed")
            status = .unauthorized
        default:
            break
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover trainer: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard central === self.central, status == .searching, !restarting, peripheral == nil,
              (advertisementData[CBAdvertisementDataIsConnectable] as? NSNumber)?.boolValue != false else { return }
        let rank = search.priority(trainer.identifier)
        note("found, signal \(RSSI.intValue), rank \(rank)")
        if rank == 0 { open(trainer, how: "fresh"); return }
        if let fallbackRadio, search.priority(fallbackRadio.identifier) <= rank { return }
        fallbackRadio = trainer
        guard selectionTimer == nil else { return }
        let timer = DispatchWorkItem { [weak self] in
            guard let self, self.status == .searching, !self.restarting, let radio = self.fallbackRadio else { return }
            self.open(radio, how: "again, rank \(self.search.priority(radio.identifier))")
        }
        selectionTimer = timer
        DispatchQueue.main.asyncAfter(deadline: .now() + TrainerSearch.alternativeWait, execute: timer)
    }

    func centralManager(_ central: CBCentralManager, didConnect trainer: CBPeripheral) {
        guard central === self.central, peripheral === trainer, status == .connecting, !restarting else { return }
        attemptTimeout?.cancel()
        note("connected")
        trainer.discoverServices([service])
        // A link that never gets as far as the service is let go and tried again, instead of waiting for the rescue.
        let discovery = DispatchWorkItem { [weak self, weak trainer] in
            guard let self, let trainer, self.peripheral === trainer, self.status == .connecting else { return }
            self.note("no service in \(Int(Self.serviceWait)) s")
            if let central = self.central {
                self.search.missed(trainer.identifier)
                self.cancelAndScan(central)
            }
        }
        attemptTimeout = discovery
        DispatchQueue.main.asyncAfter(deadline: .now() + Self.serviceWait, execute: discovery)
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect trainer: CBPeripheral, error: Error?) {
        if central === self.central { lost(trainer, error: error) }
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral trainer: CBPeripheral, error: Error?) {
        if central === self.central { lost(trainer, error: error) }
    }

    // MARK: CBPeripheralDelegate

    func peripheral(_ trainer: CBPeripheral, didDiscoverServices error: Error?) {
        guard trainer === peripheral, !restarting else { return }
        guard let link = trainer.services?.first(where: { $0.uuid == service }) else {
            // Not a trainer with this service (any more): drop it and look for one.
            note("no link service\(error.map { ": \($0.localizedDescription)" } ?? "")")
            central?.cancelPeripheralConnection(trainer)
            return
        }
        trainer.discoverCharacteristics([heartIn, stateOut, liveOut, commandIn, wordsOut, cueOut, helloIn], for: link)
    }

    func peripheral(_ trainer: CBPeripheral, didDiscoverCharacteristicsFor link: CBService, error: Error?) {
        guard trainer === peripheral, !restarting else { return }
        heartPending = nil; wordsPending = nil
        heartCharacteristic = link.characteristics?.first { $0.uuid == heartIn }
        commandCharacteristic = link.characteristics?.first { $0.uuid == commandIn }
        wordsCharacteristic = link.characteristics?.first { $0.uuid == wordsOut }
        helloCharacteristic = link.characteristics?.first { $0.uuid == helloIn }
        helloSent = nil
        liveCharacteristic = link.characteristics?.first { $0.uuid == liveOut }
        for uuid in [stateOut, liveOut] {
            if let c = link.characteristics?.first(where: { $0.uuid == uuid }) {
                trainer.setNotifyValue(true, for: c)
                trainer.readValue(for: c)
            }
        }
        if let c = link.characteristics?.first(where: { $0.uuid == cueOut }) { trainer.setNotifyValue(true, for: c) }
        guard heartCharacteristic != nil else {
            note("no heart characteristic\(error.map { ": \($0.localizedDescription)" } ?? "")")
            status = .connecting
            return
        }
        if status != .connected {
            let now = Date()
            note(downAt.map { String(format: "ready after %.1f s", now.timeIntervalSince($0)) } ?? "ready")
            readyAt = now; downAt = nil
        }
        attemptTimeout?.cancel()
        status = .connected
        sayHello()
    }

    /// Tells the trainer whose watch this is, once per link and again when the wearer changes.
    func sayHello() {
        guard let peripheral, connected, let c = helloCharacteristic, c.service != nil else { return }
        let hello = TrainerLinkProtocol.hello(wearer: wearer(), name: WKInterfaceDevice.current().name)
        guard !hello.isEmpty, hello != helloSent else { return }
        onGate = TrainerOnGate()
        helloSent = hello
        peripheral.writeValue(hello, for: c, type: .withResponse)
        if let offer, let opt = onGate.optIn(offer, wearer: wearer()) {
            peripheral.writeValue(opt, for: c, type: .withResponse)
        }
    }

    func peripheral(_ trainer: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard trainer === peripheral, !restarting else { return }
        if characteristic === wordsPending { wordsPending = nil }
        guard error == nil, let data = characteristic.value else { return }
        switch characteristic.uuid {
        case stateOut:
            state = TrainerLinkProtocol.state(data)
        case liveOut:
            guard characteristic === liveCharacteristic else { return }
            if helloSent != nil, let c = helloCharacteristic, let opt = onGate.optIn(data, wearer: wearer()) {
                offer = data
                trainer.writeValue(opt, for: c, type: .withResponse)
            }
            guard let next = onGate.receive(data) else { return }
            let stale = words.map { $0.wordsVersion != next.wordsVersion || $0.musicVersion != next.musicVersion } ?? true
            // The time left is as of when the trainer sent this packet: on this watch's clock from now.
            let heardRest = RestCountdown.heard(next.rest, at: Date(), previous: rest)
            restDroppedAt = nil
            if heardRest != rest { rest = heardRest }
            if next.musicPlaying { musicPlayedAt = Date() }
            if live != next { live = next }
            if next.weightOn { confirmOn?(.success(())) }
            if stale, wordsPending == nil, let c = wordsCharacteristic {
                wordsPending = c
                trainer.readValue(for: c)
            }
        case wordsOut:
            if let next = TrainerLinkProtocol.words(data), next != words { words = next }
        case cueOut:
            // A reconnect replays nothing: only a new sequence number is a new beep.
            guard let cue = TrainerLinkProtocol.cue(data), cue.sequence != lastCue else { return }
            lastCue = cue.sequence
            cues.send(cue)
        default:
            break
        }
    }

    func peripheral(_ trainer: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard trainer === peripheral, !restarting else { return }
        if characteristic.uuid == helloIn {
            if error != nil { helloSent = nil; onGate = TrainerOnGate() }   // said again on the next change or link
            return
        }
        if characteristic.uuid == commandIn {
            guard !answers.isEmpty else { return }
            let (_, done) = answers.removeFirst()
            if let error = error as? CBATTError {
                done(.failure(TrainerLinkProtocol.refusal(code: error.code.rawValue)))
            } else if let error = error as NSError? {
                done(.failure(TrainerLinkProtocol.refusal(code: error.code)))
            } else {
                done(.success(()))
            }
            return
        }
        guard characteristic.uuid == heartIn, characteristic === heartPending else { return }
        heartPending = nil
        if error != nil { rediscover(trainer) }
    }

    func peripheral(_ trainer: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        guard trainer === peripheral, !restarting else { return }
        if invalidatedServices.contains(where: { $0.uuid == service }) {
            note("the trainer changed its services")
            heartPending = nil; wordsPending = nil
            heartCharacteristic = nil; commandCharacteristic = nil; wordsCharacteristic = nil; live = nil
            helloCharacteristic = nil; helloSent = nil; liveCharacteristic = nil; onGate = TrainerOnGate(); offer = nil
            failAnswers()
            rediscover(trainer)
        }
    }

    private func failAnswers() {
        confirmOn?(.failure(.failed))
        let waiting = answers; answers = []
        for (_, done) in waiting { done(.failure(.failed)) }
    }
}
