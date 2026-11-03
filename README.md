# Gym log (Android)

Android shell for https://gianlucagrillo.github.io/gymlog/ — full screen, real vibration, screen kept on
while resting, a rest-end alarm that rings with the screen off, file chooser and saving backups to Downloads.

APK: https://github.com/gianlucagrillo/gymlog-android/releases/latest/download/gymlog.apk

First start: in Chrome open Gym log → Settings → GitHub sync → "Open in the app". The app receives the
connection (gymlog://connect) and loads all the data from the private sync repo.

Every push to `main` builds a signed APK with GitHub Actions and publishes it as the `latest` release.
The page itself is the GitHub Pages site, so app content updates don't need a new APK.