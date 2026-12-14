package dev.iptiv.data.profile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LooksAdultTest {
    @Test fun `adult category names start out blocked`() {
        for (name in listOf("Something ~ XXX", "Adults Only", "FOR ADULTS 18+", "+18 Movies", "Erotic")) {
            assertTrue(name, ViewerRepository.looksAdult(name))
        }
    }

    @Test fun `ordinary names do not`() {
        for (name in listOf("UK ~ Entertainment", "Essex & Sussex Local", "Kids", "Documentary", "Sports 4K")) {
            assertFalse(name, ViewerRepository.looksAdult(name))
        }
    }
}
