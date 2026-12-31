# Winter Arc (Android)

The app was called Gym log until build 9 (5 Dec 2026); the package id, the repo and the page address keep
the old name, so it updates in place and keeps its data. Icon: WIN / TER in Anton, cut by the icon's edge
(vector foreground `drawable/ic_launcher_foreground`, ice background, monochrome layer for themed icons).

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
Sleep also gives the bedtime and wake-up time of the main session (`bd`, `wk`) and, from build 7, the
night awakenings inside it: minutes awake (`aw`) and how many times (`wn`).

Weekly review (build 7): every Tuesday at 12:30 a notification says Scout's review is in the app
(`ReviewAlarm`, set again each time the app opens).

Your day (build 8): the page sends `GymlogApp.dayAlarms(json)` with today's and tomorrow's items that take
its Now card (`[{at, end, title, text}]`, epoch ms) whenever they change; `DayAlarm` rings at each one with
a notification (only with the app in the background, gone at `end`). Channel "Your day".

Water widget (build 10): a home-screen widget (4 × 1, resizable) with today's litres, a bar to the target
and −½ / +½ L. The page keeps the log: `GymlogApp.water(date, litres, target)` updates the widget, and when
the page opens it takes the widget's taps with `GymlogApp.takeWater()` (`{date: litres}`, then cleared).

When to drink (build 11): the page also sends `GymlogApp.waterPlan(date, json)`, the day's drinks as
`[[minute, litres], …]`. The widget shows where you should be by now as a darker bar under the real one,
and its label says the next drink ("NEXT ½ L · 15:00"), how far behind you are, "SIPS ONLY NOW" after 21:00
or "DONE FOR TODAY"; it wakes itself at each drink to change the label.

Water in the notifications (build 12): a day item with `water` gets a "+½ L" button that logs it like the
widget and closes the notification. Water-only items (`aim`, the plan's total by then) ring at 07:45, 10:30
and 15:00 only if today's water is still under the aim; their text adds "X of Y L so far".

Colours (build 13): one orange, Nitro #FB5607, for the notifications' accent and the water widget. Build 14 removes the teal: the widget's label and full bar are cream #EADCC8.

Done from the notification (build 15): a reminder whose card is closed by Done (breakfast, lunch, the plan's meals) carries `done` and `day`; tapping it records `[day, id]` (`DayDone`, `DayDoneReceiver`) and closes the notification without opening the app. The page takes them with `GymlogApp.takeDone()` when it opens or comes back.

Build 16: the app opens again on the version that was open last, the real one or the test copy (prefs `app`/`beta`, set in `onPageFinished`), so the widget and the reminders keep talking to the page in use; `gymlog://connect` links still open the real one. The water widget gets some motion: the bar slides to its new length after a tap (`slide`: a full update, then 14 partial updates of the bar over 0.42 s, inside `goAsync`), the buttons ripple when pressed, and the root is `@android:id/background` so that on Android 12+ the widget grows into the app when tapped.

Steps per app (build 17): Health Connect's daily total picks the first app in its priority list minute by minute, so a phone left on the desk can hide the watch's steps. `Health.read` also reads each app's own daily total (`dataOriginFilter`) and gives the day the highest one; `stBy` ({package: steps}) goes to the page, which shows today's split in Settings → Garmin & FitDays.

Build 18: the app always opens the real version again (build 16 reopened the last one, so the test copy, which never saves to GitHub, became the daily app for two days). Settings → Test version still opens the test copy; the next start is back on the real one.

Build 19: the water widget's + and − add and remove a quarter litre, like the app's tile (v77). The notifications' button still logs the planned drink (½ L).

Build 20: `GymlogApp.audioFocus(on)` asks for a transient audio focus while a speech plays during a rest, so Spotify and other players pause and start again by themselves after the set. When another app takes the sound (a call), the page gets `window.onAudioFocusLost()` and stops.
