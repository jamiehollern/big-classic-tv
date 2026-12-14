package dev.iptiv.provider.xtream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseYearTest {
    @Test fun `a date field wins over the name`() {
        assertEquals(2019, releaseYear("2019-03-28", name = "Something (2021)"))
        assertEquals(2014, releaseYear(null, "", "2014", name = null))
    }

    @Test fun `the name is used when no field has a year`() {
        assertEquals(2008, releaseYear(null, "", "0", name = "Ip Man (2008)"))
        assertEquals(2026, releaseYear(name = "UFC 335: Oliveira vs. Lopes [2026]"))
        // The last year in brackets is the release; an earlier one is part of the title.
        assertEquals(2017, releaseYear(name = "Blade Runner (2049) (2017)"))
    }

    @Test fun `numbers that are not a year in brackets are ignored`() {
        assertNull(releaseYear(name = "2001: A Space Odyssey"))
        assertNull(releaseYear(name = "Movie (1080p)"))
        assertNull(releaseYear("N/A", name = null))
    }
}
