package me.mauri.books

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccentTest {
    @Test fun parsesOnlyRrggbb() {
        assertEquals(0xFFE8650A.toInt(), AccentStore.parse("#E8650A"))
        assertEquals(0xFF1E88E5.toInt(), AccentStore.parse(" #1e88e5 "))
        assertNull(AccentStore.parse("E8650A")); assertNull(AccentStore.parse("#E865")); assertNull(AccentStore.parse("")); assertNull(AccentStore.parse(null))
    }
    @Test fun hexRoundTrips() = assertEquals("#1E88E5", AccentStore.hex(AccentStore.parse("#1e88e5")!!))
}
