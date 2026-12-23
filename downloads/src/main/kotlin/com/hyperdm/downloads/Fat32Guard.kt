package com.hyperdm.downloads

/**
 * FAT32 cannot store a single file larger than 4 GiB minus 1 byte. Pure, JVM-testable.
 */
object Fat32Guard {
    const val FAT32_MAX_FILE_BYTES = 4L * 1024L * 1024L * 1024L - 1L

    fun exceedsFat32Limit(sizeBytes: Long): Boolean = sizeBytes > FAT32_MAX_FILE_BYTES

    fun errorMessage(sizeBytes: Long): String? =
        if (exceedsFat32Limit(sizeBytes))
            "File is larger than 4 GB and cannot be saved on FAT32 storage."
        else null
}
