# Shutter: read this first

Its own Android app, com.viepacity.shutter (Kotlin; an AccessibilityService with small overlay windows). Moved here from
the RimNote repo's shutter/ folder on 2026-12-25, history kept. Free and open for anyone to use, however they wish.

- `main` = release: a push publishes the test build. `next` = build check only. Build-check on `next` first.
- End every build update with: https://github.com/ishii-gothi-lead/Shutter/releases/download/shutter-build/Shutter-test.apk
- Build numbers continue past the RimNote-repo builds: versionCode = run number + 200 (past the RimNote-repo and Shutter- builds), so updates install over them.
- Screenshots are its first job, not negotiable. Keep it deceptively simple. No emoji; plain, refined words.
- Overlay windows are small and sit only where needed; never a screen-covering window that taps pass through.
- Works with RimNote (com.viepacity.rimnote) and ViePacity (com.viepacity.app): broadcasts com.viepacity.CAPTURE,
  com.viepacity.shutter.KEYBOARD / VOICE, replies com.viepacity.rimnote.KEYBOARD_SAID.
- Waiting: the Dock (preview "RimNote · R379 Shutter on its Dock", round 3): mode dot in a top corner (orange = pictures
  land in RimNote, blue = ViePacity), app names at the top of the Dock's settings, all settings on the Dock.
- Decisions for the other apps live in the RimNote and ViePacity repos' CLAUDE.md files.
- Go to (owner, 2026-12-25): glides with steady finger strokes that settle (canPerformGestures), never page jumps; the
  place found lights up in the same soft yellow as the number tapped. Pricing talk: 5 days free, then $0.99 once
  (screenshots likely stay free after; owner to confirm), after the LLC.
- Talk next: Find in any app (search words and numbers on the page in front) and user-marked places (highlight an area,
  Shutter remembers it and finds it later).
- Built 2026-12-25 (R415, R419): Remember pages (memory only, per app, forgotten on leaving; Shutter's screen On/Off) and
  smooth movement: one virtual finger at an even speed with a still hold before lifting (no page jumps, no fling, no veil).
  A remembered place = one glide of the known distance; an unseen one = a smooth roll up, looking as it goes.
- Built 2026-12-25 later: movement is a flick the app carries with its own momentum, stopped by a still finger (moved a
  little first, so never a tap) the moment the place is in view. The Dock: drag to either edge, a tinted Dock with a white
  rim rises, Shutter rests (fades) there; tap it docked for all settings beside it (keys, place numbers, remember pages,
  RimNote in pictures). The RimNote / ViePacity picture mode and its corner dot come when pictures can land in each app.
- Settled (owner, 2026-12-25): R379 mode dot top RIGHT; R405 place numbers HIGHLIGHTED (soft yellow); R427 only the
  simplest: Teach your AI (one offer card, one Yes), nothing else of R427. ViePacity mode: Shutter's tap runs ViePacity's
  own capture (broadcast com.viepacity.app.SHOOT), so the picture lands on its board. The Dock tone CALLS ("over here",
  like ViePacity's Dock) as Shutter is carried near the edge, not on settling; round 2 tones: R458 (ticks dockTones2).
