# Kade Launcher

A one-thumb Android home screen in retro 70s colors. Built for a Pixel 10 Pro XL.

- A clock, and a dot on the right edge. **Hold the dot and drag.**
- Three rings bloom out (you name them on first launch). Slide onto one and its five slots fly out.
- **Let go on a slot** to open its app. Empty slots ask which app should live there, then remember it.
- **Let go on a ring** to open its first slot.
- **Hold on a filled slot** for a moment to swap or clear it.
- **Flick straight up** from the dot to search every app.
- **Hold anywhere else on the home screen** for Settings: rename rings, move the dot
  (left or right edge, any height; the rings tilt to stay on screen), switch between themed
  and full-color icons, check for updates, match the wallpaper.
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
