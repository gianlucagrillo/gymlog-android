package it.gianlucagrillo.gymlog

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONArray
import java.io.File
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null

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

        if (savedInstanceState != null && intent?.data == null) web.restoreState(savedInstanceState)
        else web.loadUrl(urlFor(intent))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
            return
        }
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.data != null) web.loadUrl(urlFor(intent))
    }

    /** gymlog://connect#connect=TOKEN&prefs=… hands the GitHub connection from Chrome to the app. */
    private fun urlFor(i: Intent?): String {
        val d = i?.data
        val frag = if (d?.scheme == "gymlog") d.encodedFragment else null
        return if (frag.isNullOrEmpty()) URL else "$URL#$frag"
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
        if (::web.isInitialized && web.url != null) web.evaluateJavascript("window.onAppResume && window.onAppResume()", null)
    }

    override fun onPause() {
        super.onPause()
        foreground = false
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(window.onAppBack && window.onAppBack()) ? 'y' : 'n'") { r ->
            if (r?.contains("y") != true) moveTaskToBack(true)
        }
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
