# Working notes

## Building and checking without a phone
- `./gradlew :core:test` for the logic. `./gradlew :app:testDebugUnitTest` also draws the interface into app/build/looks. Look at those pictures after every
  design change: they showed black text on black, a narrow column and a face without moods that the code didn't.
- The SDK comes from dl.google.com. If Maven Central answers 429, use Google's mirror in a local init script, not in the project.
- An emulator runs without KVM (`ANDROID_I_WANT_MY_TCG=yes`, `-accel off`, `setprop ro.hw_timeout_multiplier 30`, animations off) but is about 20 times
  slower. Use the `default` image: `aosp_atd` never draws. A scripted server that speaks Chat Completions can play the model at http://10.0.2.2.

## Mistakes made, and what to do instead
- Don't stop system services on the emulator to save CPU. Stopping sensors froze Android half an hour later.
- Don't use uiautomator or screenshots by coordinates without first asking where the pill is: it closes by itself after 45 s.
- An error from a Flow's child coroutine cancels the collector and loses text that already arrived. Send errors behind the text (`Runner`, `HttpModelClient`).
- Text outside a Material Surface is black in the dark. `SpaceleapTheme` sets the content colour.
- Animate in the frame loop, not while drawing.
- Killing the emulator while Android runs can damage its data: it then never finishes starting ("Class not found using the boot class loader"). Start with
  `-wipe-data`, and set `ro.hw_timeout_multiplier` again after every start.
- `input keyevent` skips the accessibility key filter, so it proves nothing about Volume down. Write the events to the keyboard's /dev/input device, both in
  one write for a short press. Screenshots take seconds: a pointer that is missing from one may just have gone already.

- Before calling something impossible, look at what the app already does. "Android doesn't share the sound" was told to the user while the wake phrase was doing it.
- Never compare loudness with a fixed level. Ordinary speech reaches a phone at a root mean square of 0.002 to 0.004 (Android's rules, 5.4.2: 90 dB is 2500 of
  32768), and the first gate opened at 0.006. It passed its test because the test fed it 0.05. Test sound with `VoiceGate.level(decibels)`.
- A blank or failed answer from a recogniser is an event the user has to see. Recording never ends or waits without a word on the screen.
- Robolectric asks an AudioRecord's source provider at every read, and its main clock moves only with `idleFor`. `Room` in the tests does both right.
- Voice check: CAM++ zh_en "common advanced" (HF csukuangfj/speaker-embedding-models), without a common voice removed. LibriSpeech test-clean, 29 speakers, separate
  recordings: equal error 0.1% at 2 s, 0.7% at 1 s, 4% at 0.6 s (the Mac's model: 1.3, 3.5, 7.5). LibriSpeech may have been in its training, so expect less in
  a real room. The limits in `SpeakerCheck` were tuned on it.
- Failing to load a native library is an Error, not an Exception. Catch `LinkageError` where one is first used, or the app waits forever or ends.
- `HearingTest` feeds sound into the microphone code (Robolectric's `ShadowAudioRecord`). Better than the emulator, which can't hear and whose lock screen got
  stuck without `-wipe-data`.
- NOT checked on a phone (0.4.0): teaching a voice, "Only listen to me" in a room, and whether the S23's recogniser takes sound from us. If it doesn't, teaching
  says so at the end.
- Never let a window follow something that is animated: Android resizes it a step behind the drawing, and it trembles (the user saw it on the approval, 0.2.0).
  The window keeps one size, touches are limited with `setTouchableRegion`, and only one modifier animates the size. `questionOpensSmoothly` checks it.
- The release build renames classes. Libraries with a native half need a keep rule (`proguard-rules.pro`), and only a release build shows the mistake.
- The natural voice reads "$128" as "$20" and "1,240" as "1,040" (heard with Whisper). `SpokenNumbers` writes amounts out first. Check any new voice that way.
- `android.icu.text.RuleBasedNumberFormat` exists on the phone but isn't public.
- For the emulator build with `-Pemulator`. The APK for phones must be built without it, or it grows by 20 MB.

## Not checked yet
- On the S23: Samsung's keyboard, speed, battery, Hindi and Gujarati speech, longer tasks.
- Which connection the user chose, so whether ChatGPT sign-in works on a phone.
- Everything about speech in 0.2.0: the wake phrase, holding to talk, "Meant for Spaceleap", time to think. The emulator has no recogniser. The rules are tested.
- Which connection the user uses. "Meant for Spaceleap" asks the model once more for each unclear phrase, so its speed matters.
- Taking over by touch, dragging, web pages, the Quick Settings tile, and the message shown over a permission question.

## The user's tests on the S23
- 0.1.0 (2026-12-27): "Open WhatsApp" by voice works. "What does this say?" gives a good answer, so speech and a real model work. Holding Home doesn't.
- 0.1.1: listens for the held Home button itself, and the pill stays above the navigation bar and another app's keyboard. All three seen working on the
  emulator with three buttons (`hw.mainKeys=no`), where Android didn't pass the hold on either. Waiting for the user.

## Seen working on the emulator (0.3.0 release build, 2026-12-31)
Updating from 0.2.0 keeps settings, Accessibility and the assistant role, and shows the setup once. The bar's window keeps one size while the bar grows, and only the
bar takes touches. Holding the shield too briefly does nothing; a full hold allows the waiting step and the next one; its own protections still ask. Pointing at a
row, tic tac toe without the model, the bar staying open for a board. The natural voice loads and plays in the release build.
- NOT seen: drawing over the screen with JavaScriptSandbox. Its process crashes on the emulator before running anything, and Android's own WebView shell dies there
  too. The script runs in Node and the drawing of its shapes is tested. Ask the user for "Draw a giraffe" on the S23.
- NOT seen: strokes in a drawing app, downloading the voices from inside the app, anything with speech (talking over replies, stop, consent in own words).
- In `dumpsys input`, ignore everything after "last ANR": it is history and looks like a leftover window. Type into the bar only once it rests.

## Seen working on the emulator (0.2.0 release build, 2026-12-28)
Updating from 0.1.1 keeps settings, Accessibility and the signature. Carrying the bar up, reopening there, two taps to put it back. "Open your voice settings"
without the model. Changing its own settings, with approval for approving by voice. The golden pointer on the row it taps. Holding Volume down over another app opens
the bar, and short presses do exactly what Android's own do. Looking for updates was not run: nothing is published yet.

## Seen working on the emulator (0.1.0 release build, 2026-12-27)
Assistant gesture to pill (debug build), typed requests, reading Settings and Contacts, scrolling, taps by id and by position, filling and typing in fields, pictures,
approval before a switch, opening an app without the model, recovering from failed steps.
