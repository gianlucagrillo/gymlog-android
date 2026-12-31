package it.gianlucagrillo.gymlog

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.core.view.WindowCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.io.File
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    // Health Connect permission screen; the answer goes back to the page
    private val healthPerms: ActivityResultLauncher<Set<String>> =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { g ->
            js("window.onHealthPerms && window.onHealthPerms(" + JSONObject.quote(Health.grantedJson(g).toString()) + ")")
        }

    /** Runs a snippet in the page, from any thread. */
    private fun js(code: String) {
        if (!::web.isInitialized) return
        web.post { web.evaluateJavascript(code, null) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        web = WebView(this)
        web.setBackgroundColor(BG)
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        web.isHapticFeedbackEnabled = false
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) { pushTopInset() }
            // links outside the app (APK, GitHub…) open in the browser
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                if (u.host == "gianlucagrillo.github.io" && u.path?.startsWith("/gymlog") == true) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: ActivityNotFoundException) {}
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            // <input type="file">: body photos and "Restore from a file"
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                return try {
                    startActivityForResult(params.createIntent(), REQ_FILE); true
                } catch (_: ActivityNotFoundException) {
                    fileCallback = null; false
                }
            }
        }
        web.addJavascriptInterface(Bridge(this), "GymlogApp")
        // full screen under the camera cutout: tell the page how tall the cutout is
        web.setOnApplyWindowInsetsListener { v, insets ->
            topInsetPx = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout?.safeInsetTop ?: 0 else 0
            pushTopInset()
            v.onApplyWindowInsets(insets)
        }
        setContentView(web)
        // back button: the page closes what's open first; otherwise the app goes to the background
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.onAppBack && window.onAppBack()) ? 'y' : 'n'") { r ->
                    if (r?.contains("y") != true) moveTaskToBack(true)
                }
            }
        })

        if (savedInstanceState != null && intent?.data == null) web.restoreState(savedInstanceState)
        else web.loadUrl(urlFor(intent))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.data != null || intent.action == "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE") web.loadUrl(urlFor(intent))
    }

    /** Where the app opens: always the real version (build 18). The test copy never saves to GitHub, so it is only
     *  for trying things: Settings → Test version opens it, and the next start is back on the real one. */
    private fun home(): String = URL

    /** gymlog://connect#connect=TOKEN&prefs=… hands the GitHub connection from Chrome to the app. */
    private fun urlFor(i: Intent?): String {
        // Health Connect asking why the app wants health data: the page shows the privacy note
        if (i?.action == "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE" || i?.action == "android.intent.action.VIEW_PERMISSION_USAGE") return "${home()}#health-privacy"
        val d = i?.data
        val frag = if (d?.scheme == "gymlog") d.encodedFragment else null
        return if (frag.isNullOrEmpty()) home() else "$URL#$frag"
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        // back in the app: no need for the rest notification any more
        RestAlarm.dismiss(this)
        ReviewAlarm.schedule(this)
        // the day's reminders: the card is on screen now; the next one is set again (after a reboot too)
        DayAlarm.dismiss(this)
        DayAlarm.scheduleNext(this)
        if (::web.isInitialized && web.url != null) web.evaluateJavascript("window.onAppResume && window.onAppResume()", null)
    }

    override fun onPause() {
        super.onPause()
        foreground = false
    }


    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    private fun hideSystemBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    @Volatile private var topInsetPx = 0
    private fun topInsetCss(): Int = (topInsetPx / resources.displayMetrics.density).roundToInt()
    private fun pushTopInset() {
        if (!::web.isInitialized) return
        web.post { web.evaluateJavascript("document.documentElement.style.setProperty('--app-top','${topInsetCss()}px')", null) }
    }

    /** Called by the page as window.GymlogApp. */
    inner class Bridge(private val ctx: Context) {
        private val vib: Vibrator = if (Build.VERSION.SDK_INT >= 31)
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)

        /** Same pattern as navigator.vibrate, as JSON: [ms] or [on, off, on, …]. */
        @JavascriptInterface
        fun vibrate(json: String) {
            val a = try { JSONArray(json) } catch (_: Exception) { return }
            if (a.length() == 0) { vib.cancel(); return }
            if (a.length() == 1) {
                val ms = a.optLong(0).coerceIn(1, 5000)
                // very short taps feel better a bit softer
                vib.vibrate(VibrationEffect.createOneShot(ms, if (ms < 20) 140 else 255))
                return
            }
            val t = LongArray(a.length() + 1) { if (it == 0) 0L else a.optLong(it - 1).coerceIn(0, 5000) }
            vib.vibrate(VibrationEffect.createWaveform(t, -1))
        }

        /** Keeps the screen on while resting (the page can't use the Wake Lock API here). */
        @JavascriptInterface
        fun keepAwake(on: Boolean) {
            runOnUiThread {
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        /** Alarm at the end of the rest: vibrates and notifies even with the screen off or the app in the background. */
        @JavascriptInterface
        fun restAlarm(endAtMs: String, title: String, text: String) {
            val at = endAtMs.toLongOrNull() ?: return
            RestAlarm.schedule(ctx, at, title, text)
        }

        @JavascriptInterface
        fun cancelRest() { RestAlarm.cancel(ctx) }

        /** How the page asks the other apps' music to pause (build 20). */
        private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        private var focus: AudioFocusRequest? = null

        /**
         * While a speech and its song play in the rests: a transient audio focus, so Spotify and the like pause and
         * start again by themselves when it's given back. If another app takes the sound (a call), the page stops.
         */
        @JavascriptInterface
        @Synchronized
        fun audioFocus(on: Boolean): Boolean {
            if (!on) {
                focus?.let { audio.abandonAudioFocusRequest(it) }
                focus = null
                return true
            }
            if (focus != null) return true
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build())
                .setOnAudioFocusChangeListener { c ->
                    if (c == AudioManager.AUDIOFOCUS_LOSS || c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                        js("window.onAudioFocusLost && window.onAudioFocusLost()")
                }
                .build()
            // refused during a call: the page stays quiet
            if (audio.requestAudioFocus(r) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            focus = r
            return true
        }

        /** The day's reminders, JSON [{at, end, title, text}] in epoch ms: replaces the previous list (build 8). */
        @JavascriptInterface
        fun dayAlarms(json: String) { DayAlarm.set(ctx, json) }

        /** Today's water and target from the page, for the home-screen widget (build 10). */
        @JavascriptInterface
        fun water(date: String, litres: String, target: String) {
            WaterStore.fromPage(ctx, date, litres.toDoubleOrNull() ?: 0.0, target.toDoubleOrNull() ?: 0.0)
            WaterWidget.updateAll(ctx)
        }

        /** When to drink today, JSON [[minute, litres], …], for the widget's label and pace bar (build 11). */
        @JavascriptInterface
        fun waterPlan(date: String, json: String) {
            WaterStore.setPlan(ctx, date, json)
            WaterWidget.updateAll(ctx)
        }

        /** What was added on the widget since the page last asked, JSON {date: litres}; then cleared. */
        @JavascriptInterface
        fun takeWater(): String = WaterStore.take(ctx)

        /** The cards marked done by tapping their notification (build 15): [[date, id]], then cleared. */
        @JavascriptInterface
        fun takeDone(): String = DayDone.take(ctx)

        /** The installed build (versionCode), so the page can offer updates. */
        @JavascriptInterface
        fun appVersion(): Int = try {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
        } catch (_: Exception) { 0 }

        /** Health Connect on this phone: "ok", "update" or "none". */
        @JavascriptInterface
        fun healthStatus(): String = Health.status(ctx)

        /** Opens the Health Connect permission screen (or Health Connect in the Play Store when it needs updating). */
        @JavascriptInterface
        fun healthConnect() {
            runOnUiThread {
                when (Health.status(ctx)) {
                    "ok" -> healthPerms.launch(Health.PERMS)
                    "update" -> try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata")))
                    } catch (_: ActivityNotFoundException) {}
                    else -> Toast.makeText(ctx, "Health Connect isn't available on this phone", Toast.LENGTH_LONG).show()
                }
            }
        }

        /** Which data the page may read: answers through window.onHealthPerms. */
        @JavascriptInterface
        fun healthGranted() {
            if (Health.status(ctx) != "ok") { js("window.onHealthPerms && window.onHealthPerms('[]')"); return }
            lifecycleScope.launch {
                val a = try { Health.grantedJson(Health.granted(ctx)) } catch (_: Exception) { JSONArray() }
                js("window.onHealthPerms && window.onHealthPerms(" + JSONObject.quote(a.toString()) + ")")
            }
        }

        /** Steps, weight, body fat and sleep per day from..to (YYYY-MM-DD): answers through window.onHealthData. */
        @JavascriptInterface
        fun healthRead(from: String, to: String) {
            if (Health.status(ctx) != "ok") return
            lifecycleScope.launch {
                val out = try {
                    Health.read(ctx, LocalDate.parse(from), LocalDate.parse(to))
                } catch (e: Exception) {
                    JSONObject().put("error", e.javaClass.simpleName + ": " + (e.message ?: ""))
                }
                js("window.onHealthData && window.onHealthData(" + JSONObject.quote(out.toString()) + ")")
            }
        }

        /** Height of the camera cutout in CSS px (the page keeps its content below it). */
        @JavascriptInterface
        fun topInset(): Int = topInsetCss()

        /** Export backup: saves the file in Downloads. */
        @JavascriptInterface
        fun saveFile(name: String, content: String) {
            val ok = try {
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, "application/json")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw Exception()
                    ctx.contentResolver.openOutputStream(uri)!!.use { it.write(content.toByteArray()) }
                } else {
                    val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw Exception()
                    File(dir, name).writeText(content)
                }
                true
            } catch (_: Exception) { false }
            runOnUiThread {
                Toast.makeText(ctx, if (ok) "Saved in Downloads: $name" else "Could not save the file", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        const val URL = "https://gianlucagrillo.github.io/gymlog/?app=android"
        const val BG = 0xFF0B0605.toInt()
        private const val REQ_FILE = 7
        @Volatile var foreground = false
    }
}
