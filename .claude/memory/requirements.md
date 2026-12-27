# Requirements

## From the user (2026-12-27)
- An Android version of Spaceleap: control the phone by speech and AI, matching the Mac app's functions where Android allows.
- Private use: installed by hand for the user and friends. Not for Google Play.
- Test phone: Samsung Galaxy S23 (base).
- It should be the default digital assistant: holding Home opens Spaceleap instead of Google. It reads the screen like Google does, and also acts.

## Decisions
- Native Kotlin and Compose, Android 14 (API 34) or later. Speed and reliable access to system services come first.
- `isAccessibilityTool` stays false. It is for disability tools, and claiming it would be untrue.
- Speech keeps to the phone's recogniser. The Cohere engine is unconfirmed on Android.
- Same look as the Mac app: black, white and silver, with the gold planet as the only colour, and one line for every state.
- The signing key is never committed (the repository is public). Without it an update can't install over an older copy.

## Phases
1. Assistant entry, screen reading, actions, approvals, Stop, basic voice, model connections. Built as 0.1.0 on 2026-12-27; waiting for the user's test on the S23.
2. Voice in depth: Hindi and Gujarati mixed with English, checked on the S23.
3. Drawing, pointing, teaching, learned tasks, "only my voice".

## Preferences (carried over from the Mac app)
- Voice is the main way in; typing is second. Minimal, native-looking, production quality.
- Test once per finished phase. Small commits. Never word lists or per-case rules for drawing.
