package com.spacejump.app

import com.spacejump.app.agent.Guard
import com.spacejump.app.agent.Typing
import com.spacejump.app.model.Brief
import com.spacejump.app.model.Element
import com.spacejump.app.model.Move
import com.spacejump.app.model.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Typing what the user asked for. An employee ID in an ordinary text box is typed, the way an
 * address or a phone number is; a password, a PIN, a one-time code or a card number never is.
 */
class TypingTest {

    private fun el(id: Int, name: String, role: String = "field", editable: Boolean = true) =
        Element(id, role, name, "", 0, id * 100, 1000, id * 100 + 80, editable, toggle = false)

    private fun screen(pkg: String, vararg els: Element) =
        Screen(1000, 2000, els.toList(), "App ($pkg)", pkg, keyboard = false, takenAt = 1L)

    @Test fun aPlainTypeRequestIsUnderstood() {
        assertEquals(Typing.Ask("45812", null), Typing.parse("type 45812"))
        assertEquals(Typing.Ask("hello", null), Typing.parse("type hello"))
        assertEquals(Typing.Ask("45812", null), Typing.parse("please type 45812"))
    }

    @Test fun anEmployeeIdIsTypedAndTheFieldIsKnown() {
        assertEquals(Typing.Ask("45812", "my employee id"), Typing.parse("type my employee id 45812"))
        assertEquals(Typing.Ask("45812", "the employee id field"), Typing.parse("enter 45812 in the employee id field"))
        assertEquals(Typing.Ask("45812", "employee id"), Typing.parse("employee id 45812 type cheyyi"))
    }

    @Test fun aRequestThatOnlyLooksLikeTypingIsLeftToTheModel() {
        assertNull(Typing.parse("type a message to Ravi on WhatsApp"))
        assertNull(Typing.parse("search for biryani on Swiggy"))
        assertNull(Typing.parse("open YouTube"))
        assertNull(Typing.parse("type"))
    }

    @Test fun anOrdinaryFieldIsNotASecretOne() {
        assertFalse(Typing.secretField("Employee ID"))
        assertFalse(Typing.secretField("Employee ID number"))
        assertFalse(Typing.secretField("User name"))
        assertFalse(Typing.secretField("Mobile number"))
        assertFalse(Typing.secretField("Aadhaar number"))
        assertFalse(Typing.secretField("Reference number"))
        assertFalse(Typing.secretField("PIN code"))
    }

    @Test fun aSecretFieldIsRefused() {
        assertTrue(Typing.secretField("Password"))
        assertTrue(Typing.secretField("Enter your passcode"))
        assertTrue(Typing.secretField("Enter UPI PIN"))
        assertTrue(Typing.secretField("ATM PIN"))
        assertTrue(Typing.secretField("One time password"))
        assertTrue(Typing.secretField("OTP"))
        assertTrue(Typing.secretField("CVV"))
        assertTrue(Typing.secretField("Card number"))
        assertTrue(Typing.secretField("anything", password = true))
    }

    @Test fun anIdFormDoesNotAskForPermissionButAChatDoes() {
        val idForm = screen("com.example.hr", el(1, "Employee ID"), el(2, "Submit", role = "button", editable = false))
        assertNull(Guard.check(Move.Type("45812", submit = true), idForm))
        val chat = screen("com.whatsapp", el(1, "Message"), el(2, "Send", role = "button", editable = false))
        assertNotNull(Guard.check(Move.Type("hi", submit = true), chat))
    }

    @Test fun theModelIsToldToTypeAnIdAndNotAPassword() {
        val rules = Brief.system(com.spacejump.app.model.PlanRequest(
            goal = "type my employee id 45812",
            speaking = false,
            history = emptyList(),
            screen = screen("com.example.hr", el(1, "Employee ID")),
        ))
        assertTrue(rules.contains("employee ID"))
        assertTrue(rules.contains("Never type a password"))
        assertFalse(rules.contains("Never type passwords, PINs or card numbers"))
    }
}
