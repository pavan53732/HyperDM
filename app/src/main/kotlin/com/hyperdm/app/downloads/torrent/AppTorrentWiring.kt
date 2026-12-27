package com.hyperdm.app.downloads.torrent

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.hyperdm.downloads.torrent.TorrentAutoSave
import com.hyperdm.downloads.torrent.TorrentAutoSaveNaming
import com.hyperdm.downloads.torrent.TorrentAutoSavePolicy
import com.hyperdm.downloads.torrent.TorrentError
import com.hyperdm.downloads.torrent.TorrentErrorCode
import com.hyperdm.downloads.torrent.TorrentInfoHash
import com.hyperdm.downloads.torrent.TorrentMetainfoSink
import com.hyperdm.downloads.torrent.TorrentMetainfoSinkResult
import com.hyperdm.downloads.torrent.TorrentSaveDirectoryResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Wave 11 app-side wiring for the real torrent engine (H3,
 * `com.frostwire:jlibtorrent-android:2.1.3.5`).
 *
 * Torrent payload files are written into HyperDM's app-private storage under
 * `filesDir/torrents/`. A null or blank identifier (the UI's default download folder) maps to
 * `torrents/default`; any other identifier — including a SAF `content://` tree URI picked in the
 * UI — maps to its own deterministic sub-folder derived from a SHA-256 of the identifier, so
 * every folder choice keeps its files separate and resumable without ever trusting the
 * identifier as a path. Identifiers and resolved paths are never logged.
 *
 * SAF folders the user picked are honoured for `.torrent` auto-save by
 * [AppTorrentMetainfoSink], which writes through `ContentResolver`.
 */
class AppTorrentSaveDirectories(context: Context) : TorrentSaveDirectoryResolver {
    private val root = File(context.filesDir, ROOT_DIR_NAME)

    override fun resolve(identifier: String?): File? {
        val key = identifier?.trim().orEmpty()
        val name = if (key.isEmpty() || key == DEFAULT_KEY) {
            DEFAULT_KEY
        } else {
            FOLDER_PREFIX + shortHash(key)
        }
        val directory = File(root, name)
        val ready = directory.isDirectory || directory.mkdirs()
        return directory.takeIf { ready && it.isDirectory && it.canWrite() }
    }

    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(HASH_BYTES).joinToString("") { byte -> "%02x".format(byte) }
    }

    private companion object {
        const val ROOT_DIR_NAME = "torrents"
        const val DEFAULT_KEY = "default"
        const val FOLDER_PREFIX = "folder-"
        const val HASH_BYTES = 8
    }
}

/**
 * `.torrent` auto-save sink (2.10.7) for the app: SAF tree URIs (`content://…`) are written
 * through `ContentResolver`; `file:` URIs and absolute local paths keep using
 * [TorrentAutoSave]. Auto-save stays off unless [TorrentAutoSavePolicy.isActive], and every
 * failure is returned as a typed [TorrentMetainfoSinkResult.Failed] so the transfer is never
 * affected. Neither the metainfo bytes nor the folder URI are logged.
 */
class AppTorrentMetainfoSink(
    context: Context,
    private val localSink: TorrentMetainfoSink = TorrentAutoSave(),
) : TorrentMetainfoSink {
    private val appContext = context.applicationContext

    override suspend fun save(
        suggestedFileName: String,
        infoHash: TorrentInfoHash,
        torrentBytes: ByteArray,
        policy: TorrentAutoSavePolicy,
    ): TorrentMetainfoSinkResult {
        if (!policy.isActive) return TorrentMetainfoSinkResult.Disabled
        val folderUri = policy.folderUri?.trim().orEmpty()
        if (folderUri.isEmpty()) return TorrentMetainfoSinkResult.Disabled
        if (!folderUri.startsWith(SAF_SCHEME, ignoreCase = true)) {
            return localSink.save(suggestedFileName, infoHash, torrentBytes, policy)
        }
        if (torrentBytes.isEmpty()) {
            return TorrentMetainfoSinkResult.Failed(
                TorrentError(TorrentErrorCode.INVALID_TORRENT_FILE, "Torrent metadata is empty."),
            )
        }
        if (torrentBytes.size > TorrentAutoSave.MAX_TORRENT_BYTES) {
            return TorrentMetainfoSinkResult.Failed(
                TorrentError(TorrentErrorCode.INVALID_TORRENT_FILE, "Torrent metadata is too large to auto-save."),
            )
        }
        val fileName = TorrentAutoSaveNaming.sanitize(suggestedFileName, infoHash)
        return withContext(Dispatchers.IO) {
            try {
                writeToTree(folderUri, fileName, torrentBytes)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                TorrentMetainfoSinkResult.Failed(
                    TorrentError(TorrentErrorCode.PERMISSION_DENIED, "The auto-save folder cannot be written."),
                )
            } catch (_: IOException) {
                TorrentMetainfoSinkResult.Failed(
                    TorrentError(
                        TorrentErrorCode.STORAGE_ERROR,
                        "The torrent file could not be saved.",
                        retryable = true,
                    ),
                )
            } catch (_: IllegalArgumentException) {
                TorrentMetainfoSinkResult.Failed(
                    TorrentError(TorrentErrorCode.STORAGE_ERROR, "The auto-save folder is not available."),
                )
            }
        }
    }

    private fun writeToTree(folderUri: String, fileName: String, bytes: ByteArray): TorrentMetainfoSinkResult {
        val resolver = appContext.contentResolver
        val treeUri = Uri.parse(folderUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        // DocumentsProviders never overwrite on create: a duplicate display name receives a
        // unique name from the provider, which matches the KEEP_BOTH conflict policy.
        val document = DocumentsContract.createDocument(
            resolver,
            parent,
            TORRENT_MIME_TYPE,
            fileName,
        ) ?: return storageError()
        try {
            val stream = resolver.openOutputStream(document, "w")
                ?: throw IOException("No output stream for the document")
            stream.use { output ->
                output.write(bytes)
                output.flush()
            }
        } catch (error: IOException) {
            runCatching { DocumentsContract.deleteDocument(resolver, document) }
            throw error
        } catch (error: SecurityException) {
            runCatching { DocumentsContract.deleteDocument(resolver, document) }
            throw error
        }
        return TorrentMetainfoSinkResult.Saved
    }

    private fun storageError(): TorrentMetainfoSinkResult = TorrentMetainfoSinkResult.Failed(
        TorrentError(
            TorrentErrorCode.STORAGE_ERROR,
            "The torrent file could not be saved.",
            retryable = true,
        ),
    )

    private companion object {
        const val SAF_SCHEME = "content://"
        const val TORRENT_MIME_TYPE = "application/x-bittorrent"
    }
}
