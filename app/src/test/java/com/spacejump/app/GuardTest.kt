package com.spacejump.app

import com.spacejump.app.agent.Guard
import com.spacejump.app.model.Element
import com.spacejump.app.model.Move
import com.spacejump.app.model.Screen
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GuardTest {
    private fun el(id: Int, name: String, role: String = "button", editable: Boolean = false, top: Int = id * 100) =
        Element(id, role, name, "", 0, top, 1000, top + 80, editable, toggle = false)

    private fun screen(pkg: String, vararg els: Element) =
        Screen(1000, 2000, els.toList(), "App ($pkg)", pkg, keyboard = false, takenAt = 1L)

    @Test fun payButtonNeedsCountdown() {
        val s = screen("com.example.shop", el(1, "Pay now"), el(2, "Back"))
        assertNotNull(Guard.check(Move.Tap(1), s))
        assertNull(Guard.check(Move.Tap(2), s))
    }

    @Test fun longTextThatMentionsSendIsNotAButton() {
        val s = screen("com.example", el(1, "Here is how to send a parcel to another city by courier service"))
        assertNull(Guard.check(Move.Tap(1), s))
    }

    @Test fun enterInAChatAppNeedsCountdown() {
        val s = screen("com.whatsapp", el(1, "Message", role = "field", editable = true))
        assertNotNull(Guard.check(Move.Type("hi", submit = true), s))
        assertNull(Guard.check(Move.Type("hi", submit = false), s))
    }

    @Test fun modelMarkedSensitiveAlwaysCountsDown() {
        val s = screen("com.example", el(1, "Next"))
        assertNotNull(Guard.check(Move.Tap(1, sensitive = true), s))
    }

    @Test fun pinScreenHandsBack() {
        assertNotNull(Guard.handBack(screen("com.phonepe.app", el(1, "Enter UPI PIN", role = "text"))))
        assertNull(Guard.handBack(screen("com.phonepe.app", el(1, "Pin this chat", role = "text"))))
    }

    @Test fun neverTouchesItself() {
        assertNotNull(Guard.forbidden(Move.Tap(1), screen("com.spacejump.app", el(1, "Save key")), "com.spacejump.app"))
        assertNotNull(Guard.forbidden(Move.Tap(1), screen("com.android.settings", el(1, "SpaceJump")), "com.spacejump.app"))
        assertNull(Guard.forbidden(Move.Back, screen("com.spacejump.app", el(1, "Save key")), "com.spacejump.app"))
    }

    @Test fun splitScreenKeepsTheChecksOfBothApps() {
        val chatHalf = Element(1, "field", "Message", "", 0, 1200, 1000, 1300, editable = true, toggle = false, pkg = "com.whatsapp")
        val split = Screen(1000, 2000, listOf(chatHalf), "Split", "com.google.android.youtube", keyboard = true,
            takenAt = 1L, pkgs = listOf("com.google.android.youtube", "com.whatsapp"))
        assertNotNull(Guard.check(Move.Type("hi", submit = true), split))
        val selfHalf = Element(1, "button", "Save key", "", 0, 1200, 1000, 1300, editable = false, toggle = false, pkg = "com.spacejump.app")
        val withSelf = Screen(1000, 2000, listOf(selfHalf), "Split", "com.google.android.youtube", keyboard = false,
            takenAt = 1L, pkgs = listOf("com.google.android.youtube", "com.spacejump.app"))
        assertNotNull(Guard.forbidden(Move.Tap(1), withSelf, "com.spacejump.app"))
    }
}
