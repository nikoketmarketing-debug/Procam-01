package com.procam

import android.media.*
import android.os.ParcelFileDescriptor
import android.view.Surface
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class VideoRecorder(
    private val w: Int, private val h: Int, private val fps: Int, private val bitrate: Int,
    private val hevc: Boolean, wantAudio: Boolean, private val pfd: ParcelFileDescriptor
) {
    lateinit var surface: Surface
    private lateinit var venc: MediaCodec
    private var aenc: MediaCodec? = null
    private var arec: AudioRecord? = null
    private lateinit var muxer: MediaMuxer
    private var vTrack = -1
    private var aTrack = -1
    private var withAudio = wantAudio
    private val latch = CountDownLatch(1)
    private val lock = Any()
    @Volatile private var running = false
    private var t0 = 0L
    private var vThread: Thread? = null
    private var aThread: Thread? = null
    private val sr = 44100

    @android.annotation.SuppressLint("MissingPermission")
    fun prepare(): Surface {
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val f = MediaFormat.createVideoFormat(mime, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        venc = MediaCodec.createEncoderByType(mime)
        venc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = venc.createInputSurface()
        if (withAudio) {
            try {
                val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 16384))
                if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); withAudio = false } else {
                    arec = rec
                    val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, 1).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                    }
                    aenc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { it.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }
                }
            } catch (e: Exception) { withAudio = false }
        }
        muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        return surface
    }

    fun start() {
        running = true; t0 = System.nanoTime()
        venc.start(); aenc?.start()
        vThread = thread(name = "venc") { drainVideo() }
        if (withAudio) aThread = thread(name = "aenc") { audioLoop() }
    }

    private fun tryStart() = synchronized(lock) {
        if (vTrack >= 0 && (!withAudio || aTrack >= 0) && latch.count > 0) { muxer.start(); latch.countDown() }
    }

    private fun drainVideo() {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val i = venc.dequeueOutputBuffer(info, 10_000)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(lock) { vTrack = muxer.addTrack(venc.outputFormat) }; tryStart()
            } else if (i >= 0) {
                val buf = venc.getOutputBuffer(i)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0) { latch.await(); synchronized(lock) { muxer.writeSampleData(vTrack, buf, info) } }
                venc.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
    }

    private fun drainAudio(eos: Boolean): Boolean {
        val enc = aenc ?: return true
        val info = MediaCodec.BufferInfo()
        while (true) {
            val i = enc.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(lock) { aTrack = muxer.addTrack(enc.outputFormat) }; tryStart()
            } else if (i >= 0) {
                val buf = enc.getOutputBuffer(i)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0) { latch.await(); synchronized(lock) { muxer.writeSampleData(aTrack, buf, info) } }
                enc.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
            } else if (!eos) return false
        }
    }

    private fun audioLoop() {
        val rec = arec ?: return; val enc = aenc ?: return
        val buf = ByteArray(4096)
        rec.startRecording()
        while (running) {
            val n = rec.read(buf, 0, buf.size)
            if (n > 0) {
                val ii = enc.dequeueInputBuffer(5_000)
                if (ii >= 0) {
                    val ib = enc.getInputBuffer(ii)!!; ib.clear(); ib.put(buf, 0, n)
                    enc.queueInputBuffer(ii, 0, n, (System.nanoTime() - t0) / 1000, 0)
                }
            }
            drainAudio(false)
        }
        val ii = enc.dequeueInputBuffer(100_000)
        if (ii >= 0) enc.queueInputBuffer(ii, 0, 0, (System.nanoTime() - t0) / 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drainAudio(true)
        rec.stop()
    }

    fun stop() {
        running = false
        try { venc.signalEndOfInputStream() } catch (_: Exception) {}
        aThread?.join(3000); vThread?.join(4000)
        try { if (latch.count == 0L) muxer.stop() } catch (_: Exception) {}
        try { muxer.release() } catch (_: Exception) {}
        try { venc.stop(); venc.release() } catch (_: Exception) {}
        try { aenc?.stop(); aenc?.release() } catch (_: Exception) {}
        try { arec?.release() } catch (_: Exception) {}
        try { pfd.close() } catch (_: Exception) {}
    }
}
