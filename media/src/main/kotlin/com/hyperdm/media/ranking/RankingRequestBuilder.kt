package com.hyperdm.media.ranking

/** An OpenAI-compatible chat completion request built from ranking inputs. */
data class ModelRequest(
    val modelId: String,
    val userContent: String,
    val jsonBody: String,
)

/**
 * Builds the model request body from a candidate snapshot plus the minimal metadata summary.
 *
 * Privacy: the payload contains only candidate opaque IDs and the fixed [CandidateRankingMetadata]
 * fields (stream type, duration, quality count, playback association). It never includes URLs, page
 * text, cookies, headers, tokens, or any other candidate field. Metadata for IDs outside the
 * snapshot is dropped.
 */
class RankingRequestBuilder {

    private val instruction =
        "Reorder the given candidate IDs so the most likely main video of the page comes first. " +
            "Reply with a single raw JSON object of the form {\"rankedCandidateIds\":[\"...\"]} and nothing else."

    fun build(
        modelId: String,
        snapshot: CandidateSnapshot,
        metadata: Map<String, CandidateRankingMetadata> = emptyMap(),
    ): ModelRequest {
        val ids = snapshot.candidateIds.joinToString(",") { "\"${escape(it)}\"" }
        val knownIds = snapshot.candidateIds.toSet()
        val meta = metadata.values
            .filter { it.candidateId in knownIds }
            .joinToString(",") { m ->
                buildString {
                    append("{\"candidateId\":\"").append(escape(m.candidateId)).append("\"")
                    m.streamType?.let { append(",\"streamType\":\"").append(escape(it)).append("\"") }
                    m.durationMs?.let { append(",\"durationMs\":").append(it) }
                    m.qualityCount?.let { append(",\"qualityCount\":").append(it) }
                    m.playbackAssociated?.let { append(",\"playbackAssociated\":").append(it) }
                    append('}')
                }
            }
        val payload = buildString {
            append("{\"candidateIds\":[").append(ids).append("]")
            if (meta.isNotEmpty()) append(",\"metadata\":[").append(meta).append("]")
            append('}')
        }
        val content = "$instruction\n$payload"
        val body = buildString {
            append("{\"model\":\"").append(escape(modelId)).append("\",")
            append("\"messages\":[{\"role\":\"user\",\"content\":\"").append(escape(content)).append("\"}]}")
        }
        return ModelRequest(modelId, content, body)
    }

    private fun escape(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
    }
}
