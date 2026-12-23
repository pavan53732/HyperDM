package com.hyperdm.media.output

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Lossless sample-copy remuxer for HLS/DASH segmented output.
 *
 * Reassembles one output stream per [StreamPlan] (video first, then audio/subtitle) into an
 * MP4 container using [MediaExtractor] + [MediaMuxer]. Sample data is copied verbatim — there
 * is no [MediaCodec] decode/re-encode, so quality is preserved and CPU cost is minimal.
 *
 * Each [StreamPlan.segment] URI is fetched over HTTP (respecting [ByteRange]) into a per-stream
 * staging file; the init segment precedes the first segment, matching the planner's contract.
 * MediaExtractor then demuxes each staging file and MediaMuxer interleaves the selected tracks
 * into [targetFile].
 *
 * Constraints honored:
 *  - init segment is fetched before a stream's first segment;
 *  - segments keep strict playlist order within a stream;
 *  - each stream is demuxed by its own extractor, so discontinuity boundaries start cleanly;
 *  - only sample data is copied — no decode/re-encode.
 *
 * This is a device-side implementation: [MediaExtractor]/[MediaMuxer] are Android framework
 * APIs and require a real device or emulator to execute. The JVM test suite cannot exercise
 * them, so correctness here is verified by compilation and by the existing pure unit tests.
 */
class MediaMuxerAssembler constructor(
    private val http: HttpClient = HttpClient(),
    private val referrer: String? = null,
) : MediaAssembler {

    override suspend fun assemble(
        plan: AssemblyPlan,
        targetFile: String,
        onProgress: suspend (done: Long, total: Long) -> Unit,
    ): AssemblyResult {
        val target = File(targetFile)
        target.parentFile?.mkdirs()

        val stagingDir = File(target.parentFile, ".muxer-stage-${System.currentTimeMillis()}")
        stagingDir.mkdirs()

        val extractors = mutableListOf<MediaExtractor>()
        val stagingFiles = mutableListOf<File>()
        var muxer: MediaMuxer? = null
        var started = false
        var part: File? = null

        return try {
            // Phase 1: fetch each stream's init segment then its media segments, in playlist
            // order, into a per-stream staging file. Staging filenames include the stream index
            // so per-kind streams never collide and each file is independently deletable.
            for ((index, stream) in plan.streams.withIndex()) {
                val staging = File(stagingDir, "stream-${index}-${stream.kind.name.lowercase()}.bin")
                fetchStream(stream, staging)
                stagingFiles += staging
            }

            // Phase 2: open an extractor per stream, select the track matching the stream kind,
            // and register every selected track with the muxer before starting it.
            part = File(target.parentFile, ".muxer-part-${System.currentTimeMillis()}.mp4")
            muxer = MediaMuxer(part.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackJobs = mutableListOf<TrackJob>()

            for ((index, stream) in plan.streams.withIndex()) {
                val staging = stagingFiles[index]
                val extractor = MediaExtractor().apply {
                    setDataSource(staging.absolutePath)
                    extractors += this
                }
                val trackIndex = selectTrackIndex(extractor, stream.kind) ?: continue
                extractor.selectTrack(trackIndex)
                val format = extractor.getTrackFormat(trackIndex)

                // Guard against subtitle formats MP4 MediaMuxer cannot accept (e.g. WebVTT).
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (stream.kind == TrackKind.SUBTITLE && mime.startsWith("text/", ignoreCase = true)) {
                    if (!isMp4SubtitleMime(mime)) continue
                }

                val muxerTrack = muxer.addTrack(format)
                trackJobs += TrackJob(muxerTrack, extractor, trackIndex)
            }

            if (trackJobs.isEmpty()) {
                releaseMuxer(muxer)
                muxer = null
                return AssemblyResult.Failed(
                    "no tracks matching ${plan.streams.map { it.kind }.joinToString(",")} " +
                        "found in the staged segments",
                )
            }

            // Phase 3: start the muxer, then copy samples per track. All tracks are registered
            // before start(); each extractor yields its samples in PTS order, which MediaMuxer
            // interleaves into a single output.
            muxer.start()
            started = true
            var totalDone = 0L
            val rangedEstimate = plan.streams.sumOf { stream ->
                (stream.init?.byteRange?.length ?: 0L) +
                    stream.segments.sumOf { it.byteRange?.length ?: 0L }
            }
            // Segments fetched as whole resources have no byte range; fall back to the planner's
            // expected byte estimate so progress reports a real total instead of zero.
            val totalEstimate = rangedEstimate.takeIf { it > 0L } ?: plan.expectedBytes ?: 0L
            var lastProgressMs = System.currentTimeMillis()
            val progressThrottleMs = 250L
            for (job in trackJobs) {
                totalDone += copySamples(
                    muxer,
                    job,
                    totalDone,
                    totalEstimate,
                    { done, total ->
                        val now = System.currentTimeMillis()
                        if (now - lastProgressMs >= progressThrottleMs || done >= total) {
                            lastProgressMs = now
                            onProgress(done, total)
                        }
                    },
                )
            }
            muxer.stop()
            started = false
            muxer.release()
            muxer = null

            // Move the finished part file into place.
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            part = null

            AssemblyResult.Completed(target.absolutePath, target.length())
        } catch (e: IOException) {
            AssemblyResult.Failed(e.message ?: e.toString())
        } catch (e: IllegalStateException) {
            AssemblyResult.Failed("media assembly failed: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: IllegalArgumentException) {
            AssemblyResult.Failed("media assembly failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            if (started) {
                try { muxer?.stop() } catch (_: IllegalStateException) {}
                started = false
            }
            muxer?.let { it.release() }
            muxer = null
            extractors.forEach { it.release() }
            stagingFiles.forEach { it.delete() }
            stagingDir.delete()
            part?.let { it.delete() }
        }
    }

    /** Fetches one stream's init segment (if any) followed by its segments, in playlist order. */
    private suspend fun fetchStream(stream: StreamPlan, staging: File) {
        FileOutputStream(staging, false).use { out ->
            stream.init?.let { init ->
                val range = init.byteRange
                fetchRange(init.uri, range?.offset, range?.length, out)
            }
            for (segment in stream.segments) {
                val range = segment.byteRange
                fetchRange(segment.uri, range?.offset, range?.length, out)
            }
        }
    }

    /** Fetches one byte range (or the whole resource when no range is declared) into [out]. */
    private suspend fun fetchRange(
        uri: String,
        offset: Long?,
        length: Long?,
        out: OutputStream,
    ) {
        http.withTransferResponse(
            RequestContext(uri, referrer = referrer),
            offset = offset ?: 0,
            rangeLength = length,
            consume = { response ->
                if (response.code !in 200..299) {
                    throw IOException("segment fetch failed: HTTP ${response.code}")
                }
                response.body?.byteStream()?.use { input ->
                    input.copyTo(out, 8192)
                }
            },
        )
    }

    /**
     * Selects the first track whose MIME type matches [kind]. Returns null when the stream's
     * content has no matching track (e.g. an audio-only rendition placed in a video stream).
     */
    private fun selectTrackIndex(extractor: MediaExtractor, kind: TrackKind): Int? {
        val prefix = when (kind) {
            TrackKind.VIDEO -> "video/"
            TrackKind.AUDIO -> "audio/"
            TrackKind.SUBTITLE -> "text/"
        }
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith(prefix, ignoreCase = true)) return i
        }
        return null
    }

    /**
     * Copies every sample of [job] verbatim from the extractor to [muxer]. Samples are read
     * with [MediaExtractor.readSampleData] and written with [MediaMuxer.writeSampleData] — no
     * decoding or re-encoding occurs. Returns the number of bytes copied.
     */
    private suspend fun copySamples(
        muxer: MediaMuxer,
        job: TrackJob,
        baseDone: Long,
        totalEstimate: Long,
        onProgress: suspend (done: Long, total: Long) -> Unit,
    ): Long {
        val extractor = job.extractor
        // readSampleData(buffer, 0) does not advance buffer.position(), so size the buffer by
        // KEY_MAX_INPUT_SIZE (min 1 MiB) and reset position/limit explicitly around each sample.
        val format = job.extractor.getTrackFormat(job.sourceTrack)
        val maxInputSize = (if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } else {
            1 shl 20
        }).coerceAtLeast(1 shl 20)
        val buffer = ByteBuffer.allocateDirect(maxInputSize)
        val info = MediaCodec.BufferInfo()
        var copied = 0L
        var done = baseDone
        var lastProgressMs = System.currentTimeMillis()
        val progressThrottleMs = 250L
        while (true) {
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            buffer.position(0)
            buffer.limit(size)
            info.offset = 0
            info.size = size
            val pts = extractor.sampleTime
            // Skip samples with negative presentation times (e.g. pre-roll / garbage samples).
            if (pts >= 0) {
                info.presentationTimeUs = pts
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(job.muxerTrack, buffer, info)
            }
            copied += size
            done += size
            val now = System.currentTimeMillis()
            if (now - lastProgressMs >= progressThrottleMs) {
                lastProgressMs = now
                onProgress(done, totalEstimate)
            }
            extractor.advance()
        }
        return copied
    }

    private fun releaseMuxer(muxer: MediaMuxer?) {
        if (muxer == null) return
        try { muxer.stop() } catch (_: IllegalStateException) {}
        muxer.release()
    }

    /** True when the subtitle MIME type is acceptable in an MP4 container via MediaMuxer. */
    private fun isMp4SubtitleMime(mime: String): Boolean {
        return mime.equals("text/mp4v", ignoreCase = true) ||
            mime.equals("application/ttml+xml", ignoreCase = true) ||
            mime.equals("application/x-subrip", ignoreCase = true)
    }

    private data class TrackJob(
        /** The track index assigned by MediaMuxer.addTrack. */
        val muxerTrack: Int,
        /** The extractor yielding this track's samples in PTS order. */
        val extractor: MediaExtractor,
        /** The source track index within the extractor (NOT the output track). */
        val sourceTrack: Int,
    )
}
