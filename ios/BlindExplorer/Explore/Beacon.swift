import Foundation

/// The beacon: a beep that tells you, without words, how close a place is and which way.
///
/// Like the proximity beeps in Nearby Explorer, the pitch rises as you get closer, and the beeps come faster
/// too. Like Soundscape's audio beacon, the beep comes from the place's direction in headphones, left or right.
/// Facing the place, within about 20 degrees, each beep is doubled, like a sonar ping; with the place behind
/// you, the beep is low and soft. Every so often, and whenever you ask, it says the distance and direction in words.
@MainActor
final class Beacon: ObservableObject {
    static let shared = Beacon()
    @Published private(set) var target: Place?
    /// Distance and direction, for the screen; updated every few seconds.
    @Published private(set) var status = ""
    private var job: Task<Void, Never>?
    private var lastSpokenBand = -1
    private var lastSpokenAt = Date.distantPast
    private var spokeOnce = false

    var active: Bool { target != nil }

    func start(_ place: Place) {
        stop(silent: true)
        target = place
        lastSpokenBand = -1; spokeOnce = false
        LocationHub.shared.startCompass()
        let f = LocationHub.shared.fix
        var words = tr("Beacon on %1$s", place.name)
        if let f { words += ", " + Units.words(Geo.distance(f.pos, place.pos)) }
        if let f { let w = LiveExplorer.shared.direction(f, place.pos); if !w.isEmpty { words += ", " + w } }
        Speaker.shared.say(words + tr(". Higher and faster beeps mean closer; a double beep means you're facing it."), interrupt: true)
        job = Task { await loop() }
    }

    func stop(silent: Bool = false) {
        job?.cancel(); job = nil
        if target != nil {
            LocationHub.shared.stopCompass()
            target = nil; status = ""
            if !silent { Speaker.shared.say(tr("Beacon off."), interrupt: true) }
        }
    }

    /// "Where is it": distance and direction, in words.
    func tell() {
        guard let p = target else { Speaker.shared.say(tr("No beacon on."), interrupt: true); return }
        guard let f = LocationHub.shared.fix else { Speaker.shared.say(tr("No GPS position yet."), interrupt: true); return }
        Speaker.shared.say(words(p, f), interrupt: true)
    }

    private func words(_ p: Place, _ f: Fix) -> String {
        let d = Geo.distance(f.pos, p.pos)
        let dir = LiveExplorer.shared.direction(f, p.pos, facing: facing())
        return [p.name, Units.words(d), dir].filter { !$0.isEmpty }.joined(separator: ", ") + "."
    }

    /// Which way you face: moving, the way you're going; stopped, the way the top of the phone points.
    private func facing() -> Double? { LocationHub.shared.fix?.course ?? LocationHub.shared.heading }

    private func sleep(_ ms: Int) async { try? await Task.sleep(nanoseconds: UInt64(ms) * 1_000_000) }

    /// Three quick rising beeps, the beacon's arrival sound.
    func arrivalTune() async {
        let sp = Speaker.shared
        sp.tone(880, 0.09); await sleep(130); sp.tone(1175, 0.09); await sleep(130); sp.tone(1568, 0.14); await sleep(200)
    }

    private func loop() async {
        let s = Settings.shared, sp = Speaker.shared
        while !Task.isCancelled {
            guard let p = target else { return }
            guard let f = LocationHub.shared.fix else { await sleep(1000); continue }
            let d = Geo.distance(f.pos, p.pos)
            // Arrived: three quick rising beeps, said in words, and the beacon turns off.
            if d <= max(s.arrivalDistance.meters, min(f.accuracy, 15)) {
                await arrivalTune(); await sleep(100)
                sp.say(tr("You've reached %1$s. Beacon off.", p.name), interrupt: true)
                job = nil; stop(silent: true)
                return
            }
            let face = facing()
            let rel = face.map { Geo.angleDiff($0, Geo.bearing(f.pos, p.pos)) }
            status = String(words(p, f).dropLast())
            // Words: when the distance band changes, at most every 15 seconds, or every 60 seconds anyway.
            let b = band(d), now = Date()
            if (b != lastSpokenBand && now.timeIntervalSince(lastSpokenAt) > 15) || now.timeIntervalSince(lastSpokenAt) > 60 {
                let first = !spokeOnce
                spokeOnce = true; lastSpokenBand = b; lastSpokenAt = now
                if !first && s.liveExploration { sp.say(status + ".") }
            }
            // Pitch: about 330 Hz at a quarter mile or more, rising to about 1,600 Hz at the door.
            let closeness = (log(400.0) - log(min(400, max(5, d)))) / (log(400.0) - log(5.0))
            let freq = 330 * pow(2, closeness * 2.3)
            // Beeps every 2 seconds far away, every half second close up.
            let gap = Int(2000 - closeness * 1550)
            if !sp.speaking && s.liveExploration {
                let pan = rel.map { max(-1, min(1, sin($0 * .pi / 180))) } ?? 0
                if let r = rel {
                    if abs(r) <= 20 { sp.tone(freq, 0.07, pan: pan); await sleep(110); sp.tone(freq, 0.07, pan: pan) }
                    else if abs(r) >= 135 { sp.tone(freq * 0.5, 0.14, pan: pan, volume: 0.5) }
                    else { sp.tone(freq, 0.11, pan: pan) }
                } else { sp.tone(freq, 0.11) }
            }
            await sleep(gap)
        }
    }

    /// Distance bands for speaking: closer bands are smaller.
    private func band(_ d: Double) -> Int {
        switch d {
        case ..<15: return 0
        case ..<30: return 1
        case ..<60: return 2
        case ..<100: return 3
        case ..<200: return 4
        case ..<400: return 5
        case ..<800: return 6
        default: return 7 + Int(d / 1600)
        }
    }
}
