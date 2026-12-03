/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 *
 * This file is part of Guitar RackCraft.
 *
 * Guitar RackCraft is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Guitar RackCraft is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Guitar RackCraft. If not, see <https://www.gnu.org/licenses/>.
 */

package com.varcain.guitarrackcraft.ui.tone3000

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import com.varcain.guitarrackcraft.BuildConfig
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * TONE3000 sign-in: OAuth 2.0 authorization code flow with PKCE (S256).
 *
 * [startLogin] opens TONE3000 in the browser, which redirects back to
 * [REDIRECT_URI]; MainActivity hands that redirect to Tone3000ViewModel,
 * which checks the state and exchanges the code for tokens.
 */
object Tone3000Auth {
    /** Must be registered as a redirect URI on the publishable key. */
    const val REDIRECT_URI = "guitarrackcraft://tone3000auth"
    private const val AUTHORIZE_URL = "https://www.tone3000.com/api/v1/oauth/authorize"

    /** The publishable key, TONE3000's OAuth client_id. */
    val clientId: String get() = BuildConfig.T3K_PUBLISHABLE_KEY

    fun startLogin(context: Context) = start(context, emptyMap())

    /**
     * prompt=select_tone: the user browses TONE3000 itself, signing in on the
     * way, and the redirect carries the tone_id they picked. TONE3000's
     * recommended way to browse; /tones/search is heavily rate-limited.
     *
     * @param format locks the catalog to one format, for a plugin slot
     * @param architecture NAM architecture the catalog counts models in
     */
    fun startSelect(context: Context, format: String?, architecture: String?) = start(context, buildMap {
        put("prompt", "select_tone")
        put("menubar", "true")  // a close button that returns to the app
        put("preview", "true")  // audition a tone before picking it
        format?.let { put("format", it) }
        architecture?.let { put("architecture", it) }
    })

    private fun start(context: Context, extraParams: Map<String, String>) {
        if (clientId.isEmpty()) {
            Toast.makeText(context, "TONE3000 sign-in is not configured in this build", Toast.LENGTH_LONG).show()
            return
        }
        val verifier = randomBase64url(32)
        val state = randomBase64url(16)
        // Persisted, not held in memory: the app can be killed while the
        // browser is in front.
        TokenManager(context).setPendingLogin(state, verifier)

        val uri = Uri.parse(AUTHORIZE_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("code_challenge", base64url(sha256(verifier)))
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .apply { extraParams.forEach { (key, value) -> appendQueryParameter(key, value) } }
            .build()
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    }

    private fun randomBase64url(bytes: Int): String =
        base64url(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

    private fun sha256(input: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII))

    private fun base64url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
