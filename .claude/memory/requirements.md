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

## Keeping up with the Mac app (asked 2026-12-28: "integrate the updates, including the UI and everything")
Last Mac version brought over: 1.4.0 (commit c68afc4). Next time, compare from there. How its parts became Android's (0.2.0):
- Straight ports: Patience (time to think), Addressed (talk nearby), WordRules, Own (its own settings), refusals looked at twice, approval by voice, fewer pictures.
- Hold right ⌘ became holding the pill's microphone, or a volume key anywhere (off at first, because it changes what the key does).
- "Hey buddy" uses the phone's own on-device recogniser, never an online one. It must be recorded once: that proves it works on this phone.
- Hold for 3 s to move the bar became a long press, which is what a phone uses. It moves up and down only.
- Updates only tell and open the download. Installing by itself needs a permission that, together with Accessibility, looks like malware to Play Protect.
- Not brought over: hearing from the tone whether somebody has finished (Smart Turn) and telling voices apart. Both need the raw sound, which Android's
  recogniser keeps to itself, and an engine that isn't confirmed on Android. They belong with phase 3's "only my voice".

## Phases
1. Assistant entry, screen reading, actions, approvals, Stop, basic voice, model connections. Built as 0.1.0 on 2026-12-27. Works on the S23, except holding Home (0.1.1, not heard back).
2. Voice in depth: Hindi and Gujarati mixed with English, checked on the S23.
3. Drawing, pointing, teaching, learned tasks, "only my voice".

## Preferences (carried over from the Mac app)
- Voice is the main way in; typing is second. Minimal, native-looking, production quality.
- Test once per finished phase. Small commits. Never word lists or per-case rules for drawing.
