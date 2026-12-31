import Foundation
import AVFoundation
import Speech
import SwiftUI

/// Voice control: say "wake up", then anything, as many times as you like, then "go to sleep".
///
/// The microphone stays open the whole time, in one continuous stream, so nothing you say is cut off between
/// commands. The phone's own speech recognition writes down what you say, on the phone, with nothing sent
/// anywhere. BlindExplorer doesn't act on its own voice: words it has just said don't count.
@MainActor
final class VoiceControl: ObservableObject {
    static let shared = VoiceControl()
    enum State { case OFF, PREPARING, SLEEPING, AWAKE }

    @Published private(set) var state: State = .OFF
    @Published private(set) var status = ""
    @Published private(set) var heard = ""
    /// The microphone voice control is listening through, said in Settings.
    @Published private(set) var micInUse = ""

    private let runner = CommandRunner()
    private let engine = AVAudioEngine()
    private var recognizer: SFSpeechRecognizer?
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var lastHeardAt = Date()
    private var quietUntil = Date.distantPast
    private var carry = ""
    private var flushWork: DispatchWorkItem?
    private var endWork: DispatchWorkItem?
    private var latest: [String] = []
    private var routeObserver: NSObjectProtocol?

    var listening: Bool { state == .SLEEPING || state == .AWAKE }
    var hasMicPermission: Bool { AVAudioSession.sharedInstance().recordPermission == .granted && SFSpeechRecognizer.authorizationStatus() == .authorized }

    private init() {
        // Two quiet minutes awake and it goes back to sleep by itself.
        Task { [weak self] in
            while true {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                guard let self else { return }
                if self.state == .AWAKE && !Speaker.shared.speaking && Date().timeIntervalSince(self.lastHeardAt) > 120 { self.sleep() }
            }
        }
        routeObserver = NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in if self?.listening == true { self?.pickMic() } }
        }
    }

    // ---- on and off ----

    /// Asks for the microphone and speech recognition, then starts.
    func requestAndStart() {
        AVAudioSession.sharedInstance().requestRecordPermission { ok in
            SFSpeechRecognizer.requestAuthorization { auth in
                Task { @MainActor in
                    if ok && auth == .authorized { self.start() }
                    else { Speaker.shared.say(tr("Voice control needs the microphone. You can allow it in your phone's settings for BlindExplorer."), interrupt: true) }
                }
            }
        }
    }

    /// announce false at app start, where only the welcome is spoken.
    func start(announce: Bool = true) {
        if state != .OFF { return }
        if !hasMicPermission { if announce { requestAndStart() }; return }
        state = .PREPARING
        Settings.shared.voiceControl = true
        let locale = Locale(identifier: I18n.language == "en" ? (Locale.current.language.languageCode?.identifier == "en" ? Locale.current.identifier : "en-US") : I18n.language)
        recognizer = SFSpeechRecognizer(locale: locale) ?? SFSpeechRecognizer(locale: Locale(identifier: "en-US"))
        guard let recognizer, recognizer.isAvailable else {
            status = tr("Voice control couldn't start: %1$s.", tr("speech recognition isn't available on this phone"))
            Speaker.shared.say(status, interrupt: true); state = .OFF; return
        }
        do {
            try startMic()
            state = .SLEEPING
            status = tr("Asleep. Say wake up.")
            if announce { Speaker.shared.say(tr("Voice control on. Say wake up, then what you want."), interrupt: true) }
        } catch {
            status = tr("Voice control couldn't start: %1$s.", error.localizedDescription)
            Speaker.shared.say(status, interrupt: true)
            state = .OFF
        }
    }

    func stop(say: Bool = true) {
        stopMic()
        state = .OFF
        Settings.shared.voiceControl = false
        status = tr("Voice control is off.")
        Speaker.shared.applyAudio()
        if say { Speaker.shared.say(tr("Voice control off."), interrupt: true) }
    }

    /// Only the phone's own speech recognition is on iPhone.
    func setEngine(_ e: SpeechEngine) { Settings.shared.recognizer = .PHONE; Settings.shared.recognizerChosen = true }

    /// Listen for a command now, without saying wake up: from a button, like a press on Meta glasses.
    func listenNow() {
        switch state {
        case .SLEEPING: wake()
        case .OFF: start(); Speaker.shared.say(tr("Starting voice control. Press again once it's ready."), interrupt: true)
        default: break
        }
    }

    private func wake() {
        if state != .SLEEPING { return }
        state = .AWAKE
        AppLog.i("Voice", "Awake")
        status = tr("Awake. Say what you want, or go to sleep.")
        lastHeardAt = Date()
        Speaker.shared.stop()
        Speaker.shared.chime(rising: true)
        quietUntil = Date().addingTimeInterval(0.35)
        restartTask()
    }

    private func sleep() {
        if state != .AWAKE { return }
        state = .SLEEPING
        AppLog.i("Voice", "Asleep")
        status = tr("Asleep. Say wake up.")
        carry = ""
        Speaker.shared.stop()
        Speaker.shared.chime(rising: false)
        quietUntil = Date().addingTimeInterval(0.35)
        restartTask()
    }

    // ---- the microphone ----

    /// Bluetooth microphones connected now, by name.
    func bluetoothMics() -> [String] {
        (AVAudioSession.sharedInstance().availableInputs ?? []).filter { [.bluetoothHFP, .bluetoothLE].contains($0.portType) }.map(\.portName)
    }

    /// Chooses the microphone: a headset's when one is connected and allowed, otherwise the phone's.
    private func pickMic() {
        let session = AVAudioSession.sharedInstance()
        let inputs = session.availableInputs ?? []
        let s = Settings.shared
        var pick: AVAudioSessionPortDescription?
        if s.voiceMic == .HEADSET {
            let headsets = inputs.filter { [.bluetoothHFP, .bluetoothLE, .headsetMic, .usbAudio].contains($0.portType) }
            pick = s.voiceMicDevice.isEmpty ? headsets.first : headsets.first { $0.portName == s.voiceMicDevice } ?? headsets.first { ![.bluetoothHFP, .bluetoothLE].contains($0.portType) }
        }
        pick = pick ?? inputs.first { $0.portType == .builtInMic }
        try? session.setPreferredInput(pick)
        micInUse = pick.map { $0.portType == .builtInMic ? tr("the phone's microphone") : tr("%1$s's microphone", $0.portName) } ?? tr("the phone's microphone")
    }

    func restartMic() { if listening { stopMic(); try? startMic() } }

    private func startMic() throws {
        let session = AVAudioSession.sharedInstance()
        var opts: AVAudioSession.CategoryOptions = [.defaultToSpeaker, .allowBluetoothA2DP, .mixWithOthers]
        if Settings.shared.voiceMic == .HEADSET { opts.insert(.allowBluetooth) }
        if Settings.shared.audioDucking != .OFF { opts.insert(.duckOthers) }
        try session.setCategory(.playAndRecord, mode: .default, options: opts)
        try session.setActive(true)
        pickMic()
        let input = engine.inputNode
        let fmt = input.outputFormat(forBus: 0)
        input.removeTap(onBus: 0)
        input.installTap(onBus: 0, bufferSize: 1024, format: fmt) { [weak self] buf, _ in self?.request?.append(buf) }
        engine.prepare()
        try engine.start()
        restartTask()
    }

    private func stopMic() {
        task?.cancel(); task = nil
        request?.endAudio(); request = nil
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
    }

    /// A new recognition for the next thing said. iOS limits each to about a minute, so each utterance gets its own.
    private func restartTask() {
        task?.cancel()
        request?.endAudio()
        guard listening, let recognizer else { return }
        let r = SFSpeechAudioBufferRecognitionRequest()
        r.shouldReportPartialResults = true
        if recognizer.supportsOnDeviceRecognition { r.requiresOnDeviceRecognition = true }
        r.contextualStrings = VoiceControl.bias
        r.taskHint = .search
        request = r
        latest = []
        task = recognizer.recognitionTask(with: r) { [weak self] result, error in
            let texts = result?.transcriptions.map(\.formattedString) ?? []
            let final = result?.isFinal ?? false
            Task { @MainActor in self?.onResult(texts, final: final, failed: error != nil && result == nil) }
        }
        // Every minute or so, start afresh even in silence.
        DispatchQueue.main.asyncAfter(deadline: .now() + 50) { [weak self, weak r] in
            if let self, let r, self.request === r, self.latest.isEmpty { self.restartTask() }
        }
    }

    private func onResult(_ texts: [String], final: Bool, failed: Bool) {
        if failed { if listening { DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in self?.restartTask() } }; return }
        if Date() < quietUntil { return }
        guard let best = texts.first?.lowercased(), !best.isEmpty else { return }
        latest = texts
        if let c = flushWork, !carry.isEmpty { c.cancel() }   // speech started again: hold on for the rest
        // Said over BlindExplorer: only your own words count, and stop, quiet and the like just stop its speech.
        if Speaker.shared.speaking {
            let mine = yours(best)
            if mine.filter({ $0.count >= 3 }).isEmpty { return }
            if VoiceControl.hush.contains(CommandParser.clean(best)) { Speaker.shared.stop(); restartTask(); return }
        }
        switch state {
        case .SLEEPING:
            if let r = best.range(of: "wake up") {
                let before = best[..<r.lowerBound].trimmingCharacters(in: .whitespaces)
                if ["", "hey", "ok", "okay", "hey blind explorer", "blind explorer", "hi"].contains(before) {
                    let rest = best[r.upperBound...].trimmingCharacters(in: CharacterSet(charactersIn: " ,."))
                    wake()
                    if !rest.isEmpty { handle(rest) }
                    return
                }
            }
            if final { restartTask() }
        case .AWAKE:
            // The end of what you said: a pause as long as Pause before I stop listening, or the recognizer's own end.
            endWork?.cancel()
            let w = DispatchWorkItem { [weak self] in self?.finishUtterance() }
            endWork = w
            if final { finishUtterance() }
            else { DispatchQueue.main.asyncAfter(deadline: .now() + Double(min(Settings.shared.listenPause.ms, 1500)) / 1000, execute: w) }
        default: break
        }
    }

    private func finishUtterance() {
        endWork?.cancel(); endWork = nil
        let guesses = latest
        restartTask()
        guard state == .AWAKE, !guesses.isEmpty else { return }
        var text = CommandParser.pickBest(guesses)
        if Speaker.shared.speaking || Speaker.shared.talkingWithin(1) {
            // Over BlindExplorer's speech: start from the first word that's yours.
            if let first = yours(text.lowercased()).first, let r = text.lowercased().range(of: first) { text = String(text[r.lowerBound...]) }
            Speaker.shared.stop()
        }
        handle(text)
    }

    /// The words heard that BlindExplorer hasn't just said itself.
    private func yours(_ heard: String) -> [String] {
        let own = Speaker.shared.recentWords()
        return heard.split(separator: " ").map(String.init).filter { !own.contains($0.lowercased().trimmingCharacters(in: .punctuationCharacters)) }
    }

    /// Commands heard exactly: no names or numbers.
    private func simple(_ c: Command) -> Bool {
        switch c { case .navigate, .find, .beacon, .place, .other, .saveSpot, .rate: return false; default: return true }
    }

    private func handle(_ said: String) {
        guard state == .AWAKE else { return }
        lastHeardAt = Date()
        flushWork?.cancel()
        // Said in pieces, with a pause in the middle: "directions to the ... McDonald's".
        let joined = carry.isEmpty ? said : "\(carry) \(said)"
        carry = ""
        let extra = Settings.shared.listenPause.ms - 1500
        let w = DispatchWorkItem { [weak self] in guard let self else { return }; let t = self.carry; self.carry = ""; if !t.isEmpty { self.act(t) } }
        if CommandParser.unfinished(joined) { carry = joined; heard = "\(joined) ..."; flushWork = w; DispatchQueue.main.asyncAfter(deadline: .now() + 8, execute: w) }
        else if extra > 0 && !simple(CommandParser.parse(joined)) { carry = joined; heard = "\(joined) ..."; flushWork = w; DispatchQueue.main.asyncAfter(deadline: .now() + Double(extra) / 1000, execute: w) }
        else { act(joined) }
    }

    private func act(_ joined: String) {
        guard state == .AWAKE else { return }
        heard = joined
        let cmd = CommandParser.parse(joined)
        if cmd == .sleep { sleep(); return }
        if cmd == .voiceOff { stop(); return }
        AppLog.i("Voice", "Command: \(cmd) from \"\(joined)\"")
        Task { await runner.run(cmd, text: joined) }
    }

    /// Said over BlindExplorer, these just stop its speech.
    static let hush: Set<String> = ["stop", "quiet", "be quiet", "shh", "shush", "hush", "silence", "stop talking", "shut up", "enough",
        "okay", "ok", "thanks", "thank you", "stop it", "never mind", "nevermind", "pause", "wait"]
    /// Words and phrases the speech recognition should expect.
    static let bias = ["wake up", "go to sleep", "where am I", "repeat", "how far", "recalculate", "stop navigation", "directions to",
        "driving directions to", "walking directions to", "getting warmer to", "take me home", "take me to", "the nearest",
        "pedestrian", "motorized", "mute", "unmute", "what's around me", "beacon on", "call Aira", "call Be My Eyes",
        "turn off", "turn on", "street names", "intersections", "traffic lights", "verbosity", "audio ducking"]
}

/// The Voice control switch, asking for the microphone the first time. Used on the Explore tab and in settings.
struct VoiceControlSwitch: View {
    @ObservedObject private var v = VoiceControl.shared
    var body: some View {
        SwitchRow(tr("Voice control"), v.state != .OFF) { on in
            if !on { v.stop() } else {
                Settings.shared.recognizerChosen = true
                if v.hasMicPermission { v.start() } else { v.requestAndStart() }
            }
        }
    }
}

/// The Voice control page of Settings and help.
struct VoiceControlSection: View {
    @ObservedObject private var v = VoiceControl.shared
    @ObservedObject private var s = Settings.shared
    var body: some View {
        if AppNav.shared.settingsOption == nil {
            VoiceControlSwitch()
            BodyText(v.status, size: 17).padding(.vertical, 4)
            if !v.heard.isEmpty { BodyText(tr("Last heard: %1$s", v.heard)) }
            BodyText(SpeechEngine.PHONE.label + ". " + tr("Uses the speech recognition built into your phone, on the phone."))
        }
        Choices(tr("Microphone"), VoiceMic.allCases.map { ($0, $0.label) }, s.voiceMic) { s.voiceMic = $0; v.restartMic() }
        if s.voiceMic == .HEADSET {
            let mics = v.bluetoothMics()
            var seen = Set<String>()
            let names = (mics + (s.voiceMicDevice.isEmpty ? [] : [s.voiceMicDevice])).filter { seen.insert($0).inserted }
            Choices(tr("Bluetooth microphone"), [("", tr("Any that's connected"))] + names.map { ($0, $0) }, s.voiceMicDevice) { s.voiceMicDevice = $0; v.restartMic() }
            if AppNav.shared.settingsOption == nil {
                BodyText(tr("Choose your glasses or earbuds here so voice control never uses another Bluetooth microphone, like your car's, which hears everyone in the car. When the one you chose isn't connected, voice control listens through the phone."))
            }
        }
        if AppNav.shared.settingsOption == nil {
            if !v.micInUse.isEmpty && v.state != .OFF { BodyText(tr("Listening through %1$s.", v.micInUse)) }
            BodyText(tr("With A headset's, when one is connected, voice control listens through your headset's microphone whenever one is connected: wired, USB or Bluetooth, Meta glasses included, so you don't have to talk to your phone. It switches by itself when you connect or disconnect one. A Bluetooth headset has to go into call mode for its microphone, so while voice control is on, its sound may be a little lower in quality. Choose The phone's own to keep listening through the phone."))
        }
        Choices(tr("Pause before I stop listening"), ListenPause.allCases.map { ($0, $0.label) }, s.listenPause) { s.listenPause = $0 }
        if AppNav.shared.settingsOption == nil {
            BodyText(tr("How long a pause means you've finished speaking. Choose Long or Very long if you speak slowly, stutter, or need time to think. If you stop in the middle, like directions to the, BlindExplorer waits for the rest."))
            BodyText(tr("Say wake up, wait for the two rising beeps, then say what you want. You can keep giving commands; say go to sleep when you're done. After two quiet minutes it goes back to sleep by itself. Say stop listening to turn voice control off.")).padding(.vertical, 8)
            Heading(tr("What you can say"))
            BodyText(CommandRunner.help)
        }
    }
}
