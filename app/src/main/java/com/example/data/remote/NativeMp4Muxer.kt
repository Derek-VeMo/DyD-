package com.example.data.remote

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Lightweight zero-reencode MP4 remuxer built on Android's native MediaExtractor + MediaMuxer.
 * Joins H.264 (avc1) video and AAC (mp4a) audio in seconds without spawning FFmpeg.
 */
object NativeMp4Muxer {

    private const val DEFAULT_BUFFER_SIZE = 512 * 1024

    fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File
    ) {
        if (!videoFile.exists() || videoFile.length() == 0L) {
            throw IOException("Pista de video vacía o inexistente.")
        }
        if (!audioFile.exists() || audioFile.length() == 0L) {
            throw IOException("Pista de audio vacía o inexistente.")
        }

        val tempOutput = File(outputFile.parentFile, "${outputFile.name}.mux.tmp")
        if (tempOutput.exists()) tempOutput.delete()

        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrackIdx = findTrackIndex(videoExtractor, "video/")
                ?: throw IOException("No se encontró pista de video compatible.")
            val audioTrackIdx = findTrackIndex(audioExtractor, "audio/")
                ?: throw IOException("No se encontró pista de audio compatible.")

            videoExtractor.selectTrack(videoTrackIdx)
            audioExtractor.selectTrack(audioTrackIdx)

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)

            muxer = MediaMuxer(tempOutput.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                val rotation = runCatching { videoFormat.getInteger(MediaFormat.KEY_ROTATION) }.getOrDefault(0)
                muxer.setOrientationHint(rotation)
            }

            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val bufferCapacity = maxOf(
                DEFAULT_BUFFER_SIZE,
                safeMaxInputSize(videoFormat),
                safeMaxInputSize(audioFormat)
            )
            val buffer = ByteBuffer.allocateDirect(bufferCapacity)
            val bufferInfo = MediaCodec.BufferInfo()

            copySamples(videoExtractor, muxer, muxVideoTrack, buffer, bufferInfo)
            copySamples(audioExtractor, muxer, muxAudioTrack, buffer, bufferInfo)

            muxer.stop()
            muxer.release()
            muxer = null

            if (outputFile.exists()) outputFile.delete()
            if (!tempOutput.renameTo(outputFile)) {
                tempOutput.copyTo(outputFile, overwrite = true)
                tempOutput.delete()
            }
        } catch (err: Throwable) {
            runCatching { tempOutput.delete() }
            throw err
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun findTrackIndex(extractor: MediaExtractor, mimePrefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix, ignoreCase = true)) {
                return i
            }
        }
        return null
    }

    private fun safeMaxInputSize(format: MediaFormat): Int {
        return if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            runCatching { format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
        } else {
            0
        }
    }

    private fun copySamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        muxTrackIndex: Int,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        var lastPtsUs = -1L
        while (true) {
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break

            val rawPts = extractor.sampleTime
            val pts = if (rawPts <= lastPtsUs) {
                lastPtsUs + 1L
            } else {
                rawPts.coerceAtLeast(0L)
            }
            lastPtsUs = pts

            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = pts
            bufferInfo.flags = extractor.sampleFlags

            muxer.writeSampleData(muxTrackIndex, buffer, bufferInfo)
            extractor.advance()
        }
    }
}
