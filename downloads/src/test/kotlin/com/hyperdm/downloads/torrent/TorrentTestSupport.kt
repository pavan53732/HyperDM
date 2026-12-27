package com.hyperdm.downloads.torrent

internal val V1_A = "a".repeat(40)
internal val V1_B = "b".repeat(40)
internal val V1_C = "c".repeat(40)
internal val V2_A = "1".repeat(64)
internal val V2_B = "2".repeat(64)

internal fun sampleFile(
    index: Int = 0,
    path: String = "video.mp4",
    sizeBytes: Long = 1_000L,
    downloadedBytes: Long = 0L,
    priority: TorrentPriority = TorrentPriority.NORMAL,
): TorrentFileEntry = TorrentFileEntry(index, path, sizeBytes, downloadedBytes, priority)

internal fun sampleState(
    id: String = "job-1",
    infoHash: TorrentInfoHash = TorrentInfoHash(v1 = V1_A),
    displayName: String = "Sample Torrent",
    status: TorrentJobStatus = TorrentJobStatus.QUEUED,
    totalBytes: Long = 0L,
    downloadedBytes: Long = 0L,
    pieceCount: Int = 0,
    pieceSizeBytes: Long = 0L,
    files: List<TorrentFileEntry> = emptyList(),
    error: TorrentError? = null,
    addedAt: Long = 0L,
    updatedAt: Long = 0L,
): TorrentJobState = TorrentJobState(
    id = id,
    infoHash = infoHash,
    displayName = displayName,
    status = status,
    totalBytes = totalBytes,
    downloadedBytes = downloadedBytes,
    pieceCount = pieceCount,
    pieceSizeBytes = pieceSizeBytes,
    files = files,
    error = error,
    addedAt = addedAt,
    updatedAt = updatedAt,
)
