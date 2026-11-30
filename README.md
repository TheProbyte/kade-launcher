# Kade Launcher

A one-thumb Android home screen in retro 70s colors. Built for a Pixel 10 Pro XL.

- A clock, a dot, and up to 5 **quick apps** in a small arc around the dot: tap to open, hold to swap.
- **Hold the dot and drag.**
- 3–5 rings bloom out (you name them). Slide onto one and its 5–7 slots fly out. Once you're past
  the ring names the ring locks, so you can sweep across to any slot. Slide back onto the dot to cancel.
- **Let go on a slot** to open its app. Empty slots ask which app should live there, then remember it.
- **Let go on a ring** to open its first slot.
- **Hold on a filled slot** for a moment to swap or clear it.
- **Flick straight up** from the dot to search every app.
- **Home info** (top left, all optional): tap the clock for alarms, the date for your calendar,
  the weather for your weather app; a battery pill; what's playing (only while something plays).
- **Swipe down anywhere** for notifications. **Double-tap empty space** to lock.
- **Folders:** any slot can hold a folder; let go on it and tap an app.
- **Swipe up anywhere to search** (or flick up from the dot) — recent apps first, plus settings, math, contacts and web. Hold an app in search to select it, tap more, then Hide.
- **Hold anywhere else on the home screen** for Settings: ring and slot counts, quick apps, ring size,
  move the dot anywhere, themed or full-color icons, clock font, backdrop (film grain or your photo),
  hide the status bar, vibration strength, animation speed, hidden apps, updates.
- Updates itself from this repo's Releases every few hours.
- Haptic ticks as your thumb crosses each ring and slot.

## Install on your phone

1. On your phone, open **Releases** in this repo and tap the newest `KadeLauncher-0.1.N.apk`.
2. Open the download. The first time, Android asks you to allow installs from your browser: allow it.
3. Press Home and pick **Kade Launcher**, or go to Settings → Apps → Default apps → Home app.

New versions install over the old one and keep your rings and slots.
To go back, set Pixel Launcher as the Home app again.

## How it's built

Plain Kotlin and the Android framework (no extra libraries). The arc is one custom-drawn view
with spring animations (`ArcView.kt`). Every push to `main` builds a signed APK with GitHub Actions
and publishes it as a release. The fonts (Fraunces and Outfit, from Google Fonts) are fetched at build time.

`app/app-signing.keystore` is a personal sideload key so updates install over each other.
It is not used for anything else.
