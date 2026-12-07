package com.hyperdm.media.hls

/** Shared HLS fixture texts and policies for the JVM tests. */
object HlsTestFixtures {

    val MASTER_URL = "https://cdn.example.com/hls/master.m3u8"
    val SAME_ORIGIN_POLICY = HlsSourcePolicy.sameOriginAs(MASTER_URL)

    val MASTER = """
        #EXTM3U
        #EXT-X-VERSION:6
        #EXT-X-INDEPENDENT-SEGMENTS
        #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401f,mp4a.40.2",FRAME-RATE=29.970
        video-360.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=1500000,AVERAGE-BANDWIDTH=1250000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2"
        video-720.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=3200000,RESOLUTION=1920x1080
        video-1080.m3u8
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud1",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="audio/en.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="sub1",NAME="EN subs",LANGUAGE="en",URI="subs/en.m3u8"
    """.trimIndent()

    val MEDIA_VOD = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:10
        #EXT-X-MEDIA-SEQUENCE:0
        #EXT-X-PLAYLIST-TYPE:VOD
        #EXTINF:9.009,
        seg-0.ts
        #EXTINF:9.009,
        seg-1.ts
        #EXTINF:6.006,
        seg-2.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    val MEDIA_LIVE = """
        #EXTM3U
        #EXT-X-TARGETDURATION:10
        #EXT-X-MEDIA-SEQUENCE:100
        #EXTINF:6.000,
        live-100.ts
        #EXTINF:6.000,
        live-101.ts
    """.trimIndent()

    val MEDIA_BYTERANGE = """
        #EXTM3U
        #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
        #EXT-X-TARGETDURATION:4
        #EXT-X-MEDIA-SEQUENCE:0
        #EXTINF:3.960,
        #EXT-X-BYTERANGE:500000
        file.mp4
        #EXTINF:3.960,
        #EXT-X-BYTERANGE:500100@500000
        file.mp4
        #EXT-X-ENDLIST
    """.trimIndent()

    val MEDIA_AES128 = """
        #EXTM3U
        #EXT-X-TARGETDURATION:10
        #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x9c7db8778570d05c3177c349fd9236aa
        #EXTINF:10.000,
        enc-0.ts
        #EXTINF:10.000,
        enc-1.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    val MEDIA_DRM = """
        #EXTM3U
        #EXT-X-TARGETDURATION:10
        #EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://license",KEYFORMAT="com.apple.streamingkeydelivery"
        #EXTINF:10.000,
        drm-0.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    val MASTER_SESSION_KEY_DRM = """
        #EXTM3U
        #EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI="skd://license",KEYFORMAT="com.apple.streamingkeydelivery"
        #EXT-X-STREAM-INF:BANDWIDTH=1500000
        video.m3u8
    """.trimIndent()

    val MASTER_CROSS_ORIGIN = """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=1500000
        https://other.example.net/hls/video.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=800000
        https://cdn.example.com/hls/video-360.m3u8
    """.trimIndent()
}
