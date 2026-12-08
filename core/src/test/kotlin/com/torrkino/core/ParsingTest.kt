package com.torrkino.core

import com.torrkino.core.util.NaturalOrder
import com.torrkino.core.util.infoHashFromMagnet
import com.torrkino.core.util.isVideoFile
import com.torrkino.core.util.parseIntLoose
import com.torrkino.core.util.parseSize
import com.torrkino.core.update.UpdateChecker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParsingTest {
    @Test
    fun sizes() {
        assertEquals((1.46 * 1024 * 1024 * 1024).toLong(), parseSize("1.46 GB"))
        assertEquals((1.46 * 1024 * 1024 * 1024).toLong(), parseSize("1,46 ГБ"))
        assertEquals((746.3 * 1024 * 1024).toLong(), parseSize("746.3 MB"))
        assertEquals(1567890123L, parseSize("1567890123"))
        assertEquals((4.37 * 1024 * 1024 * 1024).toLong(), parseSize("4.37 GiB ↓"))
        assertNull(parseSize("—"))
        assertNull(parseSize(null))
    }

    @Test
    fun ints() {
        assertEquals(123, parseIntLoose(" 123 "))
        assertEquals(1234, parseIntLoose("1 234"))
        assertNull(parseIntLoose("—"))
    }

    @Test
    fun magnetHash() {
        assertEquals(
            "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c",
            infoHashFromMagnet("magnet:?xt=urn:btih:DD8255ECDC7CA55FB0BBF81323D87062DB1F6D1C&dn=Big+Buck+Bunny"),
        )
        // base32-вариант того же хеша
        assertEquals(
            "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c",
            infoHashFromMagnet("magnet:?xt=urn:btih:3WBFL3G4PSSV7MF37AJSHWDQMLNR63I4"),
        )
        assertNull(infoHashFromMagnet("http://example.com"))
    }

    @Test
    fun naturalOrder() {
        val list = listOf("S01E10.mkv", "S01E2.mkv", "S01E1.mkv", "S01E02v2.mkv")
        assertEquals(listOf("S01E1.mkv", "S01E2.mkv", "S01E02v2.mkv", "S01E10.mkv"), list.sortedWith(NaturalOrder))
    }

    @Test
    fun videoFiles() {
        assertTrue(isVideoFile("Season 1/Episode.01.MKV"))
        assertFalse(isVideoFile("Sample/readme.txt"))
    }

    @Test
    fun versionFromTag() {
        assertEquals(42, UpdateChecker.versionCodeFromTag("v1.0.42"))
        assertNull(UpdateChecker.versionCodeFromTag("latest"))
    }
}
