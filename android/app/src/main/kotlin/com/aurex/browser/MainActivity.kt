package com.aurex.browser

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Icon
import android.graphics.pdf.PdfRenderer
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.util.Rational
import android.view.WindowManager
import androidx.core.view.WindowCompat
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

class MainActivity : FlutterFragmentActivity() {
    companion object {
        private const val REQ_SAVE_FILE = 6101
        private const val REQ_PICK_FILE = 6102
        private const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    }

    private var browserChannel: MethodChannel? = null
    private var initialIncomingUrl: String? = null
    private var initialWebAppMode: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var pendingFileResult: MethodChannel.Result? = null
    private var pendingSaveBytes: ByteArray? = null
    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
        }
        enableHighestRefreshRate()
        initialIncomingUrl = extractViewUrl(intent)
        initialWebAppMode = intent?.getBooleanExtra("aurex_webapp_mode", false) == true
    }

    override fun onResume() {
        super.onResume()
        enableHighestRefreshRate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val url = extractViewUrl(intent)
        val webApp = intent.getBooleanExtra("aurex_webapp_mode", false)
        if (!url.isNullOrBlank()) {
            browserChannel?.invokeMethod(
                "openUrl",
                hashMapOf("url" to url, "webAppMode" to webApp)
            )
        }
    }

    private fun extractViewUrl(intent: Intent?): String? {
        if (intent?.action == Intent.ACTION_VIEW) {
            val d = intent.dataString
            if (!d.isNullOrBlank() && (d.startsWith("http://") || d.startsWith("https://"))) {
                return d
            }
        }
        return null
    }

    private fun enableHighestRefreshRate() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        runCatching {
            val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val currentMode = disp.mode
            val bestMode = disp.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: return
            val lp = window.attributes
            if (lp.preferredDisplayModeId != bestMode.modeId) {
                lp.preferredDisplayModeId = bestMode.modeId
                lp.preferredRefreshRate = bestMode.refreshRate
                window.attributes = lp
            }
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val ch = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "com.aurex.browser/native")
        browserChannel = ch

        ch.setMethodCallHandler { call, result ->
            when (call.method) {
                "getCacheDir" -> result.success(applicationContext.cacheDir.absolutePath)
                "getDownloadsDir" -> {
                    val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                        ?: File(applicationContext.filesDir, "downloads").apply { mkdirs() }
                    if (!dir.exists()) dir.mkdirs()
                    result.success(dir.absolutePath)
                }
                "consumeInitialLaunch" -> {
                    val map = hashMapOf<String, Any?>(
                        "url" to initialIncomingUrl,
                        "webAppMode" to initialWebAppMode
                    )
                    initialIncomingUrl = null
                    initialWebAppMode = false
                    result.success(map)
                }
                "isAurexVaultInstalled" -> {
                    val installed = runCatching {
                        packageManager.getLaunchIntentForPackage("com.aurex.vault") != null
                    }.getOrDefault(false)
                    result.success(installed)
                }
                "openAurexVault" -> {
                    val launched = runCatching {
                        val launch = packageManager.getLaunchIntentForPackage("com.aurex.vault")
                        if (launch != null) {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(launch)
                            true
                        } else false
                    }.getOrDefault(false)
                    result.success(launched)
                }
                "shareText" -> {
                    val args = call.arguments as? Map<*, *>
                    val text = (args?.get("text") as? String)?.trim().orEmpty()
                    val subject = (args?.get("subject") as? String)?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                            if (subject.isNotEmpty()) putExtra(Intent.EXTRA_SUBJECT, subject)
                        }
                        runCatching { startActivity(Intent.createChooser(send, "Share via")) }
                        result.success(true)
                    } else {
                        result.success(false)
                    }
                }
                "ttsSpeak" -> {
                    val args = call.arguments as? Map<*, *>
                    val text = (args?.get("text") as? String)?.trim().orEmpty()
                    val rate = (args?.get("rate") as? Number)?.toFloat()?.coerceIn(0.5f, 2.2f) ?: 1.0f
                    if (text.isEmpty()) {
                        result.success(false)
                        return@setMethodCallHandler
                    }
                    speakWithAndroidTts(text, rate)
                    result.success(true)
                }
                "ttsStop" -> {
                    runCatching { tts?.stop() }
                    result.success(null)
                }
                "getSilentDriveToken" -> {
                    fetchSilentDriveToken { tok ->
                        mainHandler.post { result.success(tok) }
                    }
                }
                "enterPipMode" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val args = call.arguments as? Map<*, *>
                        val w = (args?.get("width") as? Number)?.toInt()?.coerceIn(1, 100) ?: 16
                        val h = (args?.get("height") as? Number)?.toInt()?.coerceIn(1, 100) ?: 9
                        val ok = runCatching {
                            val params = PictureInPictureParams.Builder()
                                .setAspectRatio(Rational(w, h))
                                .build()
                            enterPictureInPictureMode(params)
                        }.getOrDefault(false)
                        result.success(ok)
                    } else {
                        result.success(false)
                    }
                }
                "setBrightness" -> {
                    val v = (call.arguments as? Number)?.toFloat() ?: -1f
                    val lp = window.attributes
                    lp.screenBrightness = if (v < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else v.coerceIn(0.02f, 1.0f)
                    window.attributes = lp
                    result.success(null)
                }
                "getBrightness" -> {
                    val cur = window.attributes.screenBrightness
                    result.success(if (cur < 0f) 0.5 else cur.toDouble())
                }
                "setVolume" -> {
                    val v = (call.arguments as? Number)?.toDouble()?.coerceIn(0.0, 1.0) ?: 0.5
                    runCatching {
                        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val target = (v * max).toInt().coerceIn(0, max)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    }
                    result.success(null)
                }
                "getVolume" -> {
                    val v = runCatching {
                        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        am.getStreamVolume(AudioManager.STREAM_MUSIC).toDouble() / max.toDouble()
                    }.getOrDefault(0.6)
                    result.success(v)
                }
                "pinWebAppShortcut" -> {
                    val args = call.arguments as? Map<*, *>
                    val url = (args?.get("url") as? String)?.trim().orEmpty()
                    val title = (args?.get("title") as? String)?.trim().orEmpty().ifEmpty { "Aurex App" }
                    if (url.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                        result.success(false)
                        return@setMethodCallHandler
                    }
                    val ok = runCatching {
                        val sm = getSystemService(ShortcutManager::class.java)
                        if (sm != null && sm.isRequestPinShortcutSupported) {
                            val launch = Intent(Intent.ACTION_VIEW, Uri.parse(url), this, MainActivity::class.java).apply {
                                putExtra("aurex_webapp_mode", true)
                            }
                            val info = ShortcutInfo.Builder(this, "webapp_${url.hashCode()}")
                                .setShortLabel(title.take(24))
                                .setLongLabel(title.take(48))
                                .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
                                .setIntent(launch)
                                .build()
                            sm.requestPinShortcut(info, null)
                        } else false
                    }.getOrDefault(false)
                    result.success(ok)
                }
                "renderPdfInfo" -> {
                    val bytes = call.arguments as? ByteArray
                    if (bytes == null || bytes.isEmpty()) {
                        result.success(0)
                        return@setMethodCallHandler
                    }
                    ioExecutor.execute {
                        val count = runCatching {
                            val tmp = File(applicationContext.cacheDir, "aurex_active_doc.pdf")
                            tmp.writeBytes(bytes)
                            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                                PdfRenderer(pfd).use { it.pageCount }
                            }
                        }.getOrDefault(0)
                        mainHandler.post { result.success(count) }
                    }
                }
                "renderPdfPage" -> {
                    val pageIdx = (call.arguments as? Number)?.toInt() ?: 0
                    ioExecutor.execute {
                        val png = runCatching {
                            val tmp = File(applicationContext.cacheDir, "aurex_active_doc.pdf")
                            if (!tmp.exists()) return@runCatching null
                            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                                PdfRenderer(pfd).use { renderer ->
                                    if (pageIdx !in 0 until renderer.pageCount) return@runCatching null
                                    renderer.openPage(pageIdx).use { page ->
                                        val scale = 2.0f
                                        val w = (page.width * scale).toInt().coerceIn(320, 1800)
                                        val h = (page.height * scale).toInt().coerceIn(320, 2600)
                                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                        Canvas(bmp).drawColor(Color.WHITE)
                                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        val out = ByteArrayOutputStream()
                                        bmp.compress(Bitmap.CompressFormat.PNG, 92, out)
                                        bmp.recycle()
                                        out.toByteArray()
                                    }
                                }
                            }
                        }.getOrNull()
                        mainHandler.post { result.success(png) }
                    }
                }
                "saveFile" -> {
                    val args = call.arguments as? Map<*, *>
                    val fileName = (args?.get("fileName") as? String)?.takeIf { it.isNotBlank() } ?: "aurex_file.bin"
                    val mime = (args?.get("mime") as? String)?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
                    val bytes = args?.get("bytes") as? ByteArray
                    if (bytes == null) {
                        result.success(false)
                        return@setMethodCallHandler
                    }
                    pendingFileResult?.success(false)
                    pendingFileResult = result
                    pendingSaveBytes = bytes
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = mime
                        putExtra(Intent.EXTRA_TITLE, fileName)
                    }
                    @Suppress("DEPRECATION")
                    runCatching { startActivityForResult(intent, REQ_SAVE_FILE) }
                        .onFailure {
                            pendingFileResult = null
                            pendingSaveBytes = null
                            result.success(false)
                        }
                }
                "pickFile" -> {
                    val mime = (call.arguments as? String)?.takeIf { it.isNotBlank() } ?: "*/*"
                    pendingFileResult?.success(null)
                    pendingFileResult = result
                    pendingSaveBytes = null
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = mime
                    }
                    @Suppress("DEPRECATION")
                    runCatching { startActivityForResult(intent, REQ_PICK_FILE) }
                        .onFailure {
                            pendingFileResult = null
                            result.success(null)
                        }
                }
                else -> result.notImplemented()
            }
        }
    }

    private fun speakWithAndroidTts(text: String, rate: Float) {
        val clipped = if (text.length > 3800) text.substring(0, 3800) else text
        val existing = tts
        if (existing != null && ttsReady) {
            runCatching {
                existing.setSpeechRate(rate)
                existing.speak(clipped, TextToSpeech.QUEUE_FLUSH, null, "aurex_tts")
            }
            return
        }
        runCatching {
            tts?.shutdown()
            tts = TextToSpeech(applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    runCatching {
                        tts?.language = Locale.getDefault()
                        tts?.setSpeechRate(rate)
                        tts?.speak(clipped, TextToSpeech.QUEUE_FLUSH, null, "aurex_tts")
                    }
                }
            }
        }
    }

    private fun fetchSilentDriveToken(callback: (String?) -> Unit) {
        try {
            val req = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
                .build()
            Identity.getAuthorizationClient(applicationContext)
                .authorize(req)
                .addOnSuccessListener { authResult ->
                    if (!authResult.hasResolution() && !authResult.accessToken.isNullOrEmpty()) {
                        callback(authResult.accessToken)
                    } else {
                        callback(null)
                    }
                }
                .addOnFailureListener { callback(null) }
        } catch (_: Exception) {
            callback(null)
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "document"
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_SAVE_FILE) {
            val res = pendingFileResult
            val bytes = pendingSaveBytes
            pendingFileResult = null
            pendingSaveBytes = null
            val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
            if (uri != null && bytes != null) {
                ioExecutor.execute {
                    val ok = runCatching {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(bytes)
                            out.flush()
                            true
                        } ?: false
                    }.getOrDefault(false)
                    mainHandler.post { res?.success(ok) }
                }
            } else {
                res?.success(false)
            }
            return
        }
        if (requestCode == REQ_PICK_FILE) {
            val res = pendingFileResult
            pendingFileResult = null
            val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
            if (uri != null) {
                ioExecutor.execute {
                    val payload = runCatching {
                        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        val name = queryDisplayName(uri)
                        if (bytes != null) hashMapOf<String, Any>("name" to name, "bytes" to bytes) else null
                    }.getOrNull()
                    mainHandler.post { res?.success(payload) }
                }
            } else {
                res?.success(null)
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onDestroy() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ttsReady = false
        pendingFileResult = null
        pendingSaveBytes = null
        browserChannel = null
        ioExecutor.shutdown()
        super.onDestroy()
    }
}
