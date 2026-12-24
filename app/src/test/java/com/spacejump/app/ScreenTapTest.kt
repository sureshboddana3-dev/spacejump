package com.spacejump.app

import com.spacejump.app.agent.ScreenTap
import com.spacejump.app.model.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenTapTest {
    private fun button(id: Int, name: String) =
        Element(id, "button", name, "", 0, id * 100, 500, id * 100 + 80, editable = false, toggle = false)

    private val screen = listOf(button(1, "Profile"), button(2, "Settings. More"), button(3, "Add"), button(4, "Add"))

    @Test fun tapRequestsAreUnderstood() {
        assertEquals(ScreenTap.Ask("profile", false), ScreenTap.parse("tap on the Profile button"))
        assertEquals(ScreenTap.Ask("settings", true), ScreenTap.parse("open Settings"))
        assertEquals(ScreenTap.Ask("profile", false), ScreenTap.parse("profile click cheyyi"))
        assertEquals(ScreenTap.Ask("profile", true), ScreenTap.parse("profile ఓపెన్ చెయ్యి"))
        assertNull(ScreenTap.parse("open it"))
        assertNull(ScreenTap.parse("open YouTube and search songs"))
    }

    @Test fun onlyOneClearMatchIsTapped() {
        assertEquals(1, ScreenTap.find("profile", screen)?.id)
        assertEquals(2, ScreenTap.find("settings", screen)?.id)
        assertNull(ScreenTap.find("add", screen))
        assertNull(ScreenTap.find("logout", screen))
    }
}
