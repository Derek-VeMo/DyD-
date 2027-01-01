package com.example.data.remote

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Lightweight zero-reencode MP4 remuxer built on Android's native MediaExtractor + MediaMuxer.
 * Joins H.264 (avc1) video and AAC (mp4a) audio with interleaved timestamps directly into
 * either a MediaStore FileDescriptor (API 26+, zero intermediate copy) or a target File.
 */
object NativeMp4Muxer {

    private const val DEFAULT_BUFFER_SIZE = 512 * 1024

    @RequiresApi(Build.VERSION_CODES.O)
    fun muxVideoAndAudioToFd(
        videoFile: File,
        audioFile: File,
        outputFd: FileDescriptor
    ) {
        validateInputs(videoFile, audioFile)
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

            muxer = MediaMuxer(outputFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            applyRotationHint(muxer, videoFormat)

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

            interleaveSamples(
                videoExtractor = videoExtractor,
                audioExtractor = audioExtractor,
                muxer = muxer,
                muxVideoTrack = muxVideoTrack,
                muxAudioTrack = muxAudioTrack,
                buffer = buffer,
                bufferInfo = bufferInfo
            )

            muxer.stop()
            muxer.release()
            muxer = null
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File
    ) {
        validateInputs(videoFile, audioFile)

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
            applyRotationHint(muxer, videoFormat)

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

            interleaveSamples(
                videoExtractor = videoExtractor,
                audioExtractor = audioExtractor,
                muxer = muxer,
                muxVideoTrack = muxVideoTrack,
                muxAudioTrack = muxAudioTrack,
                buffer = buffer,
                bufferInfo = bufferInfo
            )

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

    private fun validateInputs(videoFile: File, audioFile: File) {
        if (!videoFile.exists() || videoFile.length() == 0L) {
            throw IOException("Pista de video vacía o inexistente.")
        }
        if (!audioFile.exists() || audioFile.length() == 0L) {
            throw IOException("Pista de audio vacía o inexistente.")
        }
    }

    private fun applyRotationHint(muxer: MediaMuxer, videoFormat: MediaFormat) {
        if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
            val rotation = runCatching { videoFormat.getInteger(MediaFormat.KEY_ROTATION) }.getOrDefault(0)
            muxer.setOrientationHint(rotation)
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

    private fun interleaveSamples(
        videoExtractor: MediaExtractor,
        audioExtractor: MediaExtractor,
        muxer: MediaMuxer,
        muxVideoTrack: Int,
        muxAudioTrack: Int,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        var videoDone = false
        var audioDone = false
        var lastVideoPts = -1L
        var lastAudioPts = -1L

        while (!videoDone || !audioDone) {
            val writeVideo = when {
                videoDone -> false
                audioDone -> true
                else -> videoExtractor.sampleTime <= audioExtractor.sampleTime
            }

            if (writeVideo) {
                buffer.clear()
                val size = videoExtractor.readSampleData(buffer, 0)
                if (size < 0) {
                    videoDone = true
                    continue
                }
                val rawPts = videoExtractor.sampleTime
                val pts = if (rawPts <= lastVideoPts) lastVideoPts + 1L else rawPts.coerceAtLeast(0L)
                lastVideoPts = pts
                bufferInfo.set(0, size, pts, videoExtractor.sampleFlags)
                muxer.writeSampleData(muxVideoTrack, buffer, bufferInfo)
                videoExtractor.advance()
            } else {
                buffer.clear()
                val size = audioExtractor.readSampleData(buffer, 0)
                if (size < 0) {
                    audioDone = true
                    continue
                }
                val rawPts = audioExtractor.sampleTime
                val pts = if (rawPts <= lastAudioPts) lastAudioPts + 1L else rawPts.coerceAtLeast(0L)
                lastAudioPts = pts
                bufferInfo.set(0, size, pts, audioExtractor.sampleFlags)
                muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                audioExtractor.advance()
            }
        }
    }
}
