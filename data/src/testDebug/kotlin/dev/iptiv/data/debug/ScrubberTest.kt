package dev.iptiv.data.debug

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubberTest {
    private val scrubber = Scrubber(listOf("alice99", "s3cr3t!pw", "tv.provider.example"))

    private fun scrub(json: String): JsonObject = scrubber.json(Json.parseToJsonElement(json)).jsonObject

    @Test fun `a stream url with credentials in its path is replaced whole`() {
        val out = scrubber.text("http://tv.provider.example:8080/live/alice99/s3cr3t!pw/123.ts")
        assertEquals("http://example.invalid/1.ts", out)
    }

    @Test fun `the same url maps to the same placeholder and different urls do not`() {
        val a = scrubber.text("https://logos.cdn.example/bbc1.png")
        val b = scrubber.text("https://logos.cdn.example/bbc2.png")
        assertEquals(a, scrubber.text("https://logos.cdn.example/bbc1.png"))
        assertFalse(a == b)
        assertTrue(a.endsWith(".png"))
    }

    @Test fun `secrets outside urls are removed whatever their case`() {
        val out = scrubber.text("Welcome ALICE99, your server is TV.Provider.Example")
        assertFalse(scrubber.leaks(out))
        assertFalse("alice99" in out.lowercase())
    }

    @Test fun `ip addresses and emails are replaced`() {
        assertEquals("from 192.0.2.1 by someone@example.invalid", scrubber.text("from 81.2.69.142 by bob@mail.example.org"))
    }

    @Test fun `account fields are replaced and keep their json type`() {
        val out = scrub(
            """{"user_info":{"username":"alice99","password":"s3cr3t!pw","exp_date":"1790000000","created_at":1690000000,
               "max_connections":"1","message":"Hi alice99"},
               "server_info":{"url":"tv.provider.example","port":"8080","https_port":8443,"timezone":"Europe/London"}}""",
        )
        val user = out["user_info"]!!.jsonObject
        val server = out["server_info"]!!.jsonObject
        assertEquals("user", user["username"]!!.jsonPrimitive.content)
        assertEquals("pass", user["password"]!!.jsonPrimitive.content)
        assertTrue("string stays a string", user["exp_date"]!!.jsonPrimitive.isString)
        assertFalse("number stays a number", user["created_at"]!!.jsonPrimitive.isString)
        assertEquals("1", user["max_connections"]!!.jsonPrimitive.content)
        assertEquals("example.invalid", server["url"]!!.jsonPrimitive.content)
        assertFalse(server["https_port"]!!.jsonPrimitive.isString)
        assertEquals("Europe/London", server["timezone"]!!.jsonPrimitive.content)
        assertFalse(scrubber.leaks(out.toString()))
    }

    @Test fun `names nulls and numbers pass through untouched`() {
        val out = scrub("""{"name":"BBC One HD","stream_id":42,"epg_channel_id":null,"tv_archive":"1","rating":7.5}""")
        assertEquals("""{"name":"BBC One HD","stream_id":42,"epg_channel_id":null,"tv_archive":"1","rating":7.5}""", out.toString())
    }

    @Test fun `long arrays are cut when asked`() {
        val out = scrubber.json(Json.parseToJsonElement("""{"episodes":{"1":[1,2,3,4,5,6]}}"""), maxArray = 2)
        assertEquals("""{"episodes":{"1":[1,2]}}""", out.toString())
    }

    @Test fun `the sampler keeps the head and then one of each new shape`() {
        val sampler = ShapeSampler(head = 2, limit = 10)
        fun entry(json: String) = Json.parseToJsonElement(json).jsonObject
        assertTrue(sampler.keep(entry("""{"id":1,"name":"a"}""")))
        assertTrue(sampler.keep(entry("""{"id":2,"name":"b"}""")))
        assertFalse("same shape, past the head", sampler.keep(entry("""{"id":3,"name":"c"}""")))
        assertTrue("id is a string here", sampler.keep(entry("""{"id":"4","name":"d"}""")))
        assertTrue("name is null here", sampler.keep(entry("""{"id":5,"name":null}""")))
        assertEquals(5, sampler.seen)
        assertEquals(4, sampler.kept)
    }
}
