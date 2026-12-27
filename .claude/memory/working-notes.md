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

## Not checked yet
- Anything on the S23 itself: holding Home, Samsung's recogniser and keyboard, real apps, speed, battery.
- Real speech. The emulator has no recogniser.
- ChatGPT sign-in on a phone, and any real model.
- Taking over by touch, dragging, web pages, the Quick Settings tile, and the message shown over a permission question.

## Known and still to do
- The pill covers the bottom of the keyboard while another app is being typed into. It should move above it.

## Seen working on the emulator (0.1.0 release build, 2026-12-27)
Assistant gesture to pill (debug build), typed requests, reading Settings and Contacts, scrolling, taps by id and by position, filling and typing in fields, pictures,
approval before a switch, opening an app without the model, recovering from failed steps.
