# Android and Samsung limits

Checked = read in Google's docs or seen running on an Android 14 emulator. Reported = search summaries or forum posts, not confirmed.

## Assistant and microphone
- Default assistant (seen running): needs VoiceInteractionService, a session service AND a recognition service in its XML.
- Holding the role makes our recognition service the phone's default recogniser (seen running). `RecognitionForwarder` passes other apps' requests
  on, and we always name the real recogniser ourselves (`Recognisers`).
- A microphone service can't start from the background, except for the assistant app, a notification, a widget or a visible app (checked).
  Other ways in go through the see-through `TalkActivity` for that reason.
- Force-stopping the app makes Android forget it as the assistant until it is chosen again (seen).
- Samsung, holding Home: did NOT open Spaceleap on the user's S23 with three-button navigation (2026-12-27). Reported: Circle to Search takes it, and
  with that turned off the button may do nothing at all. So `ControlService.isHomeHeld` watches for the button's own long-click event, which doesn't
  depend on Samsung passing it on. Circle to Search still has to be off, or both open.
- Samsung's side button: Settings > Advanced features > Side button > Long press > Digital assistant (reported; one S24 Ultra tester says it is ignored).
  Other ways in: Quick Settings tile, floating accessibility button, app shortcut.

## Volume key
- Android waits half a second for `onKeyEvent`, then acts on the press itself. On an overloaded emulator it then went on repeating the key after it was let go (seen).
  So: only Volume down, never up; a press that arrives late is left alone; and the key-up is never swallowed.
- With nothing playing, the first press only shows the slider. That is Android's own behaviour (compared).
- From Android 17, apps in the background may not change the volume (Google's docs). Check short presses again when the S23 gets it.

## Reading the screen
- Permission questions and similar screens are hidden from us: their window has no root (seen). On purpose. Say so, never use a picture to get round it.
- A screen that is just opening reads as empty at first, and a cold start can take seconds (seen). `LivePhone.read` waits.
- Rows often own an unnamed switch. The row must count as the switch, or a tap changes a setting without asking (seen, was a safety hole).
- Pictures by accessibility: about 3 a second (reported). Protected windows give none (checked). Pictures of one window leave out our pill (seen).

## Installing
- Play Protect blocks the APK when it is opened from a file manager, browser or chat, because it declares an accessibility service. There is no
  "install anyway" (seen on the user's S23, 2026-12-27). Install with `adb install` from a computer instead (reported to work, not yet confirmed).
  Accessibility can't be removed: it is how the app works.
- Pausing Play Protect let the user install it from the phone (confirmed on the S23, 2026-12-27).
- Sideloaded apps: Accessibility first answers "App was denied access" (seen on the S23). Then App info > ⋮ > "Allow restricted settings" unlocks it. That
  menu item appears only after the refusal (reported).
- Advanced Protection blocks sideloading (checked) and on Android 17 accessibility for apps like ours (reported).
- Developer verification goes global in 2027. A free account covers 50 devices (checked).
- AppFunctions of other apps are for system assistants only (checked).
