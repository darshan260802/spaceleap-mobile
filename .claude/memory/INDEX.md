# Spaceleap for Android: memory index
- requirements.md: what the user asked for, decisions, preferences, phases and status
- android-limits.md: what Android and Samsung allow, with evidence; read before touching the assistant, microphone or screenshots
- working-notes.md: building and testing without a phone, mistakes to avoid, what is still unchecked
- Code map: `core` (pure Kotlin, tested: commands, runner, prompt, risk, memory, sketch, providers, voice), `app` (Android: assistant, control, voice, providers, ui)
  - Assistant.kt decides what words and touches mean; ModelAccess.kt connects the model and asks it small questions; MemoryStore.kt keeps memory and shortcuts
  - ui: PillWindow (window, touches) > Pill (looks) > Face/FaceAnimator; Ink/InkArt draw over the screen; OwnPointer; SettingsPages, VoicePages, MemoryPage, SetupScreen
  - voice, hearing: Listener (Android's recogniser alone) or GuardedEar (own microphone, VoiceGuard checks whose voice); WakeRecorder learns the wake phrase and WakeEar waits for it, both by sound (core WakeSound), without a recogniser
  - voice, speaking: Speaker (queue, language) > PhoneVoice or NaturalVoice > Supertonic
- Source of behaviour: the Mac app, repo darshan260802/spaceleap. Its .claude/memory/requirements.md holds findings about models and voice.
