# BlindExplorer for iOS

A native Swift and SwiftUI port of BlindExplorer, in progress. It reads the same offline maps, translations
and user guide as the Android app.

- Generate the Xcode project with XcodeGen: `cd ios && xcodegen generate`.
- GitHub Actions builds it for the simulator on every change (.github/workflows/ios.yml).

Ported so far: maps catalog, download and delete, the offline street database, Where am I, live
exploration of streets and intersections with separate walking and vehicle settings, speech, settings,
and the user guide.

Still to port: Where to and routing (Valhalla has an iOS build), guidance, places and search, favorites,
map browsing, What's Around, voice control, camera help, transit, map reports, backup, and VoiceOver
gestures.
