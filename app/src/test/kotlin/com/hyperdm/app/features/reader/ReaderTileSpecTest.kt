package com.hyperdm.app.features.reader

import com.hyperdm.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the Quick Settings tile contract the manifest integration must match. */
class ReaderTileSpecTest {

    @Test
    fun manifestSnippetDeclaresProtectedTileService() {
        val snippet = ReaderTileSpec.MANIFEST_SERVICE_SNIPPET
        assertTrue(snippet.contains("android:name=\"" + ReaderTileSpec.SERVICE_CLASS + "\""))
        assertTrue(snippet.contains("android:permission=\"" + ReaderTileSpec.SERVICE_PERMISSION + "\""))
        assertTrue(snippet.contains("<action android:name=\"" + ReaderTileSpec.TILE_ACTION + "\" />"))
        assertTrue(snippet.contains("android:name=\"" + ReaderTileSpec.META_TOGGLEABLE + "\""))
        assertTrue(snippet.contains("android:name=\"" + ReaderTileSpec.META_ACTIVE + "\""))
        assertTrue(snippet.contains("android:label=\"@string/w14_tile_read_aloud_label\""))
        assertTrue(snippet.contains("android:icon=\"@drawable/ic_w14_tile_read_aloud\""))
        // Exportable so SystemUI can bind, but only under the signature-level tile permission.
        assertTrue(snippet.contains("android:exported=\"true\""))
        assertTrue(ReaderTileSpec.SERVICE_PERMISSION.startsWith("android.permission."))
        assertEquals("android.service.quicksettings.action.QS_TILE", ReaderTileSpec.TILE_ACTION)
        assertFalse(snippet.contains("<uses-permission"))
    }

    @Test
    fun tileResourcesAreWired() {
        assertEquals(R.string.w14_tile_read_aloud_label, ReaderTileSpec.LABEL_RES)
        assertEquals(R.drawable.ic_w14_tile_read_aloud, ReaderTileSpec.ICON_RES)
    }

    @Test
    fun tileServiceClassIsInstantiableByThePlatform() {
        val declared = Class.forName(ReaderTileSpec.SERVICE_CLASS)
        assertTrue(android.service.quicksettings.TileService::class.java.isAssignableFrom(declared))
        assertTrue(java.lang.reflect.Modifier.isPublic(declared.modifiers))
        assertFalse(java.lang.reflect.Modifier.isAbstract(declared.modifiers))
    }
}
