# BlindExplorer for iOS

A native Swift and SwiftUI port of BlindExplorer, in progress. It reads the same offline maps, translations
and user guide as the Android app.

- Generate the Xcode project with XcodeGen: `cd ios && xcodegen generate`.
- GitHub Actions builds it for the simulator on every change (.github/workflows/ios.yml).

Ported so far: maps catalog, download (with Download all) and delete, the offline street database,
Where am I, live exploration of streets and intersections with separate walking and vehicle settings,
offline walking and driving routes with Valhalla, search, Where to, basic turn-by-turn guidance, speech,
settings (choosing an option goes straight back), and the user guide and release notes.

Still to port: routes across two maps, the full guidance (Android's Guidance.kt), places and What's
Around, favorites, map browsing, voice control, camera help, transit, Aira and Be My Eyes, map reports,
backup, braille output, and translations for the few iOS-only phrases.
