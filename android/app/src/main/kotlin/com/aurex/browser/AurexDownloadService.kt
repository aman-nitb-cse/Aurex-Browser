package com.aurex.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

class AurexDownloadService : Service() {
    data class DownloadNotifItem(
        val id: String,
        val title: String,
        val detail: String,
        val progress: Int,
        val indeterminate: Boolean,
        val paused: Boolean,
        val thumbUrl: String = ""
    )

    companion object {
        private const val CH_PROGRESS = "aurex_dl_live_v2"
        private const val CH_DONE = "aurex_dl_done"
        private const val GROUP_KEY_DL = "com.aurex.browser.DOWNLOADS_GROUP"
        private const val NOTIF_ID = 4101
        const val ACTION_UPDATE = "com.aurex.browser.DL_UPDATE"
        const val ACTION_STOP = "com.aurex.browser.DL_STOP"
        const val ACTION_PAUSE_ALL = "com.aurex.browser.DL_PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.aurex.browser.DL_RESUME_ALL"
        const val ACTION_CANCEL_ALL = "com.aurex.browser.DL_CANCEL_ALL"
        const val ACTION_PAUSE_ITEM = "com.aurex.browser.DL_PAUSE_ITEM"
        const val ACTION_RESUME_ITEM = "com.aurex.browser.DL_RESUME_ITEM"
        const val ACTION_CANCEL_ITEM = "com.aurex.browser.DL_CANCEL_ITEM"
        const val EXTRA_ITEM_ID = "item_id"
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val INVALID_FILENAME_CHARS_RE = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
        private val WHITESPACE_RE = Regex("\\s+")
        private val FILE_EXT_RE = Regex("\\.[^./]+$")
        private val SAFE_NAME_RE = Regex("[\\\\/:*?\"<>|\\r\\n\\t]+")
        @Volatile var onNotifAction: ((String) -> Unit)? = null
        @Volatile private var serviceRunning: Boolean = false
        @Volatile private var channelsReady: Boolean = false
        private val activeChildNotifIds = java.util.Collections.synchronizedSet(HashSet<Int>())
        @Volatile private var lastItems: List<DownloadNotifItem> = emptyList()

        private fun childNotifId(itemId: String): Int = 4200 + (itemId.hashCode() and 0x1FF)

        private fun actionPendingIntent(app: Context, actionName: String, reqCode: Int, itemId: String? = null): PendingIntent =
            PendingIntent.getService(
                app,
                reqCode,
                Intent(app, AurexDownloadService::class.java).apply {
                    action = actionName
                    if (!itemId.isNullOrEmpty()) putExtra(EXTRA_ITEM_ID, itemId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun cancelAllChildNotifs(app: Context) {
            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val snapshot = synchronized(activeChildNotifIds) {
                val copy = activeChildNotifIds.toList()
                activeChildNotifIds.clear()
                copy
            }
            for (cid in snapshot) {
                runCatching { nm.cancel(cid) }
            }
        }

        private fun buildProgressNotification(
            app: Context,
            title: String,
            detail: String,
            progress: Int,
            indeterminate: Boolean,
            paused: Boolean,
            thumbUrl: String = "",
            thumbBmp: Bitmap? = null,
            itemId: String? = null,
            groupKey: String? = null,
            isGroupSummary: Boolean = false,
            promoteToIsland: Boolean = true
        ): Notification {
            val pct = progress.coerceIn(0, 100)
            val accent = if (paused) 0xFFFF9F0A.toInt() else 0xFF0A84FF.toInt()
            val openApp = PendingIntent.getActivity(app, 4100, Intent(app, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val primaryLabel = when {
                isGroupSummary && paused -> "Resume all"
                isGroupSummary -> "Pause all"
                paused -> "Resume"
                else -> "Pause"
            }
            val secondaryLabel = if (isGroupSummary) "Cancel all" else "Cancel"
            val primaryIcon = if (paused) R.drawable.ic_pip_play else R.drawable.ic_pip_pause
            val reqBase = if (!itemId.isNullOrEmpty()) 6000 + (itemId.hashCode() and 0x3FF) * 4 else 4102
            val primaryPi = if (!itemId.isNullOrEmpty()) {
                actionPendingIntent(app, if (paused) ACTION_RESUME_ITEM else ACTION_PAUSE_ITEM, reqBase + (if (paused) 0 else 1), itemId)
            } else {
                actionPendingIntent(app, if (paused) ACTION_RESUME_ALL else ACTION_PAUSE_ALL, if (paused) 4102 else 4103)
            }
            val cancelPi = if (!itemId.isNullOrEmpty()) {
                actionPendingIntent(app, ACTION_CANCEL_ITEM, reqBase + 2, itemId)
            } else {
                actionPendingIntent(app, ACTION_CANCEL_ALL, 4104)
            }
            val chip = if (paused) "Paused" else if (indeterminate) "DL" else "$pct%"
            val subTextStr = if (paused) (if (pct > 0) "Paused · $pct%" else "Paused") else if (indeterminate) "Downloading" else "$pct%"
            val badge = if (paused) {
                NotifCardHelper.badge(app, "dl_paused", R.drawable.ic_pip_pause, 0xFFFF9F0A.toInt(), 0xFFFF6B00.toInt())
            } else {
                NotifCardHelper.badge(app, "dl_active", R.drawable.ic_notif_download, 0xFF0A84FF.toInt(), 0xFF32ADE6.toInt())
            }
            val realThumb = thumbBmp?.takeIf { !it.isRecycled } ?: NotifCardHelper.peekThumb(thumbUrl)
            val cardThumb = realThumb ?: badge
            val liveLine = if (!indeterminate && !paused && detail.startsWith("$pct% · ")) {
                detail.removePrefix("$pct% · ").ifBlank { detail }
            } else {
                detail
            }

            // Android 16+ Live Updates (Fluid Cloud / Live Alerts / Now Bar / Super Island)
            // Pass only real media thumbnails to largeIcon; omitting generic badges avoids
            // redundant icons and large right-side title truncation on HyperOS & all OEMs.
            NotifIsland.buildAndroid16LiveDownload(
                ctx = app,
                channelId = CH_PROGRESS,
                openIntent = openApp,
                title = title,
                line = liveLine,
                subText = subTextStr,
                chipText = chip,
                thumb = realThumb,
                progress = pct,
                indeterminate = indeterminate,
                ongoing = !paused,
                accent = accent,
                primaryLabel = primaryLabel,
                primaryIcon = primaryIcon,
                primaryPi = primaryPi,
                secondaryLabel = secondaryLabel,
                secondaryIcon = R.drawable.ic_notif_close,
                secondaryPi = cancelPi,
                groupKey = groupKey,
                isGroupSummary = isGroupSummary,
                promoteToIsland = promoteToIsland
            )?.let { return it }

            // Android 7-15 rich custom card + HyperOS Super Island / OEM extras
            val smallView = NotifCardHelper.small(
                ctx = app,
                thumb = cardThumb,
                title = title,
                sub = detail,
                progress = pct,
                indeterminate = indeterminate,
                showBar = true,
                roundIconRes = primaryIcon,
                roundPi = primaryPi
            )
            val bigView = NotifCardHelper.big(
                ctx = app,
                thumb = cardThumb,
                title = title,
                sub = detail,
                progress = pct,
                indeterminate = indeterminate,
                showBar = true,
                primary = NotifCardHelper.PillAction(primaryLabel, primaryPi),
                secondary = NotifCardHelper.PillAction(secondaryLabel, cancelPi)
            )
            val b = NotificationCompat.Builder(app, CH_PROGRESS)
                .setSmallIcon(R.drawable.ic_notif_download)
                .setColor(accent)
                .setContentTitle(title)
                .setContentText(detail)
                .setSubText(subTextStr)
                .setOngoing(!paused)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(if (!paused) NotificationCompat.CATEGORY_PROGRESS else NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(openApp)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(smallView)
                .setCustomBigContentView(bigView)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            if (!groupKey.isNullOrBlank()) {
                b.setGroup(groupKey)
                b.setGroupSummary(isGroupSummary)
                b.setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            }
            if (promoteToIsland) {
                val extras = android.os.Bundle()
                NotifIsland.applyIslandExtras(
                    ctx = app,
                    extras = extras,
                    title = title,
                    subtitle = detail,
                    chipText = chip,
                    progress = pct,
                    indeterminate = indeterminate,
                    ongoing = !paused,
                    accent = accent
                )
                if (!extras.isEmpty) b.addExtras(extras)
            }
            return b.build()
        }

        @Volatile private var startingService: Boolean = false
        @Volatile private var lastNotifyAtMs: Long = 0L
        @Volatile private var lastNotifyPct: Int = -1
        @Volatile private var lastNotifyPaused: Boolean = false
        @Volatile private var lastNotifyIndet: Boolean = false
        @Volatile private var lastNotifyTitle: String = ""

        private fun resetNotifyState() {
            startingService = false
            lastNotifyAtMs = 0L
            lastNotifyPct = -1
            lastNotifyTitle = ""
        }

        private fun postGroupedNotifications(
            app: Context,
            title: String,
            detail: String,
            clamped: Int,
            indeterminate: Boolean,
            paused: Boolean,
            thumbUrl: String,
            items: List<DownloadNotifItem>
        ) {
            ensureChannels(app)
            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (items.size <= 1) {
                cancelAllChildNotifs(app)
                val single = items.firstOrNull()
                val effTitle = single?.title ?: title
                val effDetail = single?.detail ?: detail
                val effProg = (single?.progress ?: clamped).coerceIn(0, 100)
                val effIndet = single?.indeterminate ?: indeterminate
                val effPaused = single?.paused ?: paused
                val effThumb = single?.thumbUrl ?: thumbUrl
                val effItemId = single?.id
                runCatching {
                    nm.notify(
                        NOTIF_ID,
                        buildProgressNotification(
                            app = app,
                            title = effTitle,
                            detail = effDetail,
                            progress = effProg,
                            indeterminate = effIndet,
                            paused = effPaused,
                            thumbUrl = effThumb,
                            itemId = effItemId,
                            groupKey = null,
                            isGroupSummary = false,
                            promoteToIsland = true
                        )
                    )
                }
                if (effThumb.isNotBlank() && NotifCardHelper.peekThumb(effThumb) == null) {
                    NotifCardHelper.loadThumbAsync(app, effThumb) { bmp ->
                        if (serviceRunning && lastItems.size <= 1) {
                            runCatching {
                                nm.notify(
                                    NOTIF_ID,
                                    buildProgressNotification(
                                        app = app,
                                        title = effTitle,
                                        detail = effDetail,
                                        progress = effProg,
                                        indeterminate = effIndet,
                                        paused = effPaused,
                                        thumbUrl = effThumb,
                                        thumbBmp = bmp,
                                        itemId = effItemId,
                                        groupKey = null,
                                        isGroupSummary = false,
                                        promoteToIsland = true
                                    )
                                )
                            }
                        }
                    }
                }
                return
            }

            // 2+ downloads: Group Summary (foreground anchor + Live Island) + individual controllable file cards
            val visibleItems = items.take(6)
            val keepIds = HashSet<Int>(visibleItems.size)
            for (item in visibleItems) {
                val cid = childNotifId(item.id)
                keepIds.add(cid)
                activeChildNotifIds.add(cid)
                val itemProg = item.progress.coerceIn(0, 100)
                runCatching {
                    nm.notify(
                        cid,
                        buildProgressNotification(
                            app = app,
                            title = item.title,
                            detail = item.detail,
                            progress = itemProg,
                            indeterminate = item.indeterminate,
                            paused = item.paused,
                            thumbUrl = item.thumbUrl,
                            itemId = item.id,
                            groupKey = GROUP_KEY_DL,
                            isGroupSummary = false,
                            promoteToIsland = false
                        )
                    )
                }
                if (item.thumbUrl.isNotBlank() && NotifCardHelper.peekThumb(item.thumbUrl) == null) {
                    NotifCardHelper.loadThumbAsync(app, item.thumbUrl) { bmp ->
                        if (serviceRunning && activeChildNotifIds.contains(cid)) {
                            runCatching {
                                nm.notify(
                                    cid,
                                    buildProgressNotification(
                                        app = app,
                                        title = item.title,
                                        detail = item.detail,
                                        progress = itemProg,
                                        indeterminate = item.indeterminate,
                                        paused = item.paused,
                                        thumbUrl = item.thumbUrl,
                                        thumbBmp = bmp,
                                        itemId = item.id,
                                        groupKey = GROUP_KEY_DL,
                                        isGroupSummary = false,
                                        promoteToIsland = false
                                    )
                                )
                            }
                        }
                    }
                }
            }
            val stale = synchronized(activeChildNotifIds) {
                val out = activeChildNotifIds.filter { it !in keepIds }
                activeChildNotifIds.removeAll(out.toSet())
                out
            }
            for (cid in stale) runCatching { nm.cancel(cid) }

            runCatching {
                nm.notify(
                    NOTIF_ID,
                    buildProgressNotification(
                        app = app,
                        title = title,
                        detail = detail,
                        progress = clamped,
                        indeterminate = indeterminate,
                        paused = paused,
                        thumbUrl = thumbUrl,
                        itemId = null,
                        groupKey = GROUP_KEY_DL,
                        isGroupSummary = true,
                        promoteToIsland = true
                    )
                )
            }
        }

        fun updateProgress(
            ctx: Context,
            title: String,
            detail: String,
            progress: Int,
            indeterminate: Boolean,
            paused: Boolean,
            thumbUrl: String = "",
            items: List<DownloadNotifItem> = emptyList()
        ) {
            val app = ctx.applicationContext
            val clamped = progress.coerceIn(0, 100)
            val now = android.os.SystemClock.uptimeMillis()
            val prevCount = lastItems.size
            lastItems = items
            if (serviceRunning) {
                val stateChanged = paused != lastNotifyPaused || indeterminate != lastNotifyIndet || title != lastNotifyTitle || items.size != prevCount
                val due = (now - lastNotifyAtMs) >= 750L || (clamped == 100 && lastNotifyPct != 100)
                if (!stateChanged && !due) return
                lastNotifyAtMs = now
                lastNotifyPct = clamped
                lastNotifyPaused = paused
                lastNotifyIndet = indeterminate
                lastNotifyTitle = title
                postGroupedNotifications(app, title, detail, clamped, indeterminate, paused, thumbUrl, items)
                return
            }
            if (startingService) return
            pendingStop = false
            startingService = true
            lastNotifyAtMs = now
            lastNotifyPct = clamped
            lastNotifyPaused = paused
            lastNotifyIndet = indeterminate
            lastNotifyTitle = title
            val i = Intent(app, AurexDownloadService::class.java).apply {
                action = ACTION_UPDATE
                putExtra("title", title)
                putExtra("detail", detail)
                putExtra("progress", clamped)
                putExtra("indeterminate", indeterminate)
                putExtra("paused", paused)
                putExtra("thumbUrl", thumbUrl)
            }
            runCatching { app.startForegroundService(i) }.onFailure { startingService = false }
        }

        @Volatile private var pendingStop: Boolean = false

        fun stopService(ctx: Context) {
            val app = ctx.applicationContext
            resetNotifyState()
            if (startingService && !serviceRunning) {
                pendingStop = true
                return
            }
            pendingStop = false
            if (serviceRunning) {
                serviceRunning = false
                runCatching { app.stopService(Intent(app, AurexDownloadService::class.java)) }
            }
            lastItems = emptyList()
            cancelAllChildNotifs(app)
            runCatching { (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(NOTIF_ID) }
        }

        fun showCompleted(ctx: Context, id: Int, fileName: String, filePath: String, mime: String, sizeLabel: String, thumbUrl: String = "") {
            val app = ctx.applicationContext; ensureChannels(app)
            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val reqBase = 5000 + (id and 0x3FF) * 2
            val openUri: android.net.Uri? = if (filePath.startsWith("content://", ignoreCase = true)) {
                android.net.Uri.parse(filePath)
            } else {
                val file = File(filePath)
                if (file.exists()) runCatching { FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file) }.getOrNull() else null
            }
            val effMime = mime.ifBlank { "*/*" }
            val openPi = if (openUri != null) {
                runCatching {
                    val oi = Intent(Intent.ACTION_VIEW).apply { setDataAndType(openUri, effMime); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK) }
                    PendingIntent.getActivity(app, reqBase, oi, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }.getOrNull()
            } else null
            val sharePi = if (openUri != null) {
                runCatching {
                    val si = Intent(Intent.ACTION_SEND).apply {
                        type = effMime
                        putExtra(Intent.EXTRA_STREAM, openUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(si, "Share $fileName").apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    PendingIntent.getActivity(app, reqBase + 1, chooser, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                }.getOrNull()
            } else null
            val sub = if (sizeLabel.isNotBlank()) "Saved · $sizeLabel" else "Download complete"
            val badge = NotifCardHelper.badge(app, "dl_done", R.drawable.ic_notif_check, 0xFF34C759.toInt(), 0xFF28A745.toInt())
            val thumbKey = thumbUrl.ifBlank { filePath }
            val notifId = 5000 + (id and 0x7FF)
            fun buildDoneNotif(thumb: Bitmap): Notification {
                val smallView = NotifCardHelper.small(
                    ctx = app,
                    thumb = thumb,
                    title = fileName,
                    sub = sub,
                    progress = 100,
                    indeterminate = false,
                    showBar = false,
                    roundIconRes = R.drawable.ic_notif_share,
                    roundPi = sharePi
                )
                val bigView = NotifCardHelper.big(
                    ctx = app,
                    thumb = thumb,
                    title = fileName,
                    sub = sub,
                    progress = 100,
                    indeterminate = false,
                    showBar = false,
                    primary = openPi?.let { NotifCardHelper.PillAction("Open", it) },
                    secondary = sharePi?.let { NotifCardHelper.PillAction("Share", it) }
                )
                return NotificationCompat.Builder(app, CH_DONE)
                    .setSmallIcon(R.drawable.ic_notif_check)
                    .setColor(0xFF34C759.toInt())
                    .setContentTitle(fileName)
                    .setContentText(sub)
                    .setAutoCancel(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                    .setCustomContentView(smallView)
                    .setCustomBigContentView(bigView)
                    .apply { if (openPi != null) setContentIntent(openPi) }
                    .build()
            }
            val initialThumb = NotifCardHelper.peekThumb(thumbKey) ?: badge
            runCatching { nm.notify(notifId, buildDoneNotif(initialThumb)) }
            if (NotifCardHelper.peekThumb(thumbKey) == null && (thumbUrl.isNotBlank() || effMime.startsWith("video/", ignoreCase = true))) {
                NotifCardHelper.loadThumbAsync(app, thumbUrl, filePath) { bmp ->
                    runCatching { nm.notify(notifId, buildDoneNotif(bmp)) }
                }
            }
        }

        private fun ensureChannels(ctx: Context) {
            if (channelsReady) return
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            // IMPORTANCE_DEFAULT (silent, no vibration) is required for Android 16 Live Updates &
            // OEM Dynamic Islands (Fluid Cloud / Live Alerts / Super Island / Now Bar) to promote.
            if (nm.getNotificationChannel(CH_PROGRESS) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_PROGRESS, "Live downloads", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        setShowBadge(false)
                        setSound(null, null)
                        enableVibration(false)
                        enableLights(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }
            if (nm.getNotificationChannel(CH_DONE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH_DONE, "Completed downloads", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }
            channelsReady = true
        }

        fun computeFileSha256(path: String): String? {
            val f = File(path); if (!f.isFile) return null
            AurexRustCore.dlFileSha256(f.absolutePath)?.let { if (it.length == 64) return it }
            return runCatching {
                val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(128 * 1024)
                f.inputStream().use { inp -> while (true) { val n = inp.read(buf); if (n <= 0) break; md.update(buf, 0, n) } }
                val d = md.digest(); val chars = CharArray(d.size * 2)
                for (i in d.indices) { val v = d[i].toInt() and 0xFF; chars[i * 2] = HEX_CHARS[v ushr 4]; chars[i * 2 + 1] = HEX_CHARS[v and 0x0F] }
                String(chars)
            }.getOrNull()
        }

        private fun copyFileZeroCopy(src: File, out: OutputStream): Long {
            if (out is FileOutputStream) {
                FileInputStream(src).channel.use { srcCh ->
                    val dstCh = out.channel
                    val total = srcCh.size()
                    var pos = 0L
                    while (pos < total) {
                        val n = srcCh.transferTo(pos, (total - pos).coerceAtMost(8L * 1024L * 1024L), dstCh)
                        if (n <= 0L) break
                        pos += n
                    }
                    return pos
                }
            }
            return src.inputStream().use { inp -> inp.copyTo(out, 512 * 1024) }
        }

        private fun finalizeTempFile(tmp: File, dst: File): Boolean {
            dst.parentFile?.mkdirs()
            if (dst.exists()) runCatching { dst.delete() }
            if (tmp.renameTo(dst)) return true
            val copied = runCatching {
                dst.outputStream().use { out -> copyFileZeroCopy(tmp, out); out.flush() }
                dst.isFile && dst.length() > 0L
            }.getOrDefault(false)
            runCatching { tmp.delete() }
            return copied
        }

        private fun safeBufCapacity(fmt: MediaFormat?, minBytes: Int, maxBytes: Int): Int {
            val hint = if (fmt != null && fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                runCatching { fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(minBytes)
            } else minBytes
            return hint.coerceIn(minBytes, maxBytes)
        }

        fun remuxToMp4(srcPath: String, outPath: String): Boolean {
            val src = File(srcPath); val out = File(outPath); val tmp = File("$outPath.mux.tmp")
            if (!src.isFile || src.length() < 1024L) return false
            val ex = MediaExtractor(); var muxer: MediaMuxer? = null; var started = false; var ok = false; var samples = 0
            try {
                if (tmp.exists()) tmp.delete()
                tmp.parentFile?.mkdirs()
                ex.setDataSource(src.absolutePath)
                var vIdx = -1; var aIdx = -1
                var vFmt: MediaFormat? = null
                for (i in 0 until ex.trackCount) {
                    val fmt = ex.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (vIdx < 0 && mime.startsWith("video/")) { vIdx = i; vFmt = fmt }
                    if (aIdx < 0 && mime.startsWith("audio/")) aIdx = i
                }
                if (vIdx < 0 && aIdx < 0) return false
                muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                if (vFmt != null && vFmt.containsKey(MediaFormat.KEY_ROTATION)) {
                    runCatching { muxer.setOrientationHint(vFmt.getInteger(MediaFormat.KEY_ROTATION)) }
                }
                val dstV = if (vIdx >= 0) {
                    runCatching {
                        ex.selectTrack(vIdx)
                        muxer.addTrack(ex.getTrackFormat(vIdx))
                    }.getOrDefault(-1)
                } else -1
                val dstA = if (aIdx >= 0) {
                    runCatching {
                        ex.selectTrack(aIdx)
                        muxer.addTrack(ex.getTrackFormat(aIdx))
                    }.getOrDefault(-1)
                } else -1
                if (dstV < 0 && dstA < 0) return false
                muxer.start(); started = true
                val buf = ByteBuffer.allocateDirect(safeBufCapacity(vFmt, 2 * 1024 * 1024, 8 * 1024 * 1024))
                val info = MediaCodec.BufferInfo()
                // Primitive arrays eliminate ~4-5M boxed HashMap allocations on 60fps movies
                val lastOutTs = longArrayOf(-1L, -1L)
                val lastRawTs = longArrayOf(-1L, -1L)
                val trackShift = longArrayOf(0L, 0L)
                val trackBase = longArrayOf(-1L, -1L)
                val avgStep = longArrayOf(33_333L, 23_220L)
                while (true) {
                    val sampleTrack = ex.sampleTrackIndex; if (sampleTrack < 0) break
                    val slot: Int
                    val dstTrack: Int
                    if (sampleTrack == vIdx && dstV >= 0) {
                        slot = 0; dstTrack = dstV
                    } else if (sampleTrack == aIdx && dstA >= 0) {
                        slot = 1; dstTrack = dstA
                    } else {
                        ex.advance(); continue
                    }
                    buf.clear(); val sz = ex.readSampleData(buf, 0); if (sz < 0) break
                    if (sz == 0) { ex.advance(); continue }
                    val rawTs = ex.sampleTime
                    if (trackBase[slot] < 0L && rawTs >= 0L) trackBase[slot] = rawTs
                    val base = trackBase[slot]
                    val prevOut = lastOutTs[slot]
                    val prevRaw = lastRawTs[slot]
                    var shift = trackShift[slot]
                    val step = avgStep[slot]
                    if (rawTs >= 0L && prevRaw >= 0L && base >= 0L) {
                        val rawDelta = rawTs - prevRaw
                        if (rawDelta < -1_000_000L || rawDelta > 5_000_000L) {
                            shift = (prevOut + step) - (rawTs - base)
                            trackShift[slot] = shift
                        } else if (rawDelta in 1_000L..120_000L) {
                            avgStep[slot] = rawDelta
                        }
                    }
                    var ts = if (rawTs >= 0L && base >= 0L) (rawTs - base + shift).coerceAtLeast(0L) else (prevOut + step).coerceAtLeast(0L)
                    if (ts <= prevOut) ts = prevOut + 1L
                    if (rawTs >= 0L) lastRawTs[slot] = rawTs
                    lastOutTs[slot] = ts
                    val flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, sz, ts, flags)
                    buf.position(0)
                    muxer.writeSampleData(dstTrack, buf, info); samples++; ex.advance()
                }
                ok = samples > 0
            } catch (_: Throwable) { ok = false } finally {
                muxer?.let { m -> runCatching { if (started && samples > 0) m.stop() }; runCatching { m.release() } }
                runCatching { ex.release() }
            }
            if (ok && tmp.exists() && tmp.length() > 1024L && finalizeTempFile(tmp, out)) return true
            runCatching { tmp.delete() }; return false
        }

        fun extractAudioToM4a(srcPath: String, outPath: String): Boolean {
            val src = File(srcPath); val out = File(outPath); val tmp = File("$outPath.mux.tmp")
            if (!src.isFile || src.length() < 1024L) return false
            val ex = MediaExtractor(); var muxer: MediaMuxer? = null; var started = false; var ok = false; var samples = 0
            try {
                if (tmp.exists()) tmp.delete()
                tmp.parentFile?.mkdirs()
                ex.setDataSource(src.absolutePath)
                var aIdx = -1; var aFmt: MediaFormat? = null
                for (i in 0 until ex.trackCount) {
                    val fmt = ex.getTrackFormat(i)
                    if (fmt.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) { aIdx = i; aFmt = fmt; break }
                }
                if (aIdx < 0 || aFmt == null) return false
                ex.selectTrack(aIdx)
                muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val outTrack = muxer.addTrack(aFmt); muxer.start(); started = true
                val buf = ByteBuffer.allocateDirect(safeBufCapacity(aFmt, 512 * 1024, 2 * 1024 * 1024))
                val info = MediaCodec.BufferInfo()
                var baseTs = -1L; var lastOut = -1L; var lastRaw = -1L; var shift = 0L; var step = 23_220L
                while (true) {
                    buf.clear(); val sz = ex.readSampleData(buf, 0); if (sz < 0) break
                    if (sz == 0) { ex.advance(); continue }
                    val rawTs = ex.sampleTime
                    if (baseTs < 0L && rawTs >= 0L) baseTs = rawTs
                    if (rawTs >= 0L && lastRaw >= 0L) {
                        val rawDelta = rawTs - lastRaw
                        if (rawDelta < -1_000_000L || rawDelta > 5_000_000L) {
                            shift = (lastOut + step) - (rawTs - baseTs)
                        } else if (rawDelta in 1_000L..120_000L) {
                            step = rawDelta
                        }
                    }
                    var ts = if (rawTs >= 0L && baseTs >= 0L) (rawTs - baseTs + shift).coerceAtLeast(0L) else (lastOut + step).coerceAtLeast(0L)
                    if (ts <= lastOut) ts = lastOut + 1L
                    if (rawTs >= 0L) lastRaw = rawTs
                    lastOut = ts
                    info.set(0, sz, ts, ex.sampleFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    buf.position(0)
                    muxer.writeSampleData(outTrack, buf, info); samples++; ex.advance()
                }
                ok = samples > 0
            } catch (_: Throwable) { ok = false } finally {
                muxer?.let { m -> runCatching { if (started && samples > 0) m.stop() }; runCatching { m.release() } }
                runCatching { ex.release() }
            }
            if (ok && tmp.exists() && tmp.length() > 1024L && finalizeTempFile(tmp, out)) return true
            runCatching { tmp.delete() }; return false
        }

        private fun runDualMuxToMuxer(
            vEx: MediaExtractor,
            aEx: MediaExtractor,
            vFmt: MediaFormat,
            aFmt: MediaFormat,
            muxer: MediaMuxer,
            outputFormat: Int
        ): Boolean {
            var started = false
            var ok = false
            var vSamples = 0
            var aSamples = 0
            try {
                if (outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 && vFmt.containsKey(MediaFormat.KEY_ROTATION)) {
                    runCatching { muxer.setOrientationHint(vFmt.getInteger(MediaFormat.KEY_ROTATION)) }
                }
                val dstV = muxer.addTrack(vFmt)
                val dstA = muxer.addTrack(aFmt)
                muxer.start()
                started = true

                val vBuf = ByteBuffer.allocateDirect(safeBufCapacity(vFmt, 2 * 1024 * 1024, 8 * 1024 * 1024))
                val aBuf = ByteBuffer.allocateDirect(safeBufCapacity(aFmt, 512 * 1024, 2 * 1024 * 1024))
                val info = MediaCodec.BufferInfo()

                var vSize = vEx.readSampleData(vBuf, 0)
                var vRawTs = if (vSize >= 0) vEx.sampleTime else -1L
                var vFlags = if (vSize >= 0) vEx.sampleFlags else 0
                var aSize = aEx.readSampleData(aBuf, 0)
                var aRawTs = if (aSize >= 0) aEx.sampleTime else -1L
                var aFlags = if (aSize >= 0) aEx.sampleFlags else 0

                val sharedBase = when {
                    vRawTs >= 0L && aRawTs >= 0L -> minOf(vRawTs, aRawTs)
                    vRawTs >= 0L -> vRawTs
                    aRawTs >= 0L -> aRawTs
                    else -> 0L
                }
                var vShift = 0L
                var aShift = 0L
                var vPrevRaw = -1L
                var aPrevRaw = -1L
                var vStep = 33_333L
                var aStep = 23_220L
                var vLast = -1L
                var aLast = -1L

                while (vSize >= 0 || aSize >= 0) {
                    val vNorm = if (vSize >= 0) {
                        if (vRawTs >= 0L) (vRawTs - sharedBase + vShift).coerceAtLeast(0L) else (vLast + vStep).coerceAtLeast(0L)
                    } else Long.MAX_VALUE
                    val aNorm = if (aSize >= 0) {
                        if (aRawTs >= 0L) (aRawTs - sharedBase + aShift).coerceAtLeast(0L) else (aLast + aStep).coerceAtLeast(0L)
                    } else Long.MAX_VALUE
                    if (vSize >= 0 && vNorm <= aNorm) {
                        if (vSize > 0) {
                            if (vRawTs >= 0L && vPrevRaw >= 0L) {
                                val delta = vRawTs - vPrevRaw
                                if (delta < -1_000_000L || delta > 5_000_000L) {
                                    vShift = (vLast + vStep) - (vRawTs - sharedBase)
                                } else if (delta in 1_000L..120_000L) {
                                    vStep = delta
                                }
                            }
                            var ts = if (vRawTs >= 0L) (vRawTs - sharedBase + vShift).coerceAtLeast(0L) else (vLast + vStep).coerceAtLeast(0L)
                            if (ts <= vLast) ts = vLast + 1L
                            if (vRawTs >= 0L) vPrevRaw = vRawTs
                            vLast = ts
                            info.set(0, vSize, ts, vFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                            vBuf.position(0)
                            muxer.writeSampleData(dstV, vBuf, info)
                            vSamples++
                        }
                        vEx.advance()
                        vBuf.clear()
                        vSize = vEx.readSampleData(vBuf, 0)
                        vRawTs = if (vSize >= 0) vEx.sampleTime else -1L
                        vFlags = if (vSize >= 0) vEx.sampleFlags else 0
                    } else if (aSize >= 0) {
                        if (aSize > 0) {
                            if (aRawTs >= 0L && aPrevRaw >= 0L) {
                                val delta = aRawTs - aPrevRaw
                                if (delta < -1_000_000L || delta > 5_000_000L) {
                                    aShift = (aLast + aStep) - (aRawTs - sharedBase)
                                } else if (delta in 1_000L..120_000L) {
                                    aStep = delta
                                }
                            }
                            var ts = if (aRawTs >= 0L) (aRawTs - sharedBase + aShift).coerceAtLeast(0L) else (aLast + aStep).coerceAtLeast(0L)
                            if (ts <= aLast) ts = aLast + 1L
                            if (aRawTs >= 0L) aPrevRaw = aRawTs
                            aLast = ts
                            info.set(0, aSize, ts, aFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                            aBuf.position(0)
                            muxer.writeSampleData(dstA, aBuf, info)
                            aSamples++
                        }
                        aEx.advance()
                        aBuf.clear()
                        aSize = aEx.readSampleData(aBuf, 0)
                        aRawTs = if (aSize >= 0) aEx.sampleTime else -1L
                        aFlags = if (aSize >= 0) aEx.sampleFlags else 0
                    }
                }
                ok = vSamples > 0 && aSamples > 0
            } catch (_: Throwable) {
                ok = false
            } finally {
                runCatching { if (started && (vSamples > 0 || aSamples > 0)) muxer.stop() }
                runCatching { muxer.release() }
            }
            return ok
        }

        private fun runDualMuxWithExtractors(
            vEx: MediaExtractor,
            aEx: MediaExtractor,
            vFmt: MediaFormat,
            aFmt: MediaFormat,
            tmpOut: File,
            outputFormat: Int
        ): Boolean {
            if (tmpOut.exists()) tmpOut.delete()
            tmpOut.parentFile?.mkdirs()
            val muxer = runCatching { MediaMuxer(tmpOut.absolutePath, outputFormat) }.getOrNull() ?: return false
            val ok = runDualMuxToMuxer(vEx, aEx, vFmt, aFmt, muxer, outputFormat)
            if (!ok) runCatching { tmpOut.delete() }
            return ok && tmpOut.exists() && tmpOut.length() > 1024L
        }

        private fun createPendingDownloadEntry(
            ctx: Context,
            displayName: String,
            ext: String,
            mime: String
        ): Pair<android.net.Uri, String>? {
            val rawName = displayName.trim()
                .replace(INVALID_FILENAME_CHARS_RE, " ")
                .replace(WHITESPACE_RE, " ")
                .trimStart('.', ' ')
                .trim()
                .ifBlank { "aurex_${System.currentTimeMillis()}" }
            val dot = rawName.lastIndexOf('.')
            val rawBase = (if (dot > 0) rawName.substring(0, dot) else rawName).take(140).trim().ifBlank { "aurex_video" }
            val ts = System.currentTimeMillis() % 100000
            val candidates = listOf(
                "$rawBase.$ext",
                "$rawBase (1).$ext",
                "$rawBase (2).$ext",
                "${rawBase}_$ts.$ext"
            )
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/Aurex"
            val cr = ctx.contentResolver
            for (cand in candidates) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, cand)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = runCatching { cr.insert(collection, values) }.getOrNull()
                if (uri != null) return uri to cand
            }
            return null
        }

        private fun runDualMuxDirectToMediaStore(
            ctx: Context,
            vEx: MediaExtractor,
            aEx: MediaExtractor,
            vFmt: MediaFormat,
            aFmt: MediaFormat,
            displayName: String,
            outputFormat: Int,
            fallbackBytes: Long
        ): Triple<android.net.Uri, String, Long>? {
            val isWebm = outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            val ext = if (isWebm) "webm" else "mp4"
            val mime = if (isWebm) "video/webm" else "video/mp4"
            val (uri, chosenName) = createPendingDownloadEntry(ctx, displayName, ext, mime) ?: return null
            val cr = ctx.contentResolver
            var ok = false
            var outBytes = 0L
            try {
                val pfd = runCatching { cr.openFileDescriptor(uri, "rw") }.getOrNull()
                    ?: runCatching { cr.openFileDescriptor(uri, "w") }.getOrNull()
                    ?: throw IllegalStateException("Null ParcelFileDescriptor")
                pfd.use { d ->
                    val muxer = MediaMuxer(d.fileDescriptor, outputFormat)
                    ok = runDualMuxToMuxer(vEx, aEx, vFmt, aFmt, muxer, outputFormat)
                    if (ok) {
                        outBytes = runCatching { d.statSize }.getOrDefault(0L)
                    }
                }
                if (ok) {
                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    cr.update(uri, done, null, null)
                    if (outBytes <= 0L) {
                        outBytes = runCatching {
                            cr.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
                                if (c.moveToFirst()) c.getLong(0) else 0L
                            } ?: 0L
                        }.getOrDefault(0L)
                    }
                    if (outBytes <= 0L) outBytes = fallbackBytes
                    return Triple(uri, chosenName, outBytes)
                }
            } catch (_: Throwable) {
                ok = false
            }
            runCatching { cr.delete(uri, null, null) }
            return null
        }

        private fun exportMuxedTempToMediaStore(
            ctx: Context,
            tmp: File,
            displayName: String,
            outputFormat: Int
        ): Triple<android.net.Uri, String, Long>? {
            if (!tmp.isFile || tmp.length() <= 1024L) return null
            val isWebm = outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            val ext = if (isWebm) "webm" else "mp4"
            val mime = if (isWebm) "video/webm" else "video/mp4"
            val (uri, chosenName) = createPendingDownloadEntry(ctx, displayName, ext, mime) ?: return null
            val cr = ctx.contentResolver
            try {
                var copied = 0L
                val pfd = runCatching { cr.openFileDescriptor(uri, "w") }.getOrNull()
                if (pfd != null) {
                    pfd.use { d ->
                        FileOutputStream(d.fileDescriptor).use { out ->
                            copied = copyFileZeroCopy(tmp, out)
                            out.flush()
                        }
                    }
                } else {
                    cr.openOutputStream(uri)?.use { out ->
                        copied = copyFileZeroCopy(tmp, out)
                        out.flush()
                    } ?: throw IllegalStateException("Null output stream")
                }
                if (copied <= 0L) throw IllegalStateException("Empty write")
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                cr.update(uri, done, null, null)
                return Triple(uri, chosenName, copied)
            } catch (_: Throwable) {
                runCatching { cr.delete(uri, null, null) }
                return null
            }
        }

        private fun chooseMuxOrder(vMime: String, aMime: String, outPath: String): Pair<Int, Int> {
            val isWebmVideo = vMime.contains("vp8") || vMime.contains("vp9")
            val isAv1Video = vMime.contains("av01") || vMime.contains("av1")
            val isWebmAudio = aMime.contains("opus") || aMime.contains("vorbis")
            val isMp4Video = vMime.contains("avc") || vMime.contains("hevc")
            val isMp4Audio = aMime.contains("mp4a") || aMime.contains("aac")
            val preferWebm = when {
                isWebmVideo && isWebmAudio -> true
                isAv1Video && isWebmAudio -> true
                isAv1Video && isMp4Audio -> false
                isMp4Video && isMp4Audio -> false
                isWebmVideo -> true
                isWebmAudio && !isMp4Video -> true
                else -> outPath.endsWith(".webm", ignoreCase = true)
            }
            return if (preferWebm) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            }
        }

        fun muxVideoAndAudio(
            videoPath: String,
            audioPath: String,
            outPath: String,
            ctx: Context? = null,
            displayName: String = ""
        ): Map<String, Any> {
            val vSrc = File(videoPath)
            val aSrc = File(audioPath)
            if (!vSrc.isFile || vSrc.length() < 512L || !aSrc.isFile || aSrc.length() < 512L) {
                return mapOf("ok" to false, "error" to "Missing video or audio track file")
            }
            val tmp = File("$outPath.mux.tmp")
            val vEx = MediaExtractor()
            val aEx = MediaExtractor()
            var usedFmt = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            var ok = false
            var directResult: Triple<android.net.Uri, String, Long>? = null
            try {
                // Single-pass MediaExtractor open (avoids double-parsing moov/cues headers on large files)
                vEx.setDataSource(vSrc.absolutePath)
                aEx.setDataSource(aSrc.absolutePath)
                var vIdx = -1
                var vFmt: MediaFormat? = null
                var vMime = ""
                for (i in 0 until vEx.trackCount) {
                    val fmt = vEx.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                    if (mime.startsWith("video/")) {
                        vIdx = i; vFmt = fmt; vMime = mime; break
                    }
                }
                var aIdx = -1
                var aFmt: MediaFormat? = null
                var aMime = ""
                for (i in 0 until aEx.trackCount) {
                    val fmt = aEx.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                    if (mime.startsWith("audio/")) {
                        aIdx = i; aFmt = fmt; aMime = mime; break
                    }
                }
                if (vIdx < 0 || aIdx < 0 || vFmt == null || aFmt == null) {
                    return mapOf("ok" to false, "error" to "Missing video or audio track in media file")
                }
                vEx.selectTrack(vIdx)
                aEx.selectTrack(aIdx)

                val (firstFmt, secondFmt) = chooseMuxOrder(vMime, aMime, outPath)
                val estOutBytes = vSrc.length() + aSrc.length()
                val effDisplayName = displayName.trim().ifBlank { File(outPath).name }
                val hasLocalTmpSpace = (tmp.parentFile?.usableSpace ?: 0L) > estOutBytes + 32L * 1024L * 1024L

                // Fast path: mux to local ext4/f2fs temp file first (~0.5-1s), then stream to
                // MediaStore in 8 MB FileChannel.transferTo chunks (~0.3s) and delete tmp immediately.
                // Avoids Android 11+ FUSE per-frame write() overhead that stalls MediaMuxer for 10-15s+.
                if (hasLocalTmpSpace) {
                    usedFmt = firstFmt
                    ok = runDualMuxWithExtractors(vEx, aEx, vFmt, aFmt, tmp, firstFmt)
                    if (!ok) {
                        runCatching { tmp.delete() }
                        runCatching { vEx.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                        runCatching { aEx.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                        usedFmt = secondFmt
                        ok = runDualMuxWithExtractors(vEx, aEx, vFmt, aFmt, tmp, secondFmt)
                    }
                    if (ok && ctx != null && Build.VERSION.SDK_INT >= 29) {
                        directResult = exportMuxedTempToMediaStore(ctx, tmp, effDisplayName, usedFmt)
                        if (directResult != null) {
                            runCatching { tmp.delete() }
                        }
                    }
                } else if (ctx != null && Build.VERSION.SDK_INT >= 29) {
                    // Low-storage fallback: mux directly to MediaStore FD with zero extra local temp space.
                    usedFmt = firstFmt
                    directResult = runDualMuxDirectToMediaStore(ctx, vEx, aEx, vFmt, aFmt, effDisplayName, firstFmt, estOutBytes)
                    if (directResult == null) {
                        runCatching { vEx.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                        runCatching { aEx.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                        usedFmt = secondFmt
                        directResult = runDualMuxDirectToMediaStore(ctx, vEx, aEx, vFmt, aFmt, effDisplayName, secondFmt, estOutBytes)
                    }
                    if (directResult != null) {
                        ok = true
                    } else {
                        runCatching { vEx.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                        runCatching { aEx.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                    }
                }

                if (!ok) {
                    usedFmt = firstFmt
                    ok = runDualMuxWithExtractors(vEx, aEx, vFmt, aFmt, tmp, firstFmt)
                    if (!ok) {
                        runCatching { tmp.delete() }
                        runCatching { vEx.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                        runCatching { aEx.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
                        usedFmt = secondFmt
                        ok = runDualMuxWithExtractors(vEx, aEx, vFmt, aFmt, tmp, secondFmt)
                    }
                }
            } catch (_: Throwable) {
                ok = false
            } finally {
                runCatching { vEx.release() }
                runCatching { aEx.release() }
            }
            if (!ok) {
                runCatching { tmp.delete() }
                return mapOf("ok" to false, "error" to "Codec pair not supported or empty media track")
            }

            val isWebm = usedFmt == MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            val finalPath = if (isWebm && !outPath.endsWith(".webm", ignoreCase = true)) {
                outPath.replace(FILE_EXT_RE, "") + ".webm"
            } else if (!isWebm && !outPath.endsWith(".mp4", ignoreCase = true)) {
                outPath.replace(FILE_EXT_RE, "") + ".mp4"
            } else {
                outPath
            }
            val direct = directResult
            if (direct != null) {
                return mapOf(
                    "ok" to true,
                    "path" to finalPath,
                    "fileName" to direct.second,
                    "publicUri" to direct.first.toString(),
                    "mime" to if (isWebm) "video/webm" else "video/mp4",
                    "bytes" to direct.third
                )
            }
            val finalFile = File(finalPath)
            if (!finalizeTempFile(tmp, finalFile)) {
                runCatching { tmp.delete() }
                return mapOf("ok" to false, "error" to "Could not finalize muxed file")
            }
            return mapOf(
                "ok" to true,
                "path" to finalFile.absolutePath,
                "mime" to if (isWebm) "video/webm" else "video/mp4",
                "bytes" to finalFile.length()
            )
        }

        private fun splitNameExt(name: String, fallbackExt: String): Pair<String, String> {
            val safe = name.replace(SAFE_NAME_RE, "_").trim().trim('.')
            val dot = safe.lastIndexOf('.')
            return if (dot > 0 && dot < safe.length - 1 && (safe.length - dot) <= 7) {
                safe.substring(0, dot).take(90).ifBlank { "Aurex_Media" } to safe.substring(dot + 1).lowercase()
            } else {
                safe.take(90).ifBlank { "Aurex_Media" } to fallbackExt
            }
        }

        fun exportMediaToGallery(
            ctx: Context,
            srcPath: String,
            displayName: String,
            mime: String,
            kind: String
        ): Map<String, Any> {
            val src = File(srcPath)
            if (!src.isFile || src.length() <= 0L) {
                return mapOf("ok" to false, "error" to "Source file not found")
            }
            val lowMime = mime.trim().lowercase()
            val effKind = when {
                kind.equals("video", true) || lowMime.startsWith("video/") -> "video"
                kind.equals("audio", true) || lowMime.startsWith("audio/") -> "audio"
                kind.equals("image", true) || lowMime.startsWith("image/") -> "image"
                else -> return mapOf("ok" to false, "error" to "Non-media file")
            }
            val safeMime = when {
                lowMime.contains("/") && lowMime != "application/octet-stream" -> lowMime
                effKind == "video" -> "video/mp4"
                effKind == "audio" -> "audio/mp4"
                else -> "image/jpeg"
            }
            val defaultExt = when {
                safeMime == "video/webm" -> "webm"
                safeMime == "audio/mpeg" -> "mp3"
                safeMime == "image/png" -> "png"
                safeMime == "image/webp" -> "webp"
                effKind == "video" -> "mp4"
                effKind == "audio" -> "m4a"
                else -> "jpg"
            }
            val (baseName, ext) = splitNameExt(displayName.trim().ifBlank { src.name }, defaultExt)
            val cleanName = "$baseName.$ext"
            return runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    val (collection, relPath) = when (effKind) {
                        "video" -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "${Environment.DIRECTORY_MOVIES}/Aurex"
                        "audio" -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "${Environment.DIRECTORY_MUSIC}/Aurex"
                        else -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "${Environment.DIRECTORY_PICTURES}/Aurex"
                    }
                    val cr = ctx.contentResolver
                    val candidates = listOf(
                        cleanName,
                        "${baseName}_${System.currentTimeMillis() % 100000}.$ext"
                    )
                    var uri: android.net.Uri? = null
                    for (cand in candidates) {
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, cand)
                            put(MediaStore.MediaColumns.MIME_TYPE, safeMime)
                            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        uri = runCatching { cr.insert(collection, values) }.getOrNull()
                        if (uri != null) break
                    }
                    if (uri == null) return mapOf("ok" to false, "error" to "MediaStore insert rejected")
                    try {
                        var copied = 0L
                        cr.openOutputStream(uri)?.use { out ->
                            copied = copyFileZeroCopy(src, out)
                            out.flush()
                        } ?: throw IllegalStateException("Null output stream")
                        if (copied <= 0L) throw IllegalStateException("Empty write")
                        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        cr.update(uri, done, null, null)
                        mapOf("ok" to true, "uri" to uri.toString(), "relativePath" to relPath)
                    } catch (e: Throwable) {
                        runCatching { cr.delete(uri, null, null) }
                        mapOf("ok" to false, "error" to (e.message ?: "MediaStore write failed"))
                    }
                } else {
                    val dirType = when (effKind) {
                        "video" -> Environment.DIRECTORY_MOVIES
                        "audio" -> Environment.DIRECTORY_MUSIC
                        else -> Environment.DIRECTORY_PICTURES
                    }
                    @Suppress("DEPRECATION")
                    val pubDir = File(Environment.getExternalStoragePublicDirectory(dirType), "Aurex").apply { mkdirs() }
                    var dst = File(pubDir, cleanName)
                    var suffix = 1
                    while (dst.exists() && suffix < 100) {
                        dst = File(pubDir, "${baseName}_$suffix.$ext")
                        suffix++
                    }
                    val tmp = File(pubDir, ".${dst.name}.tmp")
                    try {
                        tmp.outputStream().use { out -> copyFileZeroCopy(src, out); out.flush() }
                        if (!finalizeTempFile(tmp, dst)) throw IllegalStateException("Write failed")
                    } catch (e: Throwable) {
                        runCatching { tmp.delete() }
                        throw e
                    }
                    MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), arrayOf(safeMime), null)
                    mapOf("ok" to true, "uri" to dst.absolutePath, "relativePath" to "$dirType/Aurex")
                }
            }.getOrElse { mapOf("ok" to false, "error" to (it.message ?: "Export failed")) }
        }

        fun exportFileToDownloads(
            ctx: Context,
            srcPath: String,
            displayName: String,
            mime: String
        ): Map<String, Any> {
            val src = File(srcPath)
            if (!src.isFile || src.length() <= 0L) {
                return mapOf("ok" to false, "error" to "Source file not found")
            }
            val rawName = displayName.trim().ifBlank { src.name }
                .replace(INVALID_FILENAME_CHARS_RE, " ")
                .replace(WHITESPACE_RE, " ")
                .trimStart('.', ' ')
                .trim()
                .ifBlank { "aurex_${System.currentTimeMillis()}" }
            val dot = rawName.lastIndexOf('.')
            val rawBase = (if (dot > 0) rawName.substring(0, dot) else rawName).take(140).trim().ifBlank { "aurex_file" }
            val rawExt = if (dot > 0 && dot < rawName.length - 1) rawName.substring(dot + 1).lowercase().take(12) else ""
            val cleanInputMime = mime.substringBefore(';').trim().lowercase()
            val isGenericMime = cleanInputMime.isEmpty() ||
                cleanInputMime == "application/octet-stream" ||
                cleanInputMime == "binary/octet-stream" ||
                cleanInputMime == "application/force-download" ||
                cleanInputMime == "application/x-download" ||
                cleanInputMime == "application/download" ||
                cleanInputMime == "application/unknown" ||
                cleanInputMime == "octet/stream"
            // Always prefer extension-derived MIME first so Android MediaStore never appends `.bin`
            // due to a MIME/extension mismatch or generic `application/octet-stream`.
            val extMime = when (rawExt) {
                "mp4", "m4v" -> "video/mp4"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "mov" -> "video/quicktime"
                "avi" -> "video/x-msvideo"
                "flv" -> "video/x-flv"
                "3gp" -> "video/3gpp"
                "ts" -> "video/mp2t"
                "m4a" -> "audio/mp4"
                "mp3" -> "audio/mpeg"
                "ogg", "opus" -> "audio/ogg"
                "flac" -> "audio/flac"
                "wav" -> "audio/wav"
                "aac" -> "audio/aac"
                "pdf" -> "application/pdf"
                "apk" -> "application/vnd.android.package-archive"
                "zip" -> "application/zip"
                "rar" -> "application/vnd.rar"
                "7z" -> "application/x-7z-compressed"
                "gz" -> "application/gzip"
                "tar" -> "application/x-tar"
                "bz2" -> "application/x-bzip2"
                "xz" -> "application/x-xz"
                "epub" -> "application/epub+zip"
                "doc" -> "application/msword"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xls" -> "application/vnd.ms-excel"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "ppt" -> "application/vnd.ms-powerpoint"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "avif" -> "image/avif"
                "bmp" -> "image/bmp"
                "svg" -> "image/svg+xml"
                "ico" -> "image/x-icon"
                "heic" -> "image/heic"
                "txt", "log", "md" -> "text/plain"
                "csv" -> "text/csv"
                "html", "htm" -> "text/html"
                "json" -> "application/json"
                "xml" -> "application/xml"
                "rtf" -> "application/rtf"
                "torrent" -> "application/x-bittorrent"
                "srt" -> "application/x-subrip"
                "vtt" -> "text/vtt"
                "ics" -> "text/calendar"
                "vcf" -> "text/vcard"
                else -> if (rawExt.isNotEmpty()) {
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(rawExt)?.lowercase()
                } else null
            }
            val safeMime = when {
                !extMime.isNullOrBlank() && extMime != "application/octet-stream" -> extMime
                !isGenericMime && cleanInputMime.contains("/") -> cleanInputMime
                else -> "application/octet-stream"
            }
            // For unknown/custom extensions (e.g. .xapk, .apks, .crx, .exe, .iso), passing
            // `application/octet-stream` makes Android 10+ MediaStore append `.bin` to DISPLAY_NAME.
            // Omitting MIME_TYPE when we only have a generic MIME preserves the exact filename.
            val mediaStoreMime: String? = if (
                rawExt.isNotEmpty() &&
                (safeMime == "application/octet-stream" || extMime.isNullOrBlank())
            ) null else safeMime
            val cleanName = if (rawExt.isNotEmpty()) "$rawBase.$rawExt" else rawBase
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/Aurex"
            return runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    val cr = ctx.contentResolver
                    val ts = System.currentTimeMillis() % 100000
                    val candidates = if (rawExt.isNotEmpty()) {
                        listOf(
                            cleanName,
                            "$rawBase (1).$rawExt",
                            "$rawBase (2).$rawExt",
                            "${rawBase}_$ts.$rawExt"
                        )
                    } else {
                        listOf(cleanName, "$rawBase (1)", "${rawBase}_$ts")
                    }
                    var uri: android.net.Uri? = null
                    for (cand in candidates) {
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, cand)
                            if (mediaStoreMime != null) {
                                put(MediaStore.MediaColumns.MIME_TYPE, mediaStoreMime)
                            }
                            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        uri = runCatching { cr.insert(collection, values) }.getOrNull()
                        if (uri != null) break
                    }
                    if (uri == null) return mapOf("ok" to false, "error" to "MediaStore insert rejected")
                    try {
                        var copied = 0L
                        val pfd = runCatching { cr.openFileDescriptor(uri, "w") }.getOrNull()
                        if (pfd != null) {
                            pfd.use { d ->
                                FileOutputStream(d.fileDescriptor).use { out ->
                                    copied = copyFileZeroCopy(src, out)
                                    out.flush()
                                }
                            }
                        } else {
                            cr.openOutputStream(uri)?.use { out ->
                                copied = copyFileZeroCopy(src, out)
                                out.flush()
                            } ?: throw IllegalStateException("Null output stream")
                        }
                        if (copied <= 0L) throw IllegalStateException("Empty write")
                        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        cr.update(uri, done, null, null)
                        mapOf("ok" to true, "uri" to uri.toString(), "relativePath" to relPath)
                    } catch (e: Throwable) {
                        runCatching { cr.delete(uri, null, null) }
                        mapOf("ok" to false, "error" to (e.message ?: "MediaStore write failed"))
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val pubDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Aurex").apply { mkdirs() }
                    var dst = File(pubDir, cleanName)
                    var suffix = 1
                    while (dst.exists() && suffix < 100) {
                        dst = File(pubDir, if (rawExt.isNotEmpty()) "$rawBase ($suffix).$rawExt" else "$rawBase ($suffix)")
                        suffix++
                    }
                    val tmp = File(pubDir, ".${dst.name}.tmp")
                    try {
                        tmp.outputStream().use { out -> copyFileZeroCopy(src, out); out.flush() }
                        if (!finalizeTempFile(tmp, dst)) throw IllegalStateException("Write failed")
                    } catch (e: Throwable) {
                        runCatching { tmp.delete() }
                        throw e
                    }
                    MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), arrayOf(safeMime), null)
                    mapOf("ok" to true, "uri" to dst.absolutePath, "relativePath" to relPath)
                }
            }.getOrElse { mapOf("ok" to false, "error" to (it.message ?: "Export failed")) }
        }

        fun deleteExportedFile(ctx: Context, uriOrPath: String): Boolean {
            val raw = uriOrPath.trim()
            if (raw.isEmpty()) return false
            return runCatching {
                if (raw.startsWith("content://", ignoreCase = true)) {
                    ctx.contentResolver.delete(android.net.Uri.parse(raw), null, null) > 0
                } else {
                    val f = File(raw)
                    val ok = if (f.exists()) f.delete() else false
                    if (ok) MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), null, null)
                    ok
                }
            }.getOrDefault(false)
        }
    }
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val lockTimeoutHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val wifiLockSafetyRelease = Runnable {
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }
    @Volatile private var lastNetWakeMs: Long = 0L

    @Suppress("DEPRECATION")
    private fun acquirePowerLocks() {
        val maxHoldMs = 4L * 60L * 60L * 1000L
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AurexBrowser::DownloadWake")?.apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld != true) wakeLock?.acquire(maxHoldMs)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching {
                if (wifiLock == null) {
                    val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AurexBrowser::DownloadWifi")?.apply { setReferenceCounted(false) }
                }
                if (wifiLock?.isHeld != true) wifiLock?.acquire()
                lockTimeoutHandler.removeCallbacks(wifiLockSafetyRelease)
                lockTimeoutHandler.postDelayed(wifiLockSafetyRelease, maxHoldMs)
            }
        }
        registerNetworkWatch()
    }

    private fun releasePowerLocks() {
        lockTimeoutHandler.removeCallbacks(wifiLockSafetyRelease)
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        unregisterNetworkWatch()
    }

    private fun registerNetworkWatch() {
        if (netCallback != null) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastNetWakeMs > 800L) {
                        lastNetWakeMs = now
                        onNotifAction?.invoke("network_restored")
                    }
                }
            }
            cm.registerNetworkCallback(req, cb)
            netCallback = cb
        }
    }

    private fun unregisterNetworkWatch() {
        val cb = netCallback ?: return
        netCallback = null
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        val paused = intent?.getBooleanExtra("paused", false) ?: false
        val title = intent?.getStringExtra("title") ?: lastNotifyTitle.ifEmpty { "Downloading…" }
        val detail = intent?.getStringExtra("detail") ?: ""
        val progress = intent?.getIntExtra("progress", lastNotifyPct.coerceAtLeast(0)) ?: 0
        val indeterminate = intent?.getBooleanExtra("indeterminate", lastNotifyIndet) ?: false
        val thumbUrl = intent?.getStringExtra("thumbUrl").orEmpty()
        val act = intent?.action
        val isItemAct = act == ACTION_PAUSE_ITEM || act == ACTION_RESUME_ITEM || act == ACTION_CANCEL_ITEM
        if (!serviceRunning || (!isItemAct && act != ACTION_PAUSE_ALL && act != ACTION_RESUME_ALL && act != ACTION_CANCEL_ALL)) {
            val snapItems = lastItems
            val isMulti = snapItems.size >= 2
            val singleId = if (snapItems.size == 1) snapItems.first().id else null
            // Always satisfy Android 12–16 startForegroundService() contract before any stopSelf().
            val notif = buildProgressNotification(
                app = applicationContext,
                title = title,
                detail = detail,
                progress = progress,
                indeterminate = indeterminate,
                paused = paused,
                thumbUrl = thumbUrl,
                itemId = singleId,
                groupKey = if (isMulti) GROUP_KEY_DL else null,
                isGroupSummary = isMulti,
                promoteToIsland = true
            )
            runCatching {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                serviceRunning = true
                startingService = false
            }
        }
        if (pendingStop || act == ACTION_STOP) {
            pendingStop = false; serviceRunning = false; startingService = false; resetNotifyState(); releasePowerLocks()
            cancelAllChildNotifs(applicationContext)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }; stopSelf(startId); return START_NOT_STICKY
        }
        when (act) {
            ACTION_PAUSE_ALL -> { releasePowerLocks(); onNotifAction?.invoke("pause_all"); return START_NOT_STICKY }
            ACTION_RESUME_ALL -> { acquirePowerLocks(); onNotifAction?.invoke("resume_all"); return START_NOT_STICKY }
            ACTION_CANCEL_ALL -> {
                pendingStop = false; serviceRunning = false; startingService = false; resetNotifyState(); releasePowerLocks()
                lastItems = emptyList(); cancelAllChildNotifs(applicationContext)
                onNotifAction?.invoke("cancel_all")
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }; stopSelf(startId); return START_NOT_STICKY
            }
            ACTION_PAUSE_ITEM -> {
                val id = intent?.getStringExtra(EXTRA_ITEM_ID).orEmpty()
                if (id.isNotEmpty()) onNotifAction?.invoke("pause_item:$id")
                return START_NOT_STICKY
            }
            ACTION_RESUME_ITEM -> {
                val id = intent?.getStringExtra(EXTRA_ITEM_ID).orEmpty()
                acquirePowerLocks()
                if (id.isNotEmpty()) onNotifAction?.invoke("resume_item:$id")
                return START_NOT_STICKY
            }
            ACTION_CANCEL_ITEM -> {
                val id = intent?.getStringExtra(EXTRA_ITEM_ID).orEmpty()
                if (id.isNotEmpty()) {
                    val cid = childNotifId(id)
                    activeChildNotifIds.remove(cid)
                    runCatching { (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(cid) }
                    onNotifAction?.invoke("cancel_item:$id")
                }
                return START_NOT_STICKY
            }
            else -> {
                val snapItems = lastItems
                if (snapItems.size >= 2) {
                    postGroupedNotifications(applicationContext, title, detail, progress, indeterminate, paused, thumbUrl, snapItems)
                } else if (thumbUrl.isNotBlank() && NotifCardHelper.peekThumb(thumbUrl) == null) {
                    val app = applicationContext
                    val singleId = if (snapItems.size == 1) snapItems.first().id else null
                    NotifCardHelper.loadThumbAsync(app, thumbUrl) { bmp ->
                        if (serviceRunning && !pendingStop && lastItems.size <= 1) {
                            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                            runCatching { nm?.notify(NOTIF_ID, buildProgressNotification(app, title, detail, progress, indeterminate, paused, thumbUrl, bmp, itemId = singleId)) }
                        }
                    }
                }
                if (paused) releasePowerLocks() else acquirePowerLocks()
                return START_NOT_STICKY
            }
        }
    }
    override fun onTimeout(startId: Int, fgsType: Int) {
        serviceRunning = false
        releasePowerLocks()
        runCatching { onNotifAction?.invoke("pause_all") }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf(startId)
    }
    override fun onDestroy() { serviceRunning = false; resetNotifyState(); releasePowerLocks(); super.onDestroy() }
}
