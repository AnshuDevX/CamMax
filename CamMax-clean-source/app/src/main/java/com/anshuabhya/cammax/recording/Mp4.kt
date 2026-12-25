package com.anshuabhya.cammax.recording

import android.media.*
import com.anshuabhya.cammax.audio.AacWorker
import com.anshuabhya.cammax.storage.Album
import java.io.FileOutputStream
import java.nio.ByteBuffer

// Serialized by the recorder worker. No MediaMuxer calls on the camera or PCM threads.
class Mp4(val target: Album.Target, private val config: Selection, private val audio: AacWorker?) {
    private var muxer: MediaMuxer? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private val info = MediaCodec.BufferInfo()
    private var timeline: Timeline? = null
    var frames = 0L
        private set
    var audioCount = 0L
        private set
    var duration = 0L
        private set
    val started get() = timeline!=null
    val needsKey get() = timeline?.waitingKey == true

    fun begin(video: MediaFormat, angle: Int, now: Long) {
        val fd = (target.stream as FileOutputStream).fd
        val out = MediaMuxer(fd,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer = out
        out.setOrientationHint(angle)
        if (config.slow) video.setInteger(MediaFormat.KEY_FRAME_RATE,config.playback)
        videoTrack = out.addTrack(video)
        if (audio!=null) audioTrack = out.addTrack(requireNotNull(audio.format))
        out.start()
        timeline = Timeline(now,if (config.slow) config.mode.fps/config.playback.toDouble() else 1.0/config.lapse)
    }

    fun pause(now: Long) = timeline?.pause(now)
    fun resume() = timeline?.resume()

    fun video(buffer: ByteBuffer, sample: MediaCodec.BufferInfo, time: Long) {
        val pts = timeline?.stamp(time,true,sample.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) ?: return
        info.set(sample.offset,sample.size,pts,sample.flags)
        requireNotNull(muxer).writeSampleData(videoTrack,buffer,info)
        duration = pts
        frames++
    }

    fun drainAudio() {
        val queue = audio?.packets ?: return
        while (true) {
            val packet = queue.poll() ?: return
            try {
                val pts = timeline?.stamp(packet.pts,false) ?: continue
                info.set(0,packet.buffer.remaining(),pts,packet.flags)
                requireNotNull(muxer).writeSampleData(audioTrack,packet.buffer,info)
                audioCount++
            } finally { audio.recycle(packet) }
        }
    }

    fun close() {
        try { if (started) muxer?.stop() }
        finally { muxer?.release() }
    }
}
