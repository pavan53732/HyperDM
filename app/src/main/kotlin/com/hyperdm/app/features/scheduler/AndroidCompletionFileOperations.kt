package com.hyperdm.app.features.scheduler

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.hyperdm.downloads.DownloadJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Scoped-storage operations. The source is removed only after a successful move. */
class AndroidCompletionFileOperations(private val context: Context): CompletionFileOperations {
    override suspend fun rename(job:DownloadJob, newName:String):DownloadJob=withContext(Dispatchers.IO){
        val uri=Uri.parse(requireNotNull(job.publishedUri))
        val updated=runCatching {
            DocumentsContract.renameDocument(context.contentResolver,uri,newName)
        }.getOrNull()?.also { return@withContext job.copy(fileName=newName,publishedUri=it.toString(),updatedAt=System.currentTimeMillis()) }
        val values=ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME,newName) }
        if(context.contentResolver.update(uri,values,null,null)<=0)throw IOException("Rename is unavailable")
        job.copy(fileName=newName,updatedAt=System.currentTimeMillis())
    }

    override suspend fun move(job:DownloadJob,treeUri:String):DownloadJob=withContext(Dispatchers.IO){
        val source=Uri.parse(requireNotNull(job.publishedUri)); val tree=Uri.parse(treeUri)
        val parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
        val mime=context.contentResolver.getType(source)?:"application/octet-stream"
        val target=DocumentsContract.createDocument(context.contentResolver,parent,mime,job.fileName)
            ?:throw IOException("Destination is unavailable")
        try{
            val copied=context.contentResolver.openInputStream(source)?.use{input->
                context.contentResolver.openOutputStream(target,"wt")?.use{output->input.copyTo(output)}
            }?:throw IOException("Source or destination is unreadable")
            if(job.totalBytes>=0&&copied!=job.totalBytes)throw IOException("Move did not copy every byte")
            if(DocumentsContract.deleteDocument(context.contentResolver,source)) Unit
            else if(context.contentResolver.delete(source,null,null)<=0)throw IOException("Source could not be removed")
            job.copy(destination=treeUri,publishedUri=target.toString(),updatedAt=System.currentTimeMillis())
        }catch(e:Throwable){runCatching{DocumentsContract.deleteDocument(context.contentResolver,target)};throw e}
    }
}
