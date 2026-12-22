// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.model

/**
 * Which model thinks. In the private build there is exactly one brain: Google AI Studio's free
 * tier, with the user's own key. There is no second provider, no backup and no race, because
 * there is only one host this app is allowed to reach.
 */
object Brains {
    data class Brain(val model: String, val provider: Provider)
    data class Pick(val main: Brain, val backup: Brain?, val race: Boolean)

    /** Null when no key is saved: the app says so plainly instead of failing later. */
    fun pick(googleKey: String, model: String = Models.BRAIN): Pick? {
        if (googleKey.isBlank()) return null
        return Pick(Brain(model.ifBlank { Models.BRAIN }, Provider.GEMINI), null, race = false)
    }
}
