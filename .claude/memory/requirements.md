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
- Same look as the Mac app: black, white and silver, orange for the character and what it draws, gold for "allows everything", and one line for every state.
- The signing key is never committed (the repository is public). Without it an update can't install over an older copy.

## Keeping up with the Mac app (asked 2026-12-28: "integrate the updates, including the UI and everything")
Last Mac version brought over: 1.14.2 (commit 8e67863), except what is listed under 2026-12-31 as not possible. Next time, compare from there.
- Claude Code is skipped (user, 2026-12-28): it is a program for Mac, Windows and Linux (npm lists no Android build), and an Android app can't start
  another app's program. 1.6.0 changes nothing else. How its parts became Android's (0.2.0):
- Straight ports: Patience (time to think), Addressed (talk nearby), WordRules, Own (its own settings), refusals looked at twice, approval by voice, fewer pictures.
- Hold right ⌘ became holding the pill's microphone, or Volume down anywhere (off at first, because it changes what the key does; never Volume up, see android-limits).
- "Hey buddy" uses the phone's own on-device recogniser, never an online one. It must be recorded once: that proves it works on this phone.
- Hold for 3 s to move the bar became a long press, which is what a phone uses. It moves up and down only.
- Updates only tell and open the download. Installing by itself needs a permission that, together with Accessibility, looks like malware to Play Protect.
- The coloured hills of 1.4 were replaced by 1.5's Starlight: light from the character along the bar's own edge. The user chose it on the Mac.
- Not brought over: hearing from the tone whether somebody has finished (Smart Turn) and telling voices apart. Both need the raw sound, which Android's
  recogniser keeps to itself, and an engine that isn't confirmed on Android. They belong with phase 3's "only my voice".

## Asked 2026-12-31: latest Mac version again, "all possible features including hold to allow everything", and a smooth approval
Compared with Mac 1.14.2 (commit 8e67863). "Hold to allow everything" is the shield on the bar (1.8.0): held 1.2 s it allows every step until the bar closes.
- A: one fixed window that never changes size, so the approval buttons no longer jitter. Shield. Orange character (#F2551F) with springs, naps, giggles and a gold moon.
- B: memory by meaning, "Stop" however it is shouted, yes or no in the user's own words, spoken replies that can be talked over, drawing with an app's own brush,
  time limit for thinking, "Last heard", staying awake, setup step by step.
- C: showing where something is, teaching step by step, boards and games, drawing over the screen, shortcuts it found.
- Natural voices: of the Mac's three, Supertonic 3 also runs on a phone (ONNX Runtime, fetched on request, pinned and checked). It has Hindi but no Gujarati, which
  uses the phone's own voice. Phonon and ZONOS are Mac programs.
- Not possible: Claude Code (a computer program). Escape twice became Volume down twice, off at first.
- "Only listen to me" was first left out with a wrong reason, and the user asked for it the same day ("Havent you added recognise me ?"). Built as 0.4.0: our own
  microphone feeds the recogniser (EXTRA_AUDIO_SOURCE, as the wake phrase does) and the voice check. Differs from the Mac: a phrase two people share is judged
  as a whole instead of being cut into pieces.
- The user repeated on the same day: "Latest is 1.14.2 include everything".

## Asked 2026-12-31: recording the wake phrase never made progress and cancelled itself (0.4.1)
Wanted: three examples caught reliably, progress after each, saved and working, a useful error instead of silence, retry, no regressions.
- Cause: the gate was deaf to ordinary speech (see working-notes), and each example also had to be written down by the phone's own recogniser, whose blank answers and
  errors were swallowed. The same two things stood between the user and the phrase afterwards.
- Now: the gate follows the room, and the phrase is learned and recognised by its sound (Google's speech embedding, compared with DTW). Any three examples that agree
  are enough. Phrases recorded before 0.4.1 have to be recorded again.
- Measured on real recordings (Picovoice's benchmark, 387 people): 97% found, one false opening in five hours of talk. The limit is in `WakeProfile`.

## Phases
1. Assistant entry, screen reading, actions, approvals, Stop, basic voice, model connections. Built as 0.1.0 on 2026-12-27. Works on the S23, except holding Home (0.1.1, not heard back).
2. Voice in depth: Hindi and Gujarati mixed with English, checked on the S23.
3. Drawing, pointing, teaching, learned tasks, memory, spoken replies. Built as 0.3.0 on 2026-12-31. "Only listen to me": 0.4.0, same day.

## Preferences (carried over from the Mac app)
- Voice is the main way in; typing is second. Minimal, native-looking, production quality.
- Test once per finished phase. Small commits. Never word lists or per-case rules for drawing.
