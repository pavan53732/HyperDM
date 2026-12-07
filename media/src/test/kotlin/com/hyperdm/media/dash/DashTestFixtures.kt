package com.hyperdm.media.dash

/** Shared DASH fixture texts and policies for the JVM tests. */
object DashTestFixtures {

    val MPD_URL = "https://cdn.example.com/dash/master.mpd"
    val SAME_ORIGIN_POLICY = DashSourcePolicy.sameOriginAs(MPD_URL)

    /** VOD with a SegmentList, two video representations, ranges, and an init segment. */
    val MPD_SEGMENT_LIST = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"
             mediaPresentationDuration="PT24S" minBufferTime="PT1.5S"
             profiles="urn:mpeg:dash:profile:isoff-on-demand:2011">
          <Period id="p0" start="PT0S" duration="PT24S">
            <AdaptationSet id="a0" contentType="video" mimeType="video/mp4"
                           codecs="avc1.4d401f" segmentAlignment="true">
              <Representation id="v720" bandwidth="1500000" width="1280" height="720">
                <SegmentList>
                  <Initialization sourceURL="init.mp4" range="0-719"/>
                  <SegmentURL media="seg-0.m4s" mediaRange="720-2000"/>
                  <SegmentURL media="seg-1.m4s" mediaRange="2001-3300"/>
                  <SegmentURL media="seg-2.m4s" mediaRange="3301-4500"/>
                </SegmentList>
              </Representation>
              <Representation id="v360" bandwidth="800000" width="640" height="360">
                <SegmentList>
                  <Initialization sourceURL="init-360.mp4" range="0-719"/>
                  <SegmentURL media="seg-360-0.m4s"/>
                  <SegmentURL media="seg-360-1.m4s"/>
                  <SegmentURL media="seg-360-2.m4s"/>
                </SegmentList>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** VOD using a SegmentTemplate with explicit duration and `${'$'}RepresentationID${'$'}` init. */
    val MPD_TEMPLATE_DURATION = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static" mediaPresentationDuration="PT12S">
          <Period duration="PT12S">
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.42E01E">
              <Representation id="v1" bandwidth="1000000" width="1280" height="720">
                <SegmentTemplate media="chunk_${'$'}Number${'$'}.m4s"
                                 initialization="init_${'$'}RepresentationID${'$'}.mp4"
                                 startNumber="1" duration="PT4S"/>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** VOD using a SegmentTemplate with a SegmentTimeline. */
    val MPD_TEMPLATE_TIMELINE = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static">
          <Period>
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.42E01E">
              <Representation id="v1" bandwidth="1000000" width="1280" height="720">
                <SegmentTemplate media="chunk_${'$'}Number${'$'}.m4s" startNumber="0">
                  <SegmentTimeline>
                    <S t="0" d="4000" r="1"/>
                    <S d="3000"/>
                  </SegmentTimeline>
                </SegmentTemplate>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** VOD with a BaseURL chain and an audio adaptation set alongside video. */
    val MPD_BASEURL_AUDIO = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static" mediaPresentationDuration="PT10S">
          <BaseURL>media/</BaseURL>
          <Period>
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.4d401f">
              <Representation id="v" bandwidth="900000" width="1280" height="720">
                <SegmentList>
                  <SegmentURL media="v-0.m4s"/>
                  <SegmentURL media="v-1.m4s"/>
                </SegmentList>
              </Representation>
            </AdaptationSet>
            <AdaptationSet contentType="audio" mimeType="audio/mp4" codecs="mp4a.40.2" lang="en">
              <Representation id="a" bandwidth="128000">
                <SegmentList>
                  <SegmentURL media="a-0.m4s"/>
                  <SegmentURL media="a-1.m4s"/>
                </SegmentList>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** Dynamic (live) MPD. */
    val MPD_DYNAMIC = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="dynamic" availabilityStartTime="2026-01-01T00:00:00Z">
          <Period>
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.4d401f">
              <Representation id="v" bandwidth="900000" height="720" width="1280">
                <SegmentTemplate media="chunk_${'$'}Number${'$'}.m4s" startNumber="42" duration="PT4S"/>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** Two periods — unsupported complexity. */
    val MPD_MULTI_PERIOD = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static">
          <Period duration="PT10S">
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.42E01E">
              <Representation id="v1" bandwidth="900000" height="720" width="1280">
                <SegmentList><SegmentURL media="a-0.m4s"/></SegmentList>
              </Representation>
            </AdaptationSet>
          </Period>
          <Period duration="PT10S">
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.42E01E">
              <Representation id="v2" bandwidth="900000" height="720" width="1280">
                <SegmentList><SegmentURL media="b-0.m4s"/></SegmentList>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** ContentProtection declared on the adaptation set. */
    val MPD_CONTENT_PROTECTION = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static">
          <Period>
            <AdaptationSet contentType="video" mimeType="video/mp4">
              <ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc"/>
              <Representation id="v1" bandwidth="1000000" height="720" width="1280">
                <SegmentList>
                  <Initialization sourceURL="init.mp4"/>
                  <SegmentURL media="seg-0.m4s"/>
                </SegmentList>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** Cross-origin segment references (unauthorized under the same-origin policy). */
    val MPD_CROSS_ORIGIN = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static">
          <Period>
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.42E01E">
              <Representation id="v1" bandwidth="1000000" height="720" width="1280">
                <SegmentList>
                  <SegmentURL media="https://evil.example.net/seg.m4s"/>
                </SegmentList>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** A template without duration or timeline — no usable numbering. */
    val MPD_TEMPLATE_NO_NUMBERING = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static">
          <Period>
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.42E01E">
              <Representation id="v1" bandwidth="1000000" height="720" width="1280">
                <SegmentTemplate media="chunk_${'$'}Number${'$'}.m4s"/>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** A SegmentList with no SegmentURL children. */
    val MPD_EMPTY_SEGMENT_LIST = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static">
          <Period>
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.42E01E">
              <Representation id="v1" bandwidth="1000000" height="720" width="1280">
                <SegmentList/>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** A representation with an unsupported codec family. */
    val MPD_UNSUPPORTED_CODEC = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static" mediaPresentationDuration="PT8S">
          <Period duration="PT8S">
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.4d401f">
              <Representation id="v1" bandwidth="1000000" height="720" width="1280">
                <SegmentTemplate media="chunk_${'$'}Number${'$'}.m4s" startNumber="1" duration="PT4S"/>
              </Representation>
            </AdaptationSet>
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.4d401f,wibble.1">
              <Representation id="v2" bandwidth="2000000" height="1080" width="1920">
                <SegmentTemplate media="chunk2_${'$'}Number${'$'}.m4s" startNumber="1" duration="PT4S"/>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** Segment template with `${'$'}Bandwidth${'$'}` and `$$` in its media template. */
    val MPD_TEMPLATE_BANDWIDTH = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static" mediaPresentationDuration="PT4S">
          <Period duration="PT4S">
            <AdaptationSet contentType="video" mimeType="video/mp4" codecs="avc1.42E01E">
              <Representation id="v1" bandwidth="1000000" height="720" width="1280">
                <SegmentTemplate media="bw_${'$'}Bandwidth${'$'}_$$.m4s" startNumber="7" duration="PT4S"/>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    /** Not XML at all. */
    val NOT_XML = "this is not an MPD"

    /** Valid XML with the wrong root element. */
    val WRONG_ROOT = """<?xml version="1.0"?><html><body>nope</body></html>"""

    /** XML with a DOCTYPE declaration (must be rejected by the hardened parser). */
    val DOCTYPE_MPD = """
        <?xml version="1.0"?>
        <!DOCTYPE MPD [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
        <MPD type="static"><Period><AdaptationSet contentType="video">
          <Representation id="v" bandwidth="10"><SegmentList><SegmentURL media="&xxe;"/></SegmentList></Representation>
        </AdaptationSet></Period></MPD>
    """.trimIndent()
}
