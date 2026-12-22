// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.model

/**
 * Short notes on how the most used apps are laid out, sent only when that app is on screen or
 * named in the goal. Apps like Swiggy and Zomato show little of their screen to accessibility,
 * so without a note the model has to guess where search or the cart is.
 */
object AppNotes {

    private class Note(val name: String, val packages: Set<String>, val words: Set<String>, val text: String)

    private val notes = listOf(
        Note(
            "Swiggy", setOf("in.swiggy.android"), setOf("swiggy", "instamart"),
            "The home screen's search bar is near the top and reads like \"Search for ...\"; tapping it opens a separate search page whose box takes the typing. " +
                "Results list restaurants and dishes; open a restaurant, then tap ADD next to the dish. A sheet for size or add-ons may open: pick the plain option and confirm. " +
                "A \"View Cart\" bar then shows at the bottom. Close offer pop-ups with their X or Back. Payment and placing the order are the user's step: use your_turn there. " +
                "Swiggy shows little to accessibility, so work from the elements it does show and tap by id; when a button never shows, hand the step back with your_turn.",
        ),
        Note(
            "Zomato", setOf("com.application.zomato"), setOf("zomato", "blinkit"),
            "Search sits near the top of the home screen (\"Restaurant name or a dish...\") and opens a search page. Open a restaurant, tap ADD on the dish, " +
                "handle a customisation sheet if it opens, then \"View cart\" shows at the bottom. Promo pop-ups close with their X. Payment and ordering are the user's step: use your_turn. " +
                "Zomato shows little to accessibility, so work from the elements it does show and tap by id; when a button never shows, hand the step back with your_turn.",
        ),
        Note(
            "YouTube", setOf("com.google.android.youtube"), setOf("youtube", "shorts", "reel", "reels"),
            "To find a video, use search (or the search move) rather than scrolling the home feed. In Shorts, the next video is a swipe up (scroll down); " +
                "pause is a tap in the middle of the video.",
        ),
        Note(
            "WhatsApp", setOf("com.whatsapp", "com.whatsapp.w4b"), setOf("whatsapp"),
            "The search icon is at the top of the Chats list. Open the right chat by its exact name; when two look alike, ask. " +
                "The message box is at the bottom and the send arrow appears after typing. Sending and calling wait for the user's yes.",
        ),
    )

    /** The notes for the app on screen and the apps the goal names, at most two. */
    fun forRequest(pkg: String, goal: String): List<String> {
        val words = goal.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).toSet()
        return notes.filter { pkg in it.packages || it.words.any { w -> w in words } }
            .sortedByDescending { pkg in it.packages }
            .take(2)
            .map { "${it.name}: ${it.text}" }
    }
}
