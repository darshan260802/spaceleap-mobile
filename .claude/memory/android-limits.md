# Android and Samsung limits

Checked = read in Google's docs or run here. Reported = search summaries or forum posts, not confirmed.

- Default assistant (checked in AOSP parser): needs VoiceInteractionService, a session service AND a recognition service in its XML.
- Holding the role also makes our recognition service the phone's default recogniser (reported by several projects). So `RecognitionForwarder` passes
  other apps' requests on, and we always name the real recogniser ourselves.
- Microphone service can't start from the background, except for a VoiceInteractionService app, a notification, a widget or a visible app (checked).
  Other ways in go through the see-through TalkActivity for that reason.
- Samsung, holding Home: may be taken by Circle to Search. Turn it off in Settings > Display > Navigation bar (reported). One S24 Ultra tester says the
  side key ignores the default assistant on One UI 8. So there are other ways in: Quick Settings tile, accessibility button, app shortcut.
- Screenshots by accessibility: about 3 a second (reported from AOSP). Protected windows give none (checked).
- Sideloaded apps: "Allow restricted settings" must be turned on before Accessibility can be (reported).
- Advanced Protection blocks sideloading (checked) and on Android 17 accessibility for apps like ours (reported).
- AppFunctions of other apps are for system assistants only (checked).
