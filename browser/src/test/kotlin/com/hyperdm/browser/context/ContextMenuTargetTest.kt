package com.hyperdm.browser.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextMenuTargetTest {

    private val link = "https://example.com/article"
    private val media = "https://cdn.example.com/clip.mp4"
    private val image = "https://cdn.example.com/photo.jpg"

    private fun ContextMenuTarget.actionIds(): List<ContextMenuActionId> = actions().map { it.id }

    // --------------------------------------------------------------- per-kind action lists

    @Test
    fun `link-only target yields exactly the seven link actions`() {
        val target = ContextMenuTarget(kind = ContextMenuTargetKind.LINK, linkUri = link)

        val actions = target.actions()

        assertEquals(7, actions.size)
        assertEquals(
            listOf(
                ContextMenuActionId.DOWNLOAD,
                ContextMenuActionId.OPEN_IN_EDITOR,
                ContextMenuActionId.OPEN_IN_NEW_TAB,
                ContextMenuActionId.OPEN_IN_BACKGROUND_TAB,
                ContextMenuActionId.OPEN_IN_INCOGNITO_TAB,
                ContextMenuActionId.COPY_LINK,
                ContextMenuActionId.SHARE_LINK,
            ),
            actions.map { it.id },
        )
        assertTrue(actions.all { it.uri == link })
    }

    @Test
    fun `video target additionally yields preview`() {
        val target = ContextMenuTarget(
            kind = ContextMenuTargetKind.VIDEO,
            linkUri = link,
            mediaUri = media,
        )

        assertEquals(
            listOf(
                ContextMenuActionId.DOWNLOAD,
                ContextMenuActionId.OPEN_IN_EDITOR,
                ContextMenuActionId.OPEN_IN_NEW_TAB,
                ContextMenuActionId.OPEN_IN_BACKGROUND_TAB,
                ContextMenuActionId.OPEN_IN_INCOGNITO_TAB,
                ContextMenuActionId.COPY_LINK,
                ContextMenuActionId.SHARE_LINK,
                ContextMenuActionId.PREVIEW,
            ),
            target.actionIds(),
        )
        assertEquals(media, target.actions().first { it.id == ContextMenuActionId.PREVIEW }.uri)
    }

    @Test
    fun `image target additionally yields preview and download image`() {
        val target = ContextMenuTarget(
            kind = ContextMenuTargetKind.IMAGE,
            linkUri = link,
            mediaUri = image,
        )

        assertEquals(
            listOf(
                ContextMenuActionId.DOWNLOAD,
                ContextMenuActionId.OPEN_IN_EDITOR,
                ContextMenuActionId.OPEN_IN_NEW_TAB,
                ContextMenuActionId.OPEN_IN_BACKGROUND_TAB,
                ContextMenuActionId.OPEN_IN_INCOGNITO_TAB,
                ContextMenuActionId.COPY_LINK,
                ContextMenuActionId.SHARE_LINK,
                ContextMenuActionId.PREVIEW,
                ContextMenuActionId.DOWNLOAD_IMAGE,
            ),
            target.actionIds(),
        )
        val actions = target.actions()
        assertEquals(image, actions.first { it.id == ContextMenuActionId.PREVIEW }.uri)
        assertEquals(image, actions.first { it.id == ContextMenuActionId.DOWNLOAD_IMAGE }.uri)
    }

    @Test
    fun `audio target previews but never offers download image`() {
        val target = ContextMenuTarget(
            kind = ContextMenuTargetKind.AUDIO,
            mediaUri = "https://cdn.example.com/track.m4a",
        )

        assertEquals(
            listOf(
                ContextMenuActionId.DOWNLOAD,
                ContextMenuActionId.OPEN_IN_EDITOR,
                ContextMenuActionId.PREVIEW,
            ),
            target.actionIds(),
        )
    }

    // --------------------------------------------------------------------- empty targets

    @Test
    fun `target with neither link nor source yields no actions`() {
        assertTrue(ContextMenuTarget().actions().isEmpty())
        assertTrue(ContextMenuTarget(kind = ContextMenuTargetKind.IMAGE).actions().isEmpty())
        assertTrue(
            ContextMenuTarget(
                kind = ContextMenuTargetKind.LINK,
                linkUri = "",
                mediaUri = "",
            ).actions().isEmpty(),
        )
    }

    // ---------------------------------------------------------------- ordering and URIs

    @Test
    fun `action order is the documented order`() {
        val target = ContextMenuTarget(
            kind = ContextMenuTargetKind.IMAGE,
            linkUri = link,
            mediaUri = image,
        )

        assertEquals(
            listOf(
                "download",
                "open_in_editor",
                "open_in_new_tab",
                "open_in_background_tab",
                "open_in_incognito_tab",
                "copy_link",
                "share_link",
                "preview",
                "download_image",
            ),
            target.actions().map { it.id.id },
        )
    }

    @Test
    fun `download prefers the media source for media kinds and the link otherwise`() {
        fun downloadUri(target: ContextMenuTarget): String? =
            target.actions().firstOrNull { it.id == ContextMenuActionId.DOWNLOAD }?.uri

        assertEquals(
            media,
            downloadUri(ContextMenuTarget(kind = ContextMenuTargetKind.VIDEO, linkUri = link, mediaUri = media)),
        )
        assertEquals(
            link,
            downloadUri(ContextMenuTarget(kind = ContextMenuTargetKind.LINK, linkUri = link)),
        )
        // A media element without a source still downloads the link it sits inside.
        assertEquals(
            link,
            downloadUri(ContextMenuTarget(kind = ContextMenuTargetKind.IMAGE, linkUri = link)),
        )
    }

    @Test
    fun `link rows carry the link and media rows carry the media source`() {
        val target = ContextMenuTarget(
            kind = ContextMenuTargetKind.VIDEO,
            linkUri = link,
            mediaUri = media,
        )

        val actions = target.actions()
        val linkRows = setOf(
            ContextMenuActionId.OPEN_IN_NEW_TAB,
            ContextMenuActionId.OPEN_IN_BACKGROUND_TAB,
            ContextMenuActionId.OPEN_IN_INCOGNITO_TAB,
            ContextMenuActionId.COPY_LINK,
            ContextMenuActionId.SHARE_LINK,
        )
        actions.filter { it.id in linkRows }.forEach { assertEquals(link, it.uri) }
        assertEquals(media, actions.first { it.id == ContextMenuActionId.DOWNLOAD }.uri)
        assertEquals(media, actions.first { it.id == ContextMenuActionId.OPEN_IN_EDITOR }.uri)
    }

    @Test
    fun `target keeps the descriptive attributes it was given`() {
        val target = ContextMenuTarget(
            kind = ContextMenuTargetKind.IMAGE,
            linkUri = link,
            mediaUri = image,
            title = "A photo",
            altText = "Sunset",
            linkText = "Open the gallery",
        )

        assertEquals("A photo", target.title)
        assertEquals("Sunset", target.altText)
        assertEquals("Open the gallery", target.linkText)
        assertTrue(target.hasLink)
        assertTrue(target.hasMedia)
    }

    @Test
    fun `toString never contains a raw uri`() {
        val target = ContextMenuTarget(
            kind = ContextMenuTargetKind.VIDEO,
            linkUri = link,
            mediaUri = media,
        )

        val rendered = listOf(target.toString()) + target.actions().map { it.toString() }
        rendered.forEach { row ->
            assertFalse(row.contains(link))
            assertFalse(row.contains(media))
        }
    }

    @Test
    fun `action ids are stable strings`() {
        assertEquals(
            listOf(
                "download",
                "open_in_new_tab",
                "open_in_background_tab",
                "open_in_incognito_tab",
                "copy_link",
                "share_link",
                "preview",
                "download_image",
                "open_in_editor",
            ),
            ContextMenuActionId.entries.map { it.id },
        )
        ContextMenuActionId.entries.forEach {
            assertEquals(it, ContextMenuActionId.fromId(it.id))
        }
        assertEquals(null, ContextMenuActionId.fromId("no_such_action"))
    }
}
