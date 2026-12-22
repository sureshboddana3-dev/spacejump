package com.spacejump.app

import com.spacejump.app.model.HostGuard
import com.spacejump.app.model.Net
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The network chokepoint: only Google's model API and Hugging Face may be contacted. */
class HostGuardTest {
    private val client = Net.client(connectSeconds = 2, readSeconds = 2)

    @Test
    fun onlyTwoHostsAreAllowed() {
        val guard = HostGuard()
        assertTrue(guard.isAllowed("generativelanguage.googleapis.com"))
        assertTrue(guard.isAllowed("huggingface.co"))
        assertTrue(guard.isAllowed("HUGGINGFACE.CO"))
        for (host in listOf(
            "openrouter.ai",
            "api.openai.com",
            "example.com",
            "generativelanguage.googleapis.com.evil.example",
            "huggingface.co.evil.example",
            "127.0.0.1",
        )) {
            assertFalse("$host must be refused", guard.isAllowed(host))
        }
        assertEquals(setOf("generativelanguage.googleapis.com", "huggingface.co"), Net.ALLOWED_HOSTS)
    }

    @Test
    fun aRequestToAnotherHostNeverLeaves() {
        for (url in listOf(
            "https://openrouter.ai/api/v1/chat/completions",
            "https://api.openai.com/v1/chat/completions",
            "http://example.com/",
        )) {
            try {
                client.newCall(Request.Builder().url(url).post("{}".toRequestBody()).build()).execute().close()
                fail("$url should have been blocked")
            } catch (e: HostGuard.BlockedHost) {
                assertTrue(e.message!!, e.message!!.contains("may not talk to"))
            }
        }
    }

    @Test
    fun aBodyWithAnImageIsRefusedEvenOnAnAllowedHost() {
        try {
            client.newCall(
                Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions")
                    .post(
                        ("{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image_url\","
                            + "\"image_url\":{\"url\":\"data:image/jpeg;base64,AA\"}}]}]}").toRequestBody()
                    )
                    .build()
            ).execute().close()
            fail("an image body should have been blocked")
        } catch (e: HostGuard.ImageInRequest) {
            assertTrue(e.message!!, e.message!!.contains("image"))
        }
    }
}
