# BlindExplorer for iPhone

A native Swift and SwiftUI port of the Android app, on the `ios` branch. Same maps, same routing engine
(Valhalla), same translations and user guide, and the same layout: five tabs (Explore, Map browsing,
Where to, Favorites, Settings and help), with every page, button, switch and setting in the same order
and with the same wording.

## What's ported

- Live exploration: streets, intersections (cross street, brief, normal, detailed, separately for walking
  and in a vehicle, with the distance switches), places you pass, highway exits, areas and zip codes, GPS
  signal announcements, start-up welcome, travel mode.
- Where am I, What's Around wand, beacon, favorite alerts and the favorite countdown, shake for Where am I,
  battery saving while still.
- Guidance: walking, driving, getting warmer and public transit (Transitous), with heads-ups, get ready,
  off-route recalculation, the last few steps to the door, arrival side, routes across two maps (online or
  joined offline), practice mode, Aira and Be My Eyes at arrival.
- Map browsing with direct touch for VoiceOver, plus VoiceOver actions.
- Search on the maps and online (Photon), offering to download the right map.
- Map manager with countries that expand, Download all, updates, and background map updates.
- Voice control with the full command set, using Apple's on-device speech recognition.
- Camera: crosswalk alignment and finding the door (Apple's text recognition).
- Map reports and on-phone fixes, back up and restore (the same file as Android, so backups move between
  phones), Send logs and Copy logs, the user guide and licenses.

## Not yet

- Traffic lights in the camera: the detector model needs ONNX Runtime for iOS, whose Swift package and
  download site are no longer available. It builds without it and says the camera couldn't start.
- Meta glasses' capture button and microphone through Meta's toolkit: needs BlindExplorer registered for
  iOS in Meta's Wearables Developer Center. Speech and voice control already work through the glasses as a
  Bluetooth headset.
- Parakeet speech recognition: iPhone uses Apple's own on-device recognition.
- Signing, TestFlight and the App Store: need an Apple Developer account.

## Building

`xcodegen generate` in this folder, then build in Xcode, or let `.github/workflows/ios.yml` build it.
