package com.hyperdm.app.features.scheduler

/** Pending post-actions and the last successfully returned provider-operation URI. */
data class CompletionProgress(val stage: Stage = Stage.Waiting, val publishedUri: String? = null) {
    enum class Stage { Waiting, Renamed, Moved }
}

data class PendingCompletionRequest(
    val id: String,
    val options: CompletionAutomationOptions,
    val progress: CompletionProgress = CompletionProgress(),
)

/** Delimiter storage stays local; no URL, credential, or file content is encoded here. */
internal object CompletionRequestCodec {
    fun encode(request: PendingCompletionRequest): String = listOf(
        request.id, request.options.renameTo.orEmpty(), request.options.moveToTreeUri.orEmpty(),
        request.options.removeLink.toString(), request.progress.stage.name,
        request.progress.publishedUri.orEmpty(),
    ).joinToString("|")

    fun decode(value: String): PendingCompletionRequest? {
        val fields = value.split('|')
        if (fields.size != 6 || fields[0].isBlank()) return null
        val removeLink = fields[3].toBooleanStrictOrNull() ?: return null
        val stage = runCatching { CompletionProgress.Stage.valueOf(fields[4]) }.getOrNull() ?: return null
        if ((stage != CompletionProgress.Stage.Waiting) != fields[5].isNotBlank()) return null
        return PendingCompletionRequest(
            fields[0],
            CompletionAutomationOptions(fields[1].ifBlank { null }, fields[2].ifBlank { null }, removeLink),
            CompletionProgress(stage, fields[5].ifBlank { null }),
        )
    }
}
