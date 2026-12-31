import AVFoundation
import UIKit

/// BlindExplorer's voice. It speaks for itself with the phone's speech voices, so announcements are never
/// lost while VoiceOver is busy, and lowers other audio while it talks. With the screen on and VoiceOver
/// running, it can also hand an announcement to VoiceOver for a braille display.
@MainActor
final class Speaker: NSObject, ObservableObject {
    static let shared = Speaker()
    private let synth = AVSpeechSynthesizer()
    private var lastText = "", lastTime = Date.distantPast

    private override init() {
        super.init()
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .voicePrompt, options: [.duckOthers, .interruptSpokenAudioAndMixWithOthers])
    }

    /// Says [text]. With [interrupt], whatever is being said stops first. The same words within ten
    /// seconds are said once.
    func say(_ text: String, interrupt: Bool = false) {
        let t = text.trimmingCharacters(in: .whitespaces)
        guard !t.isEmpty else { return }
        if !interrupt && t == lastText && Date().timeIntervalSince(lastTime) < 10 { return }
        lastText = t; lastTime = Date()
        if interrupt { synth.stopSpeaking(at: .immediate) }
        try? AVAudioSession.sharedInstance().setActive(true)
        let u = AVSpeechUtterance(string: t)
        u.rate = Float(min(AVSpeechUtteranceMaximumSpeechRate, AVSpeechUtteranceDefaultSpeechRate * Float(Settings.shared.speechRate)))
        u.voice = AVSpeechSynthesisVoice(language: I18n.language == "en" ? AVSpeechSynthesisVoice.currentLanguageCode() : I18n.language)
        synth.speak(u)
    }

    func stop() { synth.stopSpeaking(at: .immediate) }

    /// A short beep before a walking intersection, as on Android.
    func beep() { AudioServicesPlaySystemSound(1103) }
}
