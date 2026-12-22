package com.spacejump.app

import com.spacejump.app.agent.AppMatch
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Finding an installed app from a spoken name: English names, parts of names, misheard names,
 * Telugu spellings of English names, and names that are simply not on the phone.
 */
class AppMatchTest {

    private val apps = listOf(
        AppMatch.App("Google Play Store", "com.android.vending"),
        AppMatch.App("YouTube", "com.google.android.youtube"),
        AppMatch.App("YouTube Music", "com.google.android.apps.youtube.music"),
        AppMatch.App("Instagram", "com.instagram.android"),
        AppMatch.App("WhatsApp", "com.whatsapp"),
        AppMatch.App("PhonePe", "com.phonepe.app"),
        AppMatch.App("Google Pay", "com.google.android.apps.nbu.paisa.user"),
        AppMatch.App("Google Maps", "com.google.android.apps.maps"),
        AppMatch.App("Swiggy", "in.swiggy.android"),
        AppMatch.App("Settings", "com.android.settings"),
        AppMatch.App("Phone", "com.google.android.dialer"),
        AppMatch.App("Gallery", "com.google.android.apps.gallery"),
        AppMatch.App("Google Photos", "com.google.android.apps.photos"),
    )

    private fun found(said: String): String? = (AppMatch.find(said, apps) as? AppMatch.Result.Found)?.app?.label

    @Test fun aNameSaidExactlyFindsTheApp() {
        assertEquals("YouTube", found("YouTube"))
        assertEquals("WhatsApp", found("whatsapp"))
        assertEquals("Google Maps", found("Google Maps"))
    }

    @Test fun partOfANameFindsTheApp() {
        assertEquals("Instagram", found("insta"))
        assertEquals("Google Play Store", found("play store"))
        assertEquals("Settings", found("settings"))
    }

    @Test fun aMisheardNameFindsTheApp() {
        assertEquals("WhatsApp", found("watsapp"))
        assertEquals("YouTube", found("yutub"))
        assertEquals("YouTube", found("youtube app"))
        assertEquals("PhonePe", found("phonepay"))
        assertEquals("Instagram", found("instgram"))
        assertEquals("Google Pay", found("gpay"))
    }

    @Test fun anEnglishNameWrittenInTeluguFindsTheApp() {
        assertEquals("YouTube", found("యూట్యూబ్"))
        assertEquals("WhatsApp", found("వాట్సప్"))
        assertEquals("Instagram", found("ఇన్‌స్టాగ్రామ్"))
    }

    @Test fun anAppThatIsNotOnThePhoneIsNotFound() {
        assertEquals(null, found("blah blah"))
        assertEquals(null, found("make me a sandwich"))
    }

    @Test fun theNamePeopleUseFindsTheAppItBelongsTo() {
        assertEquals("Google Photos", found("photos"))
        assertEquals("Gallery", found("gallery"))
        assertEquals("Phone", found("dialer"))
    }

    @Test fun youtubeWithMusicInstalledPrefersTheShorterName() {
        assertEquals("YouTube", found("youtube"))
        assertEquals("YouTube Music", found("youtube music"))
    }
}
