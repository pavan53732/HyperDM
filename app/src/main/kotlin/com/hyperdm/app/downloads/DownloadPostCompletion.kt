package com.hyperdm.app.downloads

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.hyperdm.downloads.AutomationNaming
import com.hyperdm.downloads.DownloadJob
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies post-completion automation to a finished download (2.19.5, 2.19.6):
 * move the published file into the chosen SAF folder (global option or per-download editor
 * chip), rename with a prefix, map the extension, and optionally remove the list entry.
 *
 * Everything runs through the ContentResolver, so both MediaStore and SAF publications work.
 * A failure leaves the finished download untouched in its original place.
 */
@Singleton
class DownloadPostCompletion @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: DownloadAutomationStore,
) {

    /**
     * Runs the automation for [job]. Returns true when the job's list entry should be removed
     * afterwards (move or automation finished and the user asked to remove the link).
     */
    suspend fun handle(job: DownloadJob): Boolean = withContext(Dispatchers.IO) {
        val settings = store.settings.value
        val perJobMove = store.consumeJobForMove(job.id)
        if (!settings.active && !perJobMove) return@withContext false
        val source = job.publishedUri?.let(Uri::parse) ?: return@withContext false

        val renamed = AutomationNaming.finalName(job.fileName, settings.renamePrefix, settings.extension)
        // The editor's per-download chip uses the automation folder even when the global move
        // switch is off; without a folder there is nowhere to move to.
        val tree = settings.moveTreeUri?.let(Uri::parse)?.takeIf { settings.moveEnabled || perJobMove }
        val done = if (tree != null) {
            moveToTree(source, tree, renamed)
        } else if (renamed != job.fileName) {
            renameInPlace(source, renamed)
        } else {
            true
        }
        done && settings.removeLink && tree != null
    }

    /** Copies [source] into the SAF [tree] as [name], then deletes the original if possible. */
    private fun moveToTree(source: Uri, tree: Uri, name: String): Boolean = runCatching {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree),
        )
        val mime = resolver.getType(source) ?: "application/octet-stream"
        val created = DocumentsContract.createDocument(resolver, parent, mime, name) ?: return false
        resolver.openInputStream(source)?.use { input ->
            resolver.openOutputStream(created)?.use { output -> input.copyTo(output) }
        } ?: return false
        // Delete the original after the copy succeeded. Some providers refuse deletion;
        // the moved copy is kept and the original stays, so no data is lost.
        runCatching { DocumentsContract.deleteDocument(resolver, source) }
            .recoverCatching { resolver.delete(source, null, null) }
        true
    }.getOrDefault(false)

    /** Renames a SAF document in place; other URI kinds keep their name. */
    private fun renameInPlace(source: Uri, name: String): Boolean = runCatching {
        if (DocumentsContract.isDocumentUri(context, source)) {
            DocumentsContract.renameDocument(context.contentResolver, source, name) != null
        } else {
            false
        }
    }.getOrDefault(false)
}
