# Gym log (Android)

Android shell for https://gianlucagrillo.github.io/gymlog/ — full screen, real vibration, screen kept on
while resting, a rest-end alarm that rings with the screen off, file chooser and saving backups to Downloads.

APK: https://github.com/gianlucagrillo/gymlog-android/releases/latest/download/gymlog.apk

First start: in Chrome open Gym log → Settings → GitHub sync → "Open in the app". The app receives the
connection (gymlog://connect) and loads all the data from the private sync repo.

Every push to `main` builds a signed APK with GitHub Actions and publishes it as the `latest` release.
The page itself is the GitHub Pages site, so app content updates don't need a new APK.

Health Connect (build 2026-12): read only — daily steps and sleep (Garmin Connect writes them),
the first weight and body-fat reading of each day (FitDays, Garmin). The page calls
`GymlogApp.healthConnect()` (permission screen), `healthGranted()` and `healthRead(from, to)`;
answers arrive in `window.onHealthPerms` / `window.onHealthData`. Needs Android 14+ (built in) or the
Health Connect app. Builds with AGP 8.10.1, Kotlin 2.1.21, compileSdk 36, Gradle 8.11.1.