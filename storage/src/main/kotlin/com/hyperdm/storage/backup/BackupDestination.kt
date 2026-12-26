package com.hyperdm.storage.backup

import com.hyperdm.storage.media.FilenameSanitizer
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BackupFileInfo(
    val location: String,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
)

/**
 * Extensible backup destination contract (2.18.1). Local storage, SAF folders, custom REST
 * servers, and future Google Drive/Dropbox OAuth adapters implement this same interface.
 */
interface BackupDestination {
    val id: String

    /**
     * Writes [data] under [fileName]. When [isAutomatic] is true, implementations may apply
     * their overwrite-previous-auto policy; manual backups never overwrite automatic backups.
     * Returns the location handle to pass to [read].
     */
    suspend fun write(fileName: String, data: ByteArray, isAutomatic: Boolean = false): String

    suspend fun read(location: String): ByteArray

    suspend fun list(): List<BackupFileInfo> = emptyList()
}

/**
 * Pure-JVM directory destination. Implements the overwrite-previous-automatic-backup toggle
 * (2.18.5): automatic backups use a fixed file name and overwrite it in place only when
 * [overwriteAuto] is enabled, otherwise a new timestamped file is created. Manual backups
 * always get unique names and are never affected by auto-overwrite.
 */
class LocalDirectoryBackupDestination(
    private val directory: File,
    private val overwriteAuto: Boolean = true,
    private val clock: () -> Long = System::currentTimeMillis,
) : BackupDestination {

    override val id: String = "local-dir:${directory.absolutePath}"

    override suspend fun write(fileName: String, data: ByteArray, isAutomatic: Boolean): String {
        directory.mkdirs()
        if (!directory.isDirectory) throw IOException("Backup directory is not writable")
        val target = chooseTarget(fileName, isAutomatic)
        val temp = File(directory, ".${target.name}.tmp")
        temp.writeBytes(data)
        if (target.exists() && !target.delete()) {
            temp.delete()
            throw IOException("Unable to replace previous backup")
        }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        return target.absolutePath
    }

    override suspend fun read(location: String): ByteArray {
        val file = File(location).canonicalFile
        if (file.parentFile != directory.canonicalFile) throw IOException("Backup outside destination")
        if (!file.isFile || file.length() > BackupCrypto.MAX_BACKUP_BYTES) {
            throw IOException("Backup file missing or too large")
        }
        return file.readBytes()
    }

    override suspend fun list(): List<BackupFileInfo> {
        val files = directory.listFiles { f -> f.isFile && f.extension.equals("hdm8", ignoreCase = true) }
            ?: return emptyList()
        return files.map { BackupFileInfo(it.absolutePath, it.name, it.length(), it.lastModified()) }
            .sortedByDescending { it.lastModifiedEpochMs }
    }

    private fun chooseTarget(rawName: String, isAutomatic: Boolean): File {
        val safeName = FilenameSanitizer.sanitize(rawName, "hyperdm-backup.hdm8")
            .let { if (it.endsWith(".hdm8", ignoreCase = true)) it else "$it.hdm8" }
        if (isAutomatic) {
            val autoFile = File(directory, AUTO_BACKUP_NAME)
            val candidate = if (overwriteAuto) autoFile else uniqueFile(AUTO_BACKUP_NAME)
            val canonical = candidate.canonicalFile
            require(canonical.parentFile == directory.canonicalFile) { "Invalid backup target path" }
            return canonical
        }
        return uniqueFile(safeName)
    }

    private fun uniqueFile(name: String): File {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ".hdm8"
        var candidate = File(directory, name)
        var n = 2
        while (candidate.exists()) {
            candidate = File(directory, "$stem ($n)$ext")
            n++
        }
        return candidate.canonicalFile
    }

    companion object {
        const val AUTO_BACKUP_NAME = "hyperdm-auto-backup.hdm8"

        fun timestampedFileName(epochMs: Long): String {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(epochMs))
            return "hyperdm-backup-$stamp.hdm8"
        }
    }
}

/**
 * Custom REST server destination over HTTP(S) (PUT writes, GET reads). HTTPS is required except
 * for loopback hosts so backup credentials are never sent in cleartext over the network.
 */
class RestHttpBackupDestination(
    private val baseUrl: String,
    private val bearerToken: String? = null,
    private val timeoutMs: Int = 30_000,
) : BackupDestination {

    override val id: String = "rest:$baseUrl"

    init {
        val uri = URI(baseUrl.trim().trimEnd('/'))
        val host = uri.host.orEmpty()
        val loopback = host == "127.0.0.1" || host.equals("localhost", ignoreCase = true) || host == "::1"
        require(uri.scheme.equals("https", ignoreCase = true) || (loopback && uri.scheme.equals("http", ignoreCase = true))) {
            "Backup server URL must use HTTPS"
        }
    }

    override suspend fun write(fileName: String, data: ByteArray, isAutomatic: Boolean): String {
        val name = if (isAutomatic) LocalDirectoryBackupDestination.AUTO_BACKUP_NAME else fileName
        val location = "$baseUrl/${encodeSegment(name)}"
        val conn = open(location, "PUT")
        return try {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(data.size)
            conn.outputStream.use { it.write(data) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Backup upload failed (HTTP $code)")
            location
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun read(location: String): ByteArray {
        val uri = URI(location)
        val baseUri = URI(baseUrl)
        if (uri.host != baseUri.host || uri.scheme != baseUri.scheme) {
            throw IOException("Refusing to fetch backup from an unexpected host")
        }
        val conn = open(location, "GET")
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Backup download failed (HTTP $code)")
            val bytes = conn.inputStream.use { stream ->
                stream.readBytes().also {
                    if (it.size > BackupCrypto.MAX_BACKUP_BYTES) throw IOException("Backup too large")
                }
            }
            bytes
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, method: String): HttpURLConnection {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("Content-Type", "application/octet-stream")
        if (!bearerToken.isNullOrBlank()) {
            conn.setRequestProperty("Authorization", "Bearer $bearerToken")
        }
        return conn
    }

    private fun encodeSegment(segment: String): String =
        URLEncoder.encode(segment, Charsets.UTF_8.name()).replace("+", "%20")
}
