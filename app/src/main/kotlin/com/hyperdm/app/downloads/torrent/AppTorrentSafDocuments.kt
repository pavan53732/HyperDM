package com.hyperdm.app.downloads.torrent

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.hyperdm.downloads.torrent.TorrentSafDocuments
import java.io.OutputStream

/**
 * SAF implementation of [TorrentSafDocuments] for payload publishing (W11-11).
 * Blocking: only called from TorrentSafPublisher on its IO dispatcher. Never logs URIs or names.
 * Exceptions are intentionally left to propagate: the publisher maps SecurityException ->
 * PERMISSION_DENIED, IOException -> STORAGE_ERROR(retryable), IllegalArgumentException ->
 * STORAGE_ERROR(non-retryable).
 */
class AppTorrentSafDocuments(context: Context) : TorrentSafDocuments {
    private val appContext = context.applicationContext

    private fun parentDocumentUri(treeUri: String): Uri {
        val tree = Uri.parse(treeUri)
        return DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
    }

    override fun createDocument(treeUri: String, mimeType: String, displayName: String): String? {
        val parent = parentDocumentUri(treeUri)
        return DocumentsContract.createDocument(
            appContext.contentResolver,
            parent,
            mimeType,
            displayName,
        )?.toString()
    }

    override fun openOutputStream(documentUri: String): OutputStream? =
        appContext.contentResolver.openOutputStream(Uri.parse(documentUri), "w")

    override fun deleteDocument(documentUri: String): Boolean =
        runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, Uri.parse(documentUri)) }
            .getOrDefault(false)

    override fun findDocument(treeUri: String, displayName: String): String? {
        val tree = Uri.parse(treeUri)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        val resolver = appContext.contentResolver
        resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getString(0) ?: continue
                if (cursor.getString(1) == displayName) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, documentId).toString()
                }
            }
        }
        return null
    }
}
