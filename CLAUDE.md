# Working on BlindExplorer

## Keep the user guide and release notes current (every change)

The user guide and release notes are the single source for help, in the app and in the browser:

- `docs/user-guide.md` is shown on the Help tab (bundled into the app as an asset) and opened in
  the browser by "Open user guide in browser" at the top of the Help tab.
- `docs/release-notes.md` is opened by "Open release notes in browser".

With every change people will notice (a new feature, a changed button, setting, prompt or
behaviour, a removed feature):

1. Update `docs/user-guide.md` so it describes the app exactly as it now is. Use the exact
   on-screen wording for buttons, settings and spoken prompts. Remove anything no longer true.
2. Bump `versionName` and `versionCode` in `app/build.gradle.kts`, and add a
   `## Version x.y.z` section at the top of `docs/release-notes.md` in plain language.
   The build fails if the current version has no release notes.

Translations: the app is in English, Spanish (es), Arabic (ar), Japanese (ja), German (de) and Turkish (tr).
- Every on-screen or spoken English string goes through tr("..."), with %1$s-style placeholders
  for values, and needs an entry in app/src/main/assets/i18n/es.json, ar.json, ja.json, de.json and tr.json.
  Missing entries fall back to English. Use whole sentences, never English words as arguments.
- Make the same change in docs/user-guide.es.md, .ar.md, .ja.md, .de.md and .tr.md, and add the new version's
  section to docs/release-notes.es.md, .ar.md, .ja.md, .de.md and .tr.md. Keep "## Version x.y.z" headings in
  English in every language: the updater reads them.
- Voice control commands are English only; keep command phrases in English in translations.

Writing style for both files: plain English for blind users, short paragraphs, `#` headings and
`-` bullet points only. No tables, no images, no nested lists, no HTML. Bold, code marks and
links are stripped by the in-app reader, so don't rely on them for meaning.

The user guide follows HumanWare's user guides (StellarTrek, Victor Reader Stream, BrailleNote):
- One `#` title, then `## N Chapter` and `### N.N Section`, numbered, Title Case, no skipped levels.
  Keep the title block (version and month, updated with each version), About, Contents list,
  Conventions, and the end chapters: Troubleshooting, Safety Precautions, Privacy, sources, Contact.
- Procedures: a lead-in line "To do something:" then one `-` bullet per step, in order.
- "Note:", "Important:" and "Tip:" start a paragraph. Spoken words go in double quotes; buttons and
  settings use their exact on-screen names without quotes. Cross-references say "See section N.N."
- Eighth-grade reading level: short sentences, common words, one idea per sentence. Spell out an
  abbreviation the first time.

## Map data

BlindExplorer is fully OpenStreetMap and offline. tools/build_region.py builds a region's street
database; .github/workflows/maps.yml builds every region in tools/*-regions.json (us-, uk-, lb-, pa-, de-, tr-, nl-, cz-, lk-, in-, pl-, tw-, my-, it-, jp-, ca- and mx-regions.json; or some, via
the "only" input) plus Valhalla routing tiles, publishes them on the "maps" release, and rebuilds
regions.json, the catalog the app reads. Runs monthly. License: GPL-3.0. Public transit uses Transitous (online,
non-commercial, open-source apps only, send a User-Agent with contact info). No Google services.
