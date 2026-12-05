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

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.varcain.guitarrackcraft.BuildConfig
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

class ApiException(val code: Int, val errorBody: String?) : Exception("API Error $code: $errorBody") {
    /** What to tell the user, rather than the raw response. */
    val userMessage: String
        get() = when (code) {
            401 -> "Your TONE3000 session has ended. Sign in again."
            403 -> "This tone is private."
            404 -> "Not found on TONE3000. It may have been deleted."
            429 -> "TONE3000 is limiting requests. Wait a minute and try again."
            in 500..599 -> "TONE3000 is having problems (HTTP $code). Try again later."
            else -> serverMessage() ?: "TONE3000 request failed (HTTP $code)."
        }

    /** error_description or error from an OAuth / API error body. */
    private fun serverMessage(): String? = runCatching {
        val obj = JsonParser.parseString(errorBody).asJsonObject
        (obj.get("error_description") ?: obj.get("error"))?.asString
    }.getOrNull()
}

/** User-facing text for a failed TONE3000 call. */
fun Throwable.tone3000Message(): String = when (this) {
    is ApiException -> userMessage
    is IOException -> "Can't reach TONE3000. Check your connection."
    else -> message ?: toString()
}

class Tone3000Api(private val tokenManager: TokenManager) {
    private val gson = Gson()
    private val baseUrl = "https://www.tone3000.com/api/v1"
    private val tag = "Tone3000Api"
    private val userAgent = "GuitarRackCraft/${BuildConfig.VERSION_NAME}"
    private val appId = "GuitarRackCraft"

    private val client = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            val requestBuilder = request.newBuilder()
            requestBuilder.header("User-Agent", userAgent)
            requestBuilder.header("X-App-Id", appId)

            // The bearer token only ever goes to TONE3000 itself, never to
            // whatever host a (possibly deep-linked) URL points at.
            if (isTone3000(request.url)) {
                tokenManager.accessToken?.let { token ->
                    if (token.isNotEmpty()) {
                        requestBuilder.header("Authorization", "Bearer $token")
                    }
                }
            } else {
                requestBuilder.removeHeader("Authorization")
            }
            val response = chain.proceed(requestBuilder.build())
            response.header("X-Tone3000-Deprecations")?.let {
                Log.w(tag, "${request.url.encodedPath} uses deprecated API: $it")
            }
            response
        }
        .authenticator(object : Authenticator {
            override fun authenticate(route: Route?, response: Response): Request? {
                // Never refresh + re-send credentials in answer to another host's 401.
                if (!isTone3000(response.request.url)) return null
                if (response.count401() > 2) {
                    Log.w(tag, "Too many 401s, giving up")
                    return null
                }

                val accessToken = tokenManager.accessToken ?: return null

                Log.d(tag, "Attempting token refresh")
                synchronized(this) {
                    if (tokenManager.accessToken != accessToken) {
                        return response.request.newBuilder()
                            .header("Authorization", "Bearer ${tokenManager.accessToken}")
                            .build()
                    }

                    val refreshToken = tokenManager.refreshToken ?: return null
                    val newSession = try {
                        refreshSession(refreshToken)
                    } catch (e: ApiException) {
                        // invalid_grant: the refresh token is spent or revoked, so
                        // the session is over; a network error leaves it alone.
                        if (e.code == 400 || e.code == 401) tokenManager.clear()
                        null
                    } catch (e: IOException) {
                        null
                    }
                    if (newSession != null) {
                        Log.i(tag, "Token refreshed successfully")
                        tokenManager.accessToken = newSession.access_token
                        tokenManager.refreshToken = newSession.refresh_token
                        return response.request.newBuilder()
                            .header("Authorization", "Bearer ${newSession.access_token}")
                            .build()
                    }
                }
                Log.e(tag, "Token refresh failed")
                return null
            }
        })
        .build()

    private fun Response.count401(): Int {
        var result = 1
        var r = priorResponse
        while (r != null) {
            result++
            r = r.priorResponse
        }
        return result
    }

    /** Trade the authorization code from the sign-in redirect for tokens. */
    @Throws(ApiException::class, IOException::class)
    fun exchangeCode(code: String, codeVerifier: String): Session = postToken(
        FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .add("redirect_uri", Tone3000Auth.REDIRECT_URI)
            .add("client_id", Tone3000Auth.clientId)
            .build()
    )

    @Throws(ApiException::class, IOException::class)
    private fun refreshSession(refreshToken: String): Session = postToken(
        FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", Tone3000Auth.clientId)
            .build()
    )

    /** POST to the OAuth token endpoint; same response for every grant type. */
    private fun postToken(form: FormBody): Session {
        val request = Request.Builder()
            .url("$baseUrl/oauth/token")
            .header("User-Agent", userAgent)
            .header("X-App-Id", appId)
            .post(form)
            .build()
        OkHttpClient().newCall(request).execute().use { response ->
            val responseBody = response.body?.string()
            if (!response.isSuccessful) {
                Log.e(tag, "token request failed: ${response.code} - $responseBody")
                throw ApiException(response.code, responseBody)
            }
            return gson.fromJson(responseBody, Session::class.java)
        }
    }

    @Throws(ApiException::class, IOException::class)
    fun getUser(): User? {
        val request = Request.Builder().url("$baseUrl/user").build()
        return try {
            client.newCall(request).execute().use { response ->
                val responseBody = response.body?.string()
                if (!response.isSuccessful) {
                    Log.e(tag, "getUser failed: ${response.code} - $responseBody")
                    throw ApiException(response.code, responseBody)
                }
                parseResource(responseBody, User::class.java)
            }
        } catch (e: Exception) {
            if (e is ApiException) throw e
            Log.e(tag, "getUser exception", e)
            throw e
        }
    }

    @Throws(ApiException::class, IOException::class)
    /**
     * GET /tones/search. Multiple gears, tags and sizes are separated by _.
     * TONE3000 rate-limits this endpoint heavily, so callers debounce it.
     */
    fun searchTones(
        query: String = "",
        page: Int = 1,
        pageSize: Int = 10,
        gear: String? = null,
        tags: String? = null,
        sizes: String? = null,
        format: String? = null,
        architecture: String? = null,
        calibrated: Boolean = false,
        verified: Boolean = false,
        sort: String? = null
    ): PaginatedResponse<List<Tone>>? {
        val urlBuilder = "$baseUrl/tones/search".toHttpUrlOrNull()?.newBuilder() ?: return null
        if (query.isNotEmpty()) urlBuilder.addQueryParameter("query", query)
        urlBuilder.addQueryParameter("page", page.toString())
        urlBuilder.addQueryParameter("page_size", pageSize.toString())
        if (!gear.isNullOrEmpty()) urlBuilder.addQueryParameter("gears", normalizeGearFilter(gear))
        if (!tags.isNullOrEmpty()) urlBuilder.addQueryParameter("tags", tags)
        if (!sizes.isNullOrEmpty()) urlBuilder.addQueryParameter("sizes", sizes)
        if (!format.isNullOrEmpty()) urlBuilder.addQueryParameter("format", format)
        if (!architecture.isNullOrEmpty()) urlBuilder.addQueryParameter("architecture", architecture)
        // Both filters only take true; false would not mean "exclude".
        if (calibrated) urlBuilder.addQueryParameter("calibrated", "true")
        if (verified) urlBuilder.addQueryParameter("verified", "true")
        if (!sort.isNullOrEmpty()) urlBuilder.addQueryParameter("sort", sort)
        
        val request = Request.Builder().url(urlBuilder.build()).build()

        Log.d(tag, "Searching tones: ${request.url}")
        return try {
            client.newCall(request).execute().use { response ->
                val responseBody = response.body?.string()
                Log.d(tag, "searchTones response: $responseBody")
                if (!response.isSuccessful) {
                    Log.e(tag, "searchTones failed: ${response.code} - $responseBody")
                    throw ApiException(response.code, responseBody)
                }
                try {
                    val type = object : TypeToken<DataWrapper<PaginatedResponse<List<Tone>>>>() {}.type
                    val wrapper: DataWrapper<PaginatedResponse<List<Tone>>> = gson.fromJson(responseBody, type)
                    wrapper.data
                } catch (e: Exception) {
                    val type = object : TypeToken<PaginatedResponse<List<Tone>>>() {}.type
                    gson.fromJson(responseBody, type)
                }
            }
        } catch (e: Exception) {
            if (e is ApiException) throw e
            Log.e(tag, "searchTones exception", e)
            throw e
        }
    }

    /**
     * The user's own lists: GET /tones/favorited, /tones/downloaded or
     * /tones/created. They filter by one gear and a title substring only.
     */
    @Throws(ApiException::class, IOException::class)
    fun getLibrary(
        list: String,
        page: Int,
        pageSize: Int,
        gear: String? = null,
        query: String = ""
    ): PaginatedResponse<List<Tone>> {
        val url = baseUrl.toHttpUrlOrNull()!!.newBuilder()
            .addPathSegment("tones")
            .addPathSegment(list)
            .addQueryParameter("page", page.toString())
            .addQueryParameter("page_size", pageSize.toString())
            .apply {
                if (!gear.isNullOrEmpty()) addQueryParameter("gear", gear)
                if (query.isNotBlank()) addQueryParameter("query", query)
            }
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val responseBody = response.body?.string()
            if (!response.isSuccessful) {
                Log.e(tag, "getLibrary($list) failed: ${response.code} - $responseBody")
                throw ApiException(response.code, responseBody)
            }
            val type = object : TypeToken<PaginatedResponse<List<Tone>>>() {}.type
            return gson.fromJson(responseBody, type)
        }
    }

    /** The most used tags (GET /tags, ordered by tone count). */
    @Throws(ApiException::class, IOException::class)
    fun getPopularTags(pageSize: Int = 25): List<PublicTag> {
        val url = "$baseUrl/tags".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("page_size", pageSize.toString())
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val responseBody = response.body?.string()
            if (!response.isSuccessful) {
                Log.e(tag, "getPopularTags failed: ${response.code} - $responseBody")
                throw ApiException(response.code, responseBody)
            }
            val type = object : TypeToken<PaginatedResponse<List<PublicTag>>>() {}.type
            return gson.fromJson<PaginatedResponse<List<PublicTag>>>(responseBody, type).data
        }
    }

    @Throws(ApiException::class, IOException::class)
    fun getModels(toneId: String, pageSize: Int = 10, architecture: String? = null): List<Model>? {
        val allModels = mutableListOf<Model>()
        var currentPage = 1
        var totalPages = 1

        do {
            val urlBuilder = "$baseUrl/models".toHttpUrlOrNull()?.newBuilder() ?: return null
            urlBuilder.addQueryParameter("tone_id", toneId)
            urlBuilder.addQueryParameter("page", currentPage.toString())
            urlBuilder.addQueryParameter("page_size", pageSize.toString())
            if (!architecture.isNullOrEmpty()) {
                urlBuilder.addQueryParameter("architecture", architecture)
            }
            val request = Request.Builder().url(urlBuilder.build()).build()
            
            try {
                client.newCall(request).execute().use { response ->
                    val responseBody = response.body?.string()
                    if (!response.isSuccessful) {
                        Log.e(tag, "getModels failed (page $currentPage): ${response.code} - $responseBody")
                        throw ApiException(response.code, responseBody)
                    }
                    val type = object : TypeToken<PaginatedResponse<List<Model>>>() {}.type
                    val paginated: PaginatedResponse<List<Model>> = gson.fromJson(responseBody, type)
                    allModels.addAll(paginated.data)
                    totalPages = paginated.total_pages
                    currentPage++
                }
            } catch (e: Exception) {
                if (e is ApiException) throw e
                Log.e(tag, "getModels exception (page $currentPage)", e)
                throw e
            }
        } while (currentPage <= totalPages)

        return allModels
    }

    @Throws(ApiException::class, IOException::class)
    fun getTone(toneId: String, architecture: String? = null): Tone? {
        val url = baseUrl.toHttpUrlOrNull()!!.newBuilder()
            .addPathSegment("tones")
            .addPathSegment(toneId)
            .apply { if (!architecture.isNullOrEmpty()) addQueryParameter("architecture", architecture) }
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val responseBody = response.body?.string()
            if (!response.isSuccessful) {
                Log.e(tag, "getTone failed: ${response.code} - $responseBody")
                throw ApiException(response.code, responseBody)
            }
            return parseResource(responseBody, Tone::class.java)
        }
    }

    /** PUT or DELETE /tones/{id}/favorite; both are idempotent. */
    @Throws(ApiException::class, IOException::class)
    fun setFavorite(toneId: String, favorite: Boolean) {
        val url = baseUrl.toHttpUrlOrNull()!!.newBuilder()
            .addPathSegment("tones")
            .addPathSegment(toneId)
            .addPathSegment("favorite")
            .build()
        val request = Request.Builder().url(url).apply {
            if (favorite) put(ByteArray(0).toRequestBody()) else delete()
        }.build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val responseBody = response.body?.string()
                Log.e(tag, "setFavorite failed: ${response.code} - $responseBody")
                throw ApiException(response.code, responseBody)
            }
        }
    }

    /** A single resource: a bare object, or the older { data: ... } wrapper. */
    private fun <T> parseResource(body: String?, type: Class<T>): T {
        val root = JsonParser.parseString(body).asJsonObject
        return gson.fromJson(root.getAsJsonObject("data") ?: root, type)
    }

    private fun normalizeGearFilter(gear: String): String =
        gear.split(",")
            .filter { it.isNotBlank() }
            .joinToString("_") { if (it == "full-rig") "amp-cab" else it }

    fun downloadFile(
        url: String,
        destFile: java.io.File,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Boolean {
        val httpUrl = url.toHttpUrlOrNull()
        if (httpUrl == null || !httpUrl.isHttps) {
            Log.e(tag, "downloadFile: refusing non-https URL: $url")
            return false
        }
        if (!isTone3000(httpUrl)) {
            Log.w(tag, "downloadFile: ${httpUrl.host} is not TONE3000, fetching without the access token")
        }
        // Request identity encoding so servers preserve Content-Length for real download progress
        // even on compressible text formats like .nam JSON files.
        val request = Request.Builder()
            .url(httpUrl)
            .header("Accept-Encoding", "identity")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(tag, "downloadFile failed: ${response.code}")
                    return false
                }
                val body = response.body ?: return false
                val contentLength = body.contentLength()
                onProgress(0L, contentLength)
                body.byteStream().use { input ->
                    destFile.outputStream().use { output ->
                        val buffer = ByteArray(8 * 1024)
                        var totalRead = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            totalRead += read
                            onProgress(totalRead, contentLength)
                        }
                    }
                }
                true
            }
        } catch (e: Exception) {
            destFile.delete()
            Log.e(tag, "downloadFile exception", e)
            false
        }
    }

    companion object {
        private val TRUSTED_HOSTS = setOf("www.tone3000.com", "tone3000.com")

        /** https on TONE3000's own hosts: the only URLs the access token may be sent to. */
        fun isTone3000(url: HttpUrl): Boolean = url.isHttps && url.host in TRUSTED_HOSTS
    }
}
