import AVFoundation
import UIKit

/// BlindExplorer's own voice. Live exploration, What's Around wand and guidance speak through this so they
/// work with the screen off and in other apps. It speaks with the phone's voices, as navigation speech, so
/// music and podcasts dip while it talks (Audio ducking) instead of stopping.
@MainActor
final class Speaker: NSObject, ObservableObject, AVSpeechSynthesizerDelegate {
    static let shared = Speaker()
    private let synth = AVSpeechSynthesizer()
    private var lastText = "", lastTime = Date.distantPast
    /// Utterances queued but not finished.
    private var inFlight: [AVSpeechUtterance] = []
    /// Something you asked for (Where am I, a command's answer), still being said: never cut off by automatic announcements.
    private var asked: AVSpeechUtterance?
    /// When BlindExplorer last stopped talking.
    private(set) var stoppedTalkingAt = Date.distantPast
    /// Everything BlindExplorer has said, newest first, shown as Recent announcements on the Explore tab.
    @Published private(set) var history: [String] = []
    /// What was said in the last 20 seconds, so voice control can tell BlindExplorer's own voice from yours.
    private var recent: [(Date, String)] = []

    /// The voices on the phone: identifier to a readable description, sorted by language.
    var voices: [(String, String)] {
        AVSpeechSynthesisVoice.speechVoices()
            .sorted { ($0.language, $0.name) < ($1.language, $1.name) }
            .map { v in
                let lang = Locale.current.localizedString(forIdentifier: v.language) ?? v.language
                let quality: String
                switch v.quality {
                case .premium: quality = tr("very high quality")
                case .enhanced: quality = tr("high quality")
                default: quality = tr("normal quality")
                }
                return (v.identifier, "\(lang), \(v.name), \(quality)")
            }
    }

    private override init() {
        super.init()
        synth.delegate = self
        applyAudio()
    }

    /// The audio session: spoken as navigation prompts, with other audio turned down while speaking if
    /// Audio ducking is on, mixed in otherwise.
    func applyAudio() {
        // While voice control listens, the session also records; it sets it up itself.
        if VoiceControl.shared.listening { VoiceControl.shared.restartMic(); return }
        let opts: AVAudioSession.CategoryOptions = Settings.shared.audioDucking == .OFF
            ? [.mixWithOthers] : [.duckOthers, .interruptSpokenAudioAndMixWithOthers]
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .voicePrompt, options: opts)
    }

    private func voice() -> AVSpeechSynthesisVoice? {
        let wanted = Settings.shared.speechVoice
        // The voice speaks the app's language: the chosen voice when it's in that language, otherwise the
        // phone's own voice for it.
        if !wanted.isEmpty, let v = AVSpeechSynthesisVoice(identifier: wanted), v.language.hasPrefix(I18n.language) { return v }
        return AVSpeechSynthesisVoice(language: I18n.language == "en" ? AVSpeechSynthesisVoice.currentLanguageCode() : I18n.language)
    }

    private func utterance(_ text: String) -> AVSpeechUtterance {
        let s = Settings.shared
        let u = AVSpeechUtterance(string: text)
        // Android's rate 1.0 is normal speed; iOS's normal is the default rate, and 8 times is beyond its maximum.
        let r = AVSpeechUtteranceDefaultSpeechRate * Float(pow(s.speechRate, 0.5))
        u.rate = min(AVSpeechUtteranceMaximumSpeechRate, max(AVSpeechUtteranceMinimumSpeechRate, r))
        u.pitchMultiplier = Float(min(2, max(0.5, s.speechPitch)))
        u.volume = Float(min(1, s.speechVolume + Double(s.voiceBoost.db) / 40))
        u.voice = voice()
        return u
    }

    /// Speaks [text]. [interrupt] cuts off whatever is being said; otherwise it waits its turn.
    func say(_ text: String, interrupt: Bool = false) {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        let now = Date()
        // The same words twice within 10 seconds are never worth hearing.
        if !interrupt && t == lastText && now.timeIntervalSince(lastTime) < 10 { return }
        lastText = t; lastTime = now
        recent.append((now, t)); if recent.count > 8 { recent.removeFirst() }
        addHistory(t)
        // Braille: everything BlindExplorer says also goes to VoiceOver, for a braille display. VoiceOver
        // drops announcements while the screen is locked, so BlindExplorer always speaks for itself then.
        let screenOn = UIApplication.shared.applicationState == .active
        if Settings.shared.brailleOutput != .OFF && screenOn && UIAccessibility.isVoiceOverRunning {
            UIAccessibility.post(notification: .announcement, argument: NSAttributedString(string: t, attributes: [.accessibilitySpeechQueueAnnouncement: true]))
            log("to screen reader: \(t.prefix(60))")
            if Settings.shared.brailleOutput == .SCREEN_READER_ONLY { return }
        }
        try? AVAudioSession.sharedInstance().setActive(true)
        if interrupt {
            // Something you asked for: what's being said stops, and this is said in full.
            synth.stopSpeaking(at: .immediate); inFlight.removeAll()
            let u = utterance(t); asked = u; inFlight.append(u); synth.speak(u)
            log("asked: \(t.prefix(60))")
            return
        }
        // Never let announcements pile up: if two are already waiting, the newest replaces them. But an
        // automatic announcement never cuts off something you asked for: it waits until that's finished.
        if inFlight.count >= 2 && asked == nil { synth.stopSpeaking(at: .immediate); inFlight.removeAll(); log("flush for: \(t.prefix(40))") }
        let u = utterance(t); inFlight.append(u); synth.speak(u)
    }

    func stop() { log("stop"); synth.stopSpeaking(at: .immediate); inFlight.removeAll(); asked = nil }

    var speaking: Bool { !inFlight.isEmpty }
    /// Talking, or stopped less than [seconds] ago.
    func talkingWithin(_ seconds: Double) -> Bool { speaking || Date().timeIntervalSince(stoppedTalkingAt) < seconds }

    func recentWords() -> Set<String> {
        let since = Date().addingTimeInterval(-20)
        return Set(recent.filter { $0.0 >= since }.flatMap { $0.1.lowercased().components(separatedBy: CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "'")).inverted) }.filter { !$0.isEmpty })
    }

    /// Whether BlindExplorer's voice comes out of the phone's own loudspeaker, where the microphone hears it.
    var onLoudspeaker: Bool {
        AVAudioSession.sharedInstance().currentRoute.outputs.allSatisfy { $0.portType == .builtInSpeaker || $0.portType == .builtInReceiver }
    }

    private func addHistory(_ text: String) {
        if history.first == text { return }
        history.insert(text, at: 0)
        if history.count > 50 { history.removeLast(history.count - 50) }
    }

    private func log(_ s: String) { AppLog.i("Speech", s) }

    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, didFinish u: AVSpeechUtterance) { Task { @MainActor in self.done(u) } }
    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, didCancel u: AVSpeechUtterance) { Task { @MainActor in self.done(u) } }
    private func done(_ u: AVSpeechUtterance) {
        inFlight.removeAll { $0 === u }
        if asked === u { asked = nil }
        if inFlight.isEmpty {
            stoppedTalkingAt = Date()
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }

    // ---- Sounds and vibration ----
    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private var engineReady = false

    /// Tones, each (frequency, seconds), with [gap] seconds between, panned left (-1) to right (+1).
    private func play(_ tones: [(Double, Double)], gap: Double = 0.06, pan: Double = 0, volume: Double = 0.5) {
        let rate = 44100.0
        guard let fmt = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 2) else { return }
        if !engineReady {
            engine.attach(player)
            engine.connect(player, to: engine.mainMixerNode, format: fmt)
            engineReady = true
        }
        let total = tones.reduce(0) { $0 + $1.1 } + gap * Double(max(0, tones.count - 1))
        guard let buf = AVAudioPCMBuffer(pcmFormat: fmt, frameCapacity: AVAudioFrameCount(total * rate) + 1) else { return }
        buf.frameLength = buf.frameCapacity
        let l = buf.floatChannelData![0], r = buf.floatChannelData![1]
        for i in 0..<Int(buf.frameLength) { l[i] = 0; r[i] = 0 }
        let left = volume * cos((pan + 1) * .pi / 4), right = volume * sin((pan + 1) * .pi / 4)
        var at = 0
        let fade = Int(rate * 0.006)
        for (freq, len) in tones {
            let n = Int(len * rate)
            for i in 0..<n where at + i < Int(buf.frameLength) {
                let env = min(1, Double(i) / Double(fade), Double(n - i) / Double(fade))
                let v = sin(2 * .pi * freq * Double(i) / rate) * env
                l[at + i] = Float(v * left); r[at + i] = Float(v * right)
            }
            at += n + Int(gap * rate)
        }
        try? AVAudioSession.sharedInstance().setActive(true)
        if !engine.isRunning { try? engine.start() }
        player.scheduleBuffer(buf, completionHandler: nil)
        player.play()
    }

    /// A short beep, like HumanWare's when an intersection is detected.
    func beep() { play([(880, 0.12)]) }
    /// Two short beeps, rising (awake) or falling (asleep).
    func chime(rising: Bool) { play(rising ? [(660, 0.11), (990, 0.11)] : [(990, 0.11), (660, 0.11)]) }
    /// A tone at [freq] for [seconds]: beacon beeps.
    func tone(_ freq: Double, _ seconds: Double, pan: Double = 0, volume: Double = 0.55) { play([(freq, seconds)], pan: pan, volume: volume) }
    /// A short vibration.
    func tick(_ ms: Int = 30) {
        let g = UIImpactFeedbackGenerator(style: ms > 60 ? .heavy : .light)
        g.impactOccurred()
    }
}
