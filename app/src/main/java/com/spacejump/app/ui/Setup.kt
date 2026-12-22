// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.spacejump.app.data.SecretStore
import com.spacejump.app.service.SpaceJumpService

object Setup {
    const val TOTAL = 3

    fun accessibilityOn() = SpaceJumpService.instance != null

    fun micAllowed(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** The Google AI Studio key is the only brain, so a session needs it. */
    fun keySaved(secrets: SecretStore) = secrets.geminiKey.isNotBlank()

    fun missing(context: Context, secrets: SecretStore): List<String> = buildList {
        if (!accessibilityOn()) add("turn on Accessibility")
        if (!micAllowed(context)) add("allow the microphone")
        if (!keySaved(secrets)) add("add your free Google AI Studio key")
    }
}
