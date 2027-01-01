package com.hyperdm.media.output

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.hyperdm.core.network.HttpClient
import com.hyperdm.core.network.RequestContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Local inputs for one stream. Null segment entries are intentional gaps from an approved partial merge. */
data class StagedStream(
    val kind: TrackKind,
    val init: File?,
    val segments: List<File?>,
)

/** Lossless sample-copy assembler. URL fetching and media assembly remain in `:media`; orchestration is in `:app`. */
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
        val scratch = File(target.parentFile, ".fetch-${target.nameWithoutExtension}-${System.nanoTime()}").apply { mkdirs() }
        return try {
            // Fetching and concatenating are blocking; keep them off the caller's dispatcher.
            withContext(Dispatchers.IO) {
                val streams = plan.streams.mapIndexed { index, stream ->
                    val combined = File(scratch, "stream-$index.bin")
                    FileOutputStream(combined).use { output ->
                        stream.init?.let { fetchInto(it.uri, it.byteRange, output) }
                        stream.segments.forEach { fetchInto(it.uri, it.byteRange, output) }
                    }
                    StagedStream(stream.kind, init = null, segments = listOf(combined))
                }
                assembleStaged(
                    streams = streams,
                    targetFile = targetFile,
                    onProgress = onProgress,
                    mpegTsFallback = plan.containerHint == ContainerKind.MPEG_TS,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: IOException) {
            AssemblyResult.Failed("Media segments could not be fetched")
        } finally {
            // Always release fetched scratch data, including on cancellation or unexpected failure.
            scratch.deleteRecursively()
        }
    }

    /**
     * Assembles durable part files downloaded by `:downloads` and staged by `:app`. Missing segments
     * are skipped only when the caller has already approved a partial merge. The muxer writes to a
     * temporary output and atomically moves it into place; all scratch files are always released.
     */
    suspend fun assembleStaged(
        streams: List<StagedStream>,
        targetFile: String,
        onProgress: suspend (done: Long, total: Long) -> Unit,
        mpegTsFallback: Boolean = false,
    ): AssemblyResult = withContext(Dispatchers.IO) {
        assembleStagedBlocking(streams, targetFile, onProgress, mpegTsFallback)
    }

    /** Blocking body of [assembleStaged]; always invoked on [Dispatchers.IO]. */
    private suspend fun assembleStagedBlocking(
        streams: List<StagedStream>,
        targetFile: String,
        onProgress: suspend (done: Long, total: Long) -> Unit,
        mpegTsFallback: Boolean,
    ): AssemblyResult {
        val target = File(targetFile)
        target.parentFile?.mkdirs()
        val stagingDir = File(target.parentFile, ".muxer-stage-${target.nameWithoutExtension}-${System.nanoTime()}")
        if (!stagingDir.mkdirs() && !stagingDir.isDirectory) {
            return AssemblyResult.Failed("Could not create media staging")
        }
        val extractors = mutableListOf<MediaExtractor>()
        val stagingFiles = mutableListOf<File>()
        var muxer: MediaMuxer? = null
        var started = false
        var part: File? = null

        return try {
            for ((index, stream) in streams.withIndex()) {
                val staging = File(stagingDir, "stream-${index}-${stream.kind.name.lowercase()}.bin")
                var samples = 0
                FileOutputStream(staging, false).use { output ->
                    stream.init?.takeIf { it.isFile }?.let { appendChecked(it, output) }
                    stream.segments.filterNotNull().forEach {
                        appendChecked(it, output)
                        samples++
                    }
                }
                if (samples == 0) return AssemblyResult.Failed("No downloaded parts remain for a selected stream")
                stagingFiles += staging
            }

            part = File(target.parentFile, ".muxer-part-${target.nameWithoutExtension}-${System.nanoTime()}.mp4")
            muxer = MediaMuxer(part.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackJobs = mutableListOf<TrackJob>()
            for ((index, stream) in streams.withIndex()) {
                val extractor = MediaExtractor().apply {
                    setDataSource(stagingFiles[index].absolutePath)
                    extractors += this
                }
                val trackIndex = selectTrackIndex(extractor, stream.kind) ?: continue
                extractor.selectTrack(trackIndex)
                val format = extractor.getTrackFormat(trackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (stream.kind == TrackKind.SUBTITLE && mime.startsWith("text/", true) && !isMp4SubtitleMime(mime)) {
                    continue
                }
                trackJobs += TrackJob(muxer.addTrack(format), extractor, trackIndex)
            }
            if (trackJobs.isEmpty()) return AssemblyResult.Failed("No supported media tracks were found")

            muxer.start()
            started = true
            var done = 0L
            val total = stagingFiles.sumOf { it.length() }.coerceAtLeast(1L)
            for (job in trackJobs) done += copySamples(muxer, job, done, total, onProgress)
            onProgress(total, total)
            muxer.stop()
            started = false
            muxer.release()
            muxer = null
            // The muxer has consumed the staged copies; free them before the final move.
            stagingFiles.forEach { it.delete() }
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            part = null
            AssemblyResult.Completed(target.absolutePath, target.length())
        } catch (cancelled: CancellationException) {
            // CancellationException is an IllegalStateException; never turn it into a failure.
            throw cancelled
        } catch (_: IOException) {
            AssemblyResult.Failed("Media assembly could not read or write its staging files")
        } catch (_: IllegalStateException) {
            if (mpegTsFallback && streams.size == 1 && streams.single().kind == TrackKind.VIDEO) {
                val fallback = File(target.parentFile, target.nameWithoutExtension + ".ts")
                runCatching {
                    stagingFiles.single().inputStream().use { input ->
                        fallback.outputStream().use { output -> input.copyTo(output) }
                    }
                    AssemblyResult.Completed(fallback.absolutePath, fallback.length())
                }.getOrElse {
                    // Never leave a truncated fallback behind.
                    fallback.delete()
                    AssemblyResult.Failed("Media conversion failed and MPEG-TS fallback could not be saved")
                }
            } else {
                AssemblyResult.Failed("Media conversion failed")
            }
        } catch (_: IllegalArgumentException) {
            AssemblyResult.Failed("The selected media tracks cannot be merged")
        } finally {
            if (started) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            extractors.forEach { runCatching { it.release() } }
            part?.delete()
            stagingDir.deleteRecursively()
        }
    }

    private suspend fun appendChecked(source: File, output: FileOutputStream) {
        source.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        }
    }

    private suspend fun fetchInto(uri: String, range: ByteRange?, output: FileOutputStream) {
        http.withTransferResponse(
            RequestContext(uri, referrer = referrer),
            offset = range?.offset ?: 0,
            rangeLength = range?.length,
        ) { response ->
            if (response.code !in 200..299) throw IOException("Segment fetch failed")
            response.body?.byteStream()?.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
    }

    private fun selectTrackIndex(extractor: MediaExtractor, kind: TrackKind): Int? {
        val prefix = when (kind) {
            TrackKind.VIDEO -> "video/"
            TrackKind.AUDIO -> "audio/"
            TrackKind.SUBTITLE -> "text/"
        }
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith(prefix, ignoreCase = true)) return index
        }
        return null
    }

    private suspend fun copySamples(
        muxer: MediaMuxer,
        job: TrackJob,
        baseDone: Long,
        totalEstimate: Long,
        onProgress: suspend (done: Long, total: Long) -> Unit,
    ): Long {
        val extractor = job.extractor
        val format = extractor.getTrackFormat(job.sourceTrack)
        val declaredInputSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            runCatching { format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(MIN_BUFFER_BYTES)
        } else {
            MIN_BUFFER_BYTES
        }
        // A malformed KEY_MAX_INPUT_SIZE must never be able to exhaust direct memory.
        val maxInputSize = declaredInputSize.coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES)
        val buffer = ByteBuffer.allocateDirect(maxInputSize)
        val info = MediaCodec.BufferInfo()
        var copied = 0L
        var lastProgress = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            buffer.position(0)
            buffer.limit(size)
            info.offset = 0
            info.size = size
            val pts = extractor.sampleTime
            if (pts >= 0) {
                info.presentationTimeUs = job.pts.normalize(pts)
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(job.muxerTrack, buffer, info)
            }
            copied += size
            val now = System.nanoTime()
            if (now - lastProgress >= 250_000_000L) {
                lastProgress = now
                onProgress(baseDone + copied, totalEstimate)
            }
            extractor.advance()
        }
        return copied
    }

    private fun isMp4SubtitleMime(mime: String): Boolean =
        mime.equals("text/mp4v", true) || mime.equals("application/ttml+xml", true) ||
            mime.equals("application/x-subrip", true)

    private data class TrackJob(
        val muxerTrack: Int,
        val extractor: MediaExtractor,
        val sourceTrack: Int,
        val pts: PtsNormalizer = PtsNormalizer(),
    )

    /**
     * Keeps presentation timestamps strictly increasing per output track. HLS/DASH segments and
     * ad splices can restart their timeline; when a sample would land on or before the last written
     * PTS, the offset is pushed forward so the muxer never sees a non-monotonic timestamp.
     */
    private class PtsNormalizer {
        private var lastWrittenPtsUs = Long.MIN_VALUE
        private var ptsOffsetUs = 0L

        fun normalize(sampleTimeUs: Long): Long {
            var pts = sampleTimeUs + ptsOffsetUs
            if (pts <= lastWrittenPtsUs) {
                ptsOffsetUs += lastWrittenPtsUs + 1_000L - pts
                pts = sampleTimeUs + ptsOffsetUs
            }
            lastWrittenPtsUs = pts
            return pts
        }
    }

    private companion object {
        /** Lower bound so a tiny declared size still makes progress. */
        const val MIN_BUFFER_BYTES = 1 shl 20

        /** Upper bound so a malformed declared size cannot exhaust direct memory. */
        const val MAX_BUFFER_BYTES = 16 shl 20
    }
}
