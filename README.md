<div align="center">
  <h1>Spaceleap for Android</h1>
  <p><strong>Hold Home, say what you need, and Spaceleap does it in your phone's apps while you watch.</strong></p>
</div>

The Android version of [Spaceleap for Mac](https://github.com/darshan260802/spaceleap). It becomes your phone's digital assistant, reads the
screen, and taps, scrolls and types for you. It asks before it sends, calls, buys or deletes anything.

> [!NOTE]
> Early version. Spaceleap controls your real apps and can make mistakes. Watch it while it works, and say "Stop" or tap the stop button at any time.

## Install

Needs Android 14 or later.

1. Install the APK from a computer with [adb](https://developer.android.com/tools/releases/platform-tools). Opening it on the phone may end in "App blocked to protect
   your device", because Play Protect refuses apps from outside a store that use Accessibility.
   - On the phone: Settings > About phone > Software information, tap **Build number** seven times. Then Developer options > **USB debugging**.
   - Connect the cable, allow the computer on the phone, and run `adb install Spaceleap-0.1.0.apk`.
   - Turn USB debugging off again afterwards.
2. Open Spaceleap and allow the **microphone**.
3. Turn on **Accessibility**: Installed apps > Spaceleap. If it is greyed out, open App info, tap ⋮ and choose **Allow restricted settings**, then try again.
4. Choose Spaceleap as the **digital assistant app**.
5. Connect a **model**: a ChatGPT plan, an OpenAI or Anthropic key, or any compatible service. It must be able to read images. Tap **Test**.

**On Samsung phones**, holding Home may open Circle to Search instead. Turn that off in Settings > Display > Navigation bar. Other ways in: the
Quick Settings tile, the accessibility button, or holding the app's icon and choosing Talk.

## What you can say

| To | Say |
|---|---|
| Open something | "Open WhatsApp" · "Go to YouTube" |
| Search | "Search YouTube for Arz Kiya Hai" |
| Ask about the screen | "What does this say?" · "How much is the total?" |
| Get something done | "Turn on dark mode" · "Message Mom that I'm on my way" |
| Move around | "Scroll down" · "Go back" · "Show my notifications" |

Speak while it works to change course. Touch the screen to take over; it carries on when you pause.

## Privacy and safety

- There is no Spaceleap server. Your request, the text on the screen and sometimes a picture of it go to the model you chose, only while it works on a request.
- Keys and sign-ins are sealed by the phone's secure hardware.
- It never reads or fills in passwords, and it stays out of password managers and authenticators.
- It recognises risky buttons by their **English** names only. In other languages, watch closely.
- Apps that forbid screenshots, such as banking apps, are read as text only.

## Not in this version yet

Drawing on the screen, teaching by pointing, learned tasks, and recognising your voice. See `.claude/memory/requirements.md`.

## Build

Needs the Android SDK and JDK 17 or later.

```sh
./gradlew :core:test            # the logic, without a phone
./gradlew :app:assembleRelease  # app/build/outputs/apk/release/app-release.apk
```

To make updates install over older copies, sign them all with the same key: put `keystore.properties` (storeFile, storePassword, keyAlias,
keyPassword) in the project folder. It is never committed.

## Licence

[MIT](LICENSE). Includes the Figtree font (SIL Open Font License, in `licenses`).
