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
import android.content.SharedPreferences

class TokenManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("tone3000_prefs", Context.MODE_PRIVATE)

    var accessToken: String?
        get() = prefs.getString("access_token", null)
        set(value) = prefs.edit().putString("access_token", value).apply()

    var refreshToken: String?
        get() = prefs.getString("refresh_token", null)
        set(value) = prefs.edit().putString("refresh_token", value).apply()

    fun clear() {
        prefs.edit().remove("access_token").remove("refresh_token").apply()
    }

    /** Remember the state and PKCE verifier of a sign-in waiting for its redirect. */
    fun setPendingLogin(state: String, verifier: String) {
        prefs.edit().putString("login_state", state).putString("login_verifier", verifier).apply()
    }

    /**
     * The PKCE verifier of the pending sign-in if [state] is the one it was
     * started with, consuming it; null for a redirect this app didn't ask for.
     */
    fun takeLoginVerifier(state: String?): String? {
        val expected = prefs.getString("login_state", null) ?: return null
        if (state != expected) return null
        val verifier = prefs.getString("login_verifier", null)
        prefs.edit().remove("login_state").remove("login_verifier").apply()
        return verifier
    }

    fun hasTokens(): Boolean = accessToken != null
}
