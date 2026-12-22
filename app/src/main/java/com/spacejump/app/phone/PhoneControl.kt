// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.phone

import com.spacejump.app.agent.AppMatch
import com.spacejump.app.model.Move
import com.spacejump.app.model.Screen
import kotlinx.coroutines.delay

class PhoneException(message: String) : Exception(message)

/**
 * What SpaceJump may do to the phone. Reading is text only: there is no screenshot call here, so
 * nothing above this line can ask for a picture of the screen.
 */
interface PhoneControl {
    suspend fun capture(): Screen
    suspend fun perform(move: Move, screen: Screen)
    suspend fun fingerprint(): Int
    suspend fun waitQuiet()

    /** The names of the apps that can be opened. */
    suspend fun appNames(): List<String> = emptyList()

    /** The apps that can be opened, with their packages. */
    suspend fun installedApps(): List<AppMatch.App> = appNames().map { AppMatch.App(it, it) }

    /** Closes the app in front (through the recent apps screen) and goes home. */
    suspend fun closeFrontApp(selfPkg: String) {
        perform(Move.Home, capture())
    }

    /**
     * On the recent apps screen, swipes the app cards away one by one, at most [max], and
     * returns how many went. Phones without such a screen return 0.
     */
    suspend fun dismissRecentCards(selfPkg: String, max: Int): Int = 0

    /** Waits until the screen differs from [from], for at most [ms]. True when it changed. */
    suspend fun waitChange(from: Int, ms: Long): Boolean {
        var left = ms
        while (left > 0) {
            if (fingerprint() != from) return true
            delay(100)
            left -= 100
        }
        return fingerprint() != from
    }
}
