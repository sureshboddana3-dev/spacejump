package com.spacejump.app.speech

/** The listening decisions that need no phone, so they can be tested. */
object ListenRules {
    /** An empty result is a reason to try the other language only if someone actually spoke. */
    fun countsAsUnheard(voiceStarted: Boolean, jarvisSpeaking: Boolean): Boolean =
        voiceStarted && !jarvisSpeaking

    private val google = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts")

    /** The recognition service to ask for, as package and class. Null means the phone's default. */
    fun preferred(services: List<Pair<String, String>>): Pair<String, String>? =
        google.firstNotNullOfOrNull { pkg -> services.firstOrNull { it.first == pkg } }
}
