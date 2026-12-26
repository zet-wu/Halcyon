package com.ella.music.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerArtworkStateTest {
    @Test fun retainOnlyDuringResolutionOrDecode() {
        assertEquals("A", artworkFrame("A", null, pending = true))
        assertEquals("B", artworkFrame("A", "B", pending = false))
        assertNull(artworkFrame("A", null, pending = false))
        assertNull(artworkFrame<String>(null, null, pending = true))
    }
}
