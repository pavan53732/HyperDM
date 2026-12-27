package com.hyperdm.testing.torrent

/**
 * Ready-made synthetic torrent fixtures for instrumentation tests.
 *
 * Every fixture is generated in code from fixed seeds and points only at loopback
 * trackers (`127.0.0.1`) that no test process listens on unless it starts a
 * [LoopbackTrackerServer]. No real trackers, media URLs or credentials are included.
 *
 * These fixtures live in `:testing`, which is attached with `androidTestImplementation`
 * only and never enters production APKs.
 */
object TorrentFixtures {
    const val DEFAULT_SINGLE_NAME = "hyperdm-sample.bin"
    const val DEFAULT_MULTI_NAME = "hyperdm-sample"

    /** Default single-file payload size: 40,000 bytes -> 3 pieces at the 16 KiB piece length. */
    const val DEFAULT_SINGLE_SIZE = 40_000

    const val SEED_SINGLE = 0x11_09_01L
    const val SEED_README = 0x11_09_02L
    const val SEED_CLIP = 0x11_09_03L
    const val SEED_TOP = 0x11_09_04L

    /** Loopback-only placeholder trackers; tests replace these with a live fixture server URL. */
    const val SYNTHETIC_ANNOUNCE_URL = "http://127.0.0.1:45999/announce"
    const val SYNTHETIC_ANNOUNCE_URL_2 = "http://127.0.0.1:45998/announce"
    const val SYNTHETIC_UDP_ANNOUNCE_URL = "udp://127.0.0.1:45997/announce"

    const val DEFAULT_COMMENT = "HyperDM synthetic torrent fixture (loopback only)"
    const val DEFAULT_CREATED_BY = "HyperDM :testing synthetic torrent builder"

    /** Fixed synthetic timestamp (2023-11-14T22:13:20Z) so fixture bytes never depend on the clock. */
    const val DEFAULT_CREATION_DATE = 1_700_000_000L

    /**
     * Three synthetic files spanning piece boundaries at the default 16 KiB piece
     * length (20,000 + 32,768 + 4,096 = 56,864 bytes -> 4 v1 pieces over the
     * concatenated stream):
     *  - `notes/readme.txt` (20,000 bytes: 16,384 in piece 0, 3,616 in piece 1)
     *  - `media/clip.bin` (32,768 bytes: starts inside piece 1, ends inside piece 3)
     *  - `top-level.bin` (4,096 bytes: tail of piece 3, which is zero-padded)
     */
    fun defaultFiles(): List<TorrentFixtureFile> = listOf(
        TorrentFixtureFile(
            path = listOf("notes", "readme.txt"),
            data = SyntheticTorrentContent.bytes(20_000, SEED_README),
            seed = SEED_README,
        ),
        TorrentFixtureFile(
            path = listOf("media", "clip.bin"),
            data = SyntheticTorrentContent.bytes(32_768, SEED_CLIP),
            seed = SEED_CLIP,
        ),
        TorrentFixtureFile(
            path = listOf("top-level.bin"),
            data = SyntheticTorrentContent.bytes(4_096, SEED_TOP),
            seed = SEED_TOP,
        ),
    )

    /** One tier with two loopback HTTP trackers (both synthetic). */
    fun defaultAnnounceList(): List<List<String>> =
        listOf(listOf(SYNTHETIC_ANNOUNCE_URL, SYNTHETIC_ANNOUNCE_URL_2))

    /** Single-file v1 (SHA-1) fixture with `announce` and a one-tier `announce-list`. */
    fun defaultSingleFile(): TorrentFixture =
        TorrentFixtureBuilder.singleFile(
            announce = SYNTHETIC_ANNOUNCE_URL,
            announceList = defaultAnnounceList(),
        ).build()

    /** Multi-file v1 (SHA-1) fixture with `announce` and a one-tier `announce-list`. */
    fun defaultMultiFile(): TorrentFixture =
        TorrentFixtureBuilder.multiFile(
            announce = SYNTHETIC_ANNOUNCE_URL,
            announceList = defaultAnnounceList(),
        ).build()

    /** Single-file v2 (BEP 52) fixture. */
    fun defaultV2SingleFile(): TorrentFixture =
        TorrentFixtureBuilder.singleFile(
            hashVersion = TorrentHashVersion.V2,
            announce = SYNTHETIC_ANNOUNCE_URL,
            announceList = defaultAnnounceList(),
        ).build()

    /** Multi-file v2 (BEP 52) fixture; two of its three files carry `piece layers`. */
    fun defaultV2MultiFile(): TorrentFixture =
        TorrentFixtureBuilder.multiFile(
            hashVersion = TorrentHashVersion.V2,
            announce = SYNTHETIC_ANNOUNCE_URL,
            announceList = defaultAnnounceList(),
        ).build()

    /** Single-file hybrid (v1 + v2) fixture. */
    fun defaultHybridSingleFile(): TorrentFixture =
        TorrentFixtureBuilder.singleFile(
            hashVersion = TorrentHashVersion.HYBRID,
            announce = SYNTHETIC_ANNOUNCE_URL,
            announceList = defaultAnnounceList(),
        ).build()

    /** Multi-file hybrid (v1 + v2) fixture. */
    fun defaultHybridMultiFile(): TorrentFixture =
        TorrentFixtureBuilder.multiFile(
            hashVersion = TorrentHashVersion.HYBRID,
            announce = SYNTHETIC_ANNOUNCE_URL,
            announceList = defaultAnnounceList(),
        ).build()
}
