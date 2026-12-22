package com.spacejump.app

import com.spacejump.app.model.Element
import com.spacejump.app.model.HostGuard
import com.spacejump.app.model.Models
import com.spacejump.app.model.PlanRequest
import com.spacejump.app.model.Screen
import com.spacejump.app.model.requestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The proof that no image can leave the phone: a request this app builds carries text only, even
 * when the user asks about a photo or a video, and the network guard would refuse an image if one
 * ever appeared.
 */
class NoImageTest {
    private val screen = Screen(
        1080, 2400,
        listOf(Element(1, "button", "Search", "", 0, 0, 100, 100, editable = false, toggle = false)),
        "Swiggy", "in.swiggy.android", keyboard = false, takenAt = 1L,
    )

    private fun body(goal: String) = requestBody(Models.BRAIN, PlanRequest(goal, false, emptyList(), screen)).toString()

    @Test
    fun aRequestCarriesTextOnly() {
        val json = JSONObject(body("open that photo and upload that video"))
        val content = json.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals("one part, and it is text", 1, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertTrue(content.getJSONObject(0).getString("text").isNotEmpty())
    }

    @Test
    fun noImageMarkerAppearsInAnyRequest() {
        val goals = listOf(
            "open that photo",
            "upload that video from my gallery",
            "send the screenshot to Ravi",
            "show me the picture I took yesterday",
        )
        for (goal in goals) {
            val body = body(goal)
            assertFalse(goal, HostGuard.hasImagePart(body))
            for (marker in listOf("image_url", "inline_data", "inlineData", "data:image", "mime_type", "input_image")) {
                assertFalse("$goal contains $marker", body.contains(marker))
            }
        }
    }

    @Test
    fun theGuardWouldCatchAnImageIfOneEverAppeared() {
        assertTrue(HostGuard.hasImagePart("""{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,AAAA"}}"""))
        assertTrue(HostGuard.hasImagePart("""{"inline_data":{"mime_type":"image/jpeg","data":"AAAA"}}"""))
        assertTrue(HostGuard.hasImagePart("""{"inlineData":{"mimeType":"image/png","data":"AAAA"}}"""))
        // Words about a picture are not a picture.
        assertFalse(HostGuard.hasImagePart("""{"type":"text","text":"open that photo and upload that video"}"""))
    }
}
