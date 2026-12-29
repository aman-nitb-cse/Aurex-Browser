package com.aurex.browser

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * 512 KB read-ahead wrapper for local file:// and content:// DataSources.
 * Cuts Android FUSE (/storage/emulated/0/Download/...) IPC syscalls by 16x-64x
 * with zero per-read heap allocations, eliminating random local I/O stalls.
 */
@OptIn(UnstableApi::class)
internal class BufferedLocalDataSource(
    private val upstream: DataSource,
    bufferSize: Int = 512 * 1024
) : DataSource {
    private val buf = ByteArray(bufferSize)
    private var bufPos = 0
    private var bufLimit = 0
    private var upstreamEof = false
    // Adaptive progressive read-ahead: starts at 64 KB so MKV/MP4 header & EOF Cues seeks
    // return immediately without stalling on 512 KB FUSE reads, then ramps 64->128->256->512 KB
    // on sequential playback for full FUSE-amortized throughput.
    private var readChunk = 64 * 1024

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        bufPos = 0
        bufLimit = 0
        upstreamEof = false
        readChunk = 64 * 1024
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val avail = bufLimit - bufPos
        if (avail > 0) {
            val copy = minOf(avail, length)
            System.arraycopy(buf, bufPos, buffer, offset, copy)
            bufPos += copy
            return copy
        }
        if (upstreamEof) return C.RESULT_END_OF_INPUT
        if (length >= buf.size) {
            val direct = upstream.read(buffer, offset, length)
            if (direct == C.RESULT_END_OF_INPUT) upstreamEof = true
            return direct
        }
        bufPos = 0
        bufLimit = 0
        val want = minOf(buf.size, maxOf(length, readChunk))
        val filled = upstream.read(buf, 0, want)
        if (filled == C.RESULT_END_OF_INPUT) {
            upstreamEof = true
            return C.RESULT_END_OF_INPUT
        }
        if (filled <= 0) return 0
        if (readChunk < buf.size) { readChunk = minOf(buf.size, readChunk * 2) }
        bufLimit = filled
        val copy = minOf(filled, length)
        System.arraycopy(buf, 0, buffer, offset, copy)
        bufPos = copy
        return copy
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        bufPos = 0
        bufLimit = 0
        upstreamEof = false
        readChunk = 64 * 1024
        upstream.close()
    }
}

/**
 * 64-bit FileChannel-backed ContentResolver DataSource.
 * Android's default ContentDataSource can fail on >2 GB / >4 GB MediaStore
 * content:// files with ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE when seeking
 * to trailing moov/cues atoms. FileChannel.size() & position(Long) are true 64-bit.
 */
@OptIn(UnstableApi::class)
internal class ChannelContentDataSource(private val context: Context) : DataSource {
    private var pfd: ParcelFileDescriptor? = null
    private var fis: FileInputStream? = null
    private var channel: FileChannel? = null
    private var fallback: DataSource? = null
    private var currentUri: Uri? = null
    private var bytesRemaining: Long = 0L
    private val listeners = mutableListOf<TransferListener>()

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        fallback?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        currentUri = dataSpec.uri
        val openedPfd = runCatching { context.contentResolver.openFileDescriptor(dataSpec.uri, "r") }.getOrNull()
        if (openedPfd != null) {
            val stream = FileInputStream(openedPfd.fileDescriptor)
            val ch = stream.channel
            val fileSize = runCatching { ch.size() }.getOrDefault(-1L)
            if (fileSize > 0L) {
                if (dataSpec.position > fileSize) {
                    runCatching { ch.close() }
                    runCatching { stream.close() }
                    runCatching { openedPfd.close() }
                    throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                }
                ch.position(dataSpec.position)
                pfd = openedPfd
                fis = stream
                channel = ch
                val remainingInFile = fileSize - dataSpec.position
                bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    minOf(dataSpec.length, remainingInFile)
                } else {
                    remainingInFile
                }
                return bytesRemaining
            }
            runCatching { ch.close() }
            runCatching { stream.close() }
            runCatching { openedPfd.close() }
        }
        val fb = DefaultDataSource.Factory(context).createDataSource()
        for (l in listeners) fb.addTransferListener(l)
        fallback = fb
        return fb.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        fallback?.let { return it.read(buffer, offset, length) }
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val ch = channel ?: throw IOException("ChannelContentDataSource not open")
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(bytesRemaining, length.toLong()).toInt()
        }
        if (toRead <= 0) return C.RESULT_END_OF_INPUT
        val n = ch.read(ByteBuffer.wrap(buffer, offset, toRead))
        if (n == -1) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= n.toLong()
        }
        return n
    }

    override fun getUri(): Uri? = fallback?.uri ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> = fallback?.responseHeaders ?: emptyMap()

    override fun close() {
        runCatching { fallback?.close() }
        fallback = null
        runCatching { channel?.close() }
        channel = null
        runCatching { fis?.close() }
        fis = null
        runCatching { pfd?.close() }
        pfd = null
        currentUri = null
        bytesRemaining = 0L
    }
}
