package com.ssafy.travelmate.base

import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.ssafy.travelmate.data.remote.dto.responses.login.RefreshResponse
import okhttp3.Cookie
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

interface AuthStore {
    fun getAccessToken(): String?
    fun getRefreshToken(): String?
    fun saveTokens(accessToken: String, refreshToken: String)
    fun saveUid(uid: String)
    fun clearUser()
}

enum class SessionExpiry {
    REFRESH_TOKEN,
    TEMP_TOKEN
}

internal fun Response.refreshCookie(): String? =
    Cookie.parseAll(request.url, headers)
        .firstOrNull { it.name == "refreshToken" }
        ?.value?.takeIf { it.isNotBlank() }

internal class AuthError(val code: String?, val message: String?)

internal fun parseAuthError(body: String): AuthError? = try {
    Gson().fromJson(body, AuthError::class.java)
} catch (_: JsonParseException) {
    null
}

class AuthInterceptor(
    private val store: AuthStore,
    private val refreshUrl: String,
    private val onExpired: (SessionExpiry) -> Unit
) : Interceptor {
    private val refreshLock = Any()
    @Volatile private var refreshAttempt = 0L

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val path = original.url.encodedPath
        if (path in PUBLIC_PATHS) {
            return chain.proceed(original.newBuilder().removeHeader("Authorization").build())
        }

        val attempt = refreshAttempt
        val token = store.getAccessToken()
        val request = if (token != null && original.header("Authorization") == null) {
            original.withBearer(token)
        } else {
            original
        }
        val response = chain.proceed(request)
        if (response.code != 401 || path == "/api/auth/logout") return response

        val retryToken = try {
            val code = parseAuthError(response.peekBody(8192).string())?.code
            if (code == "ERR_TEMP_TOKEN_EXPIRED") {
                synchronized(store) {
                    if (store.getAccessToken() == token) expire(SessionExpiry.TEMP_TOKEN)
                }
                return response
            }
            if (path == "/api/users/signup/oauth") return response
            if (token == null || request.header("Authorization") != "Bearer $token") return response
            if (code != "ERR_ACCESS_TOKEN_EXPIRED") {
                expireIfCurrent(token)
                return response
            }
            retryToken(chain, token, attempt)
        } catch (_: IOException) {
            null
        } catch (failure: RuntimeException) {
            response.close()
            throw failure
        } ?: return response

        response.close()
        return chain.proceed(original.withBearer(retryToken))
    }

    private fun retryToken(
        chain: Interceptor.Chain,
        failedToken: String,
        attempt: Long
    ): String? = synchronized(refreshLock) {
        val current = store.getAccessToken()
        if (current != failedToken) return current
        // 같은 요청 묶음에서 재발급이 실패해도 대기 중인 요청마다 다시 시도하지 않는다.
        if (attempt != refreshAttempt) return null
        try {
            refresh(chain, failedToken)
        } finally {
            refreshAttempt++
        }
    }

    private fun refresh(chain: Interceptor.Chain, failedToken: String): String? {
        val refreshToken = store.getRefreshToken()
        if (refreshToken.isNullOrBlank()) {
            expireIfCurrent(failedToken)
            return null
        }
        val request = Request.Builder()
            .url(refreshUrl)
            .post(ByteArray(0).toRequestBody())
            .header("Cookie", "refreshToken=$refreshToken")
            .build()

        chain.proceed(request).use { response ->
            if (!response.isSuccessful) {
                if (response.rejectsRefreshToken()) expireIfCurrent(failedToken)
                return null
            }
            val newRefreshToken = response.refreshCookie() ?: return null
            val accessToken = try {
                Gson().fromJson(response.body?.string(), RefreshResponse::class.java)?.accessToken
            } catch (_: JsonParseException) {
                null
            }
            if (accessToken.isNullOrBlank()) return null
            synchronized(store) {
                if (store.getAccessToken() != failedToken) return null
                store.saveTokens(accessToken, newRefreshToken)
            }
            return accessToken
        }
    }

    private fun Response.rejectsRefreshToken(): Boolean {
        if (code == 401 || code == 403) return true
        if (code != 400) return false
        val error = parseAuthError(body?.string().orEmpty())
        return error?.code == "ERR_BAD_REQUEST" && error.message?.contains("Refresh Token") == true
    }

    private fun expireIfCurrent(failedToken: String) {
        synchronized(store) {
            if (store.getAccessToken() == failedToken) expire(SessionExpiry.REFRESH_TOKEN)
        }
    }

    private fun expire(reason: SessionExpiry) {
        store.clearUser()
        onExpired(reason)
    }

    private fun Request.withBearer(token: String): Request =
        newBuilder().header("Authorization", "Bearer $token").build()

    private companion object {
        val PUBLIC_PATHS = setOf(
            "/api/auth/login",
            "/api/auth/login/oauth",
            "/api/users/signup",
            "/api/users/checkUserId",
            "/api/users/checkNickname",
            "/api/auth/refresh"
        )
    }
}
