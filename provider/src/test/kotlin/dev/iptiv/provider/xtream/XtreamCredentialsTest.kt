package dev.iptiv.provider.xtream

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class XtreamCredentialsTest {
    private fun parse(input: String) = XtreamCredentials.parseBaseUrl(input)?.toString()

    @Test fun `host without scheme defaults to http`() {
        assertEquals("http://tv.example.test:8080/", parse("tv.example.test:8080"))
        assertEquals("http://tv.example.test/", parse("  tv.example.test  "))
    }

    @Test fun `scheme, port and trailing slash are preserved or normalised`() {
        assertEquals("https://tv.example.test/", parse("https://tv.example.test"))
        assertEquals("http://tv.example.test:8080/", parse("http://tv.example.test:8080/"))
        assertEquals("http://10.0.0.5:25461/", parse("10.0.0.5:25461"))
    }

    @Test fun `pasted playlist or api links are reduced to the base`() {
        assertEquals(
            "http://tv.example.test:8080/",
            parse("http://tv.example.test:8080/get.php?username=a&password=b&type=m3u_plus"),
        )
        assertEquals("http://tv.example.test/", parse("http://tv.example.test/player_api.php"))
        assertEquals("http://tv.example.test/panel", parse("http://tv.example.test/panel/xmltv.php"))
    }

    @Test fun `garbage is rejected`() {
        assertNull(parse(""))
        assertNull(parse("   "))
        assertNull(parse("http://"))
        assertNull(parse("not a host"))
    }

    @Test fun `redact removes raw and encoded secrets`() {
        val creds = XtreamCredentials("http://tv.example.test/".toHttpUrl(), "user name", "p@ss/w?rd&1")
        val raw = "failed: http://tv.example.test/live/user%20name/p@ss%2Fw%3Frd&1/1.ts and " +
            "player_api.php?username=user%20name&password=p%40ss%2Fw%3Frd%261 (user name / p@ss/w?rd&1)"
        val redacted = creds.redact(raw)
        for (secret in listOf("user name", "user%20name", "p@ss", "p%40ss", "w?rd", "w%3Frd")) {
            assertFalse("$secret in $redacted", secret in redacted)
        }
        assertEquals("", creds.redact(null))
    }

    @Test fun `toString never contains the password`() {
        val creds = XtreamCredentials("http://tv.example.test/".toHttpUrl(), "bob", "hunter2")
        assertFalse("hunter2" in creds.toString())
        assertFalse("bob" in creds.toString())
    }
}
