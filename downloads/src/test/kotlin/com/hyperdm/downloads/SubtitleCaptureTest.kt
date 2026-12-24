package com.hyperdm.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleCaptureTest {
    @Test fun detects() { assertTrue(SubtitleCapture.isSubtitle("a.srt")) }
    @Test fun companionName() { assertEquals("video.srt", SubtitleCapture.companionFileName("video.mp4", "srt")) }
}
