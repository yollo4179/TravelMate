package com.ssafy.travelmate.repositories

import com.ssafy.travelmate.apis.AuthApi
import com.ssafy.travelmate.apis.UserApi
import com.ssafy.travelmate.base.AuthStore
import com.ssafy.travelmate.base.parseAuthError
import com.ssafy.travelmate.base.refreshCookie
import com.ssafy.travelmate.data.db.Member
import com.ssafy.travelmate.data.remote.dto.requests.login.*
import com.ssafy.travelmate.data.remote.dto.responses.login.LoginResponse
import com.ssafy.travelmate.data.remote.dto.responses.login.UserInfoResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.IOException

enum class DuplicateCheck {
    EMPTY,
    AVAILABLE,
    DUPLICATE,
    ERROR
}

class AuthRepository(
    private val api: AuthApi,
    private val userApi: UserApi,
    private val store: AuthStore,
    private val saveMember: suspend (Member) -> Unit
) {
    suspend fun loginLocal(userId: String, password: String): Result<LoginResponse> {
        return try {
            val response = api.loginLocal(LocalLoginRequest(userId, password))
            if (!response.isSuccessful) {
                val error = response.errorBody()?.use { parseAuthError(it.string()) }
                val message = error?.message?.takeIf { it.isNotBlank() } ?: LOGIN_FAILED
                return Result.failure(IllegalStateException(message))
            }
            val body = response.body() ?: error(LOGIN_FAILED)
            val refreshToken = response.raw().refreshCookie() ?: error(LOGIN_FAILED)
            check(!body.accessToken.isNullOrBlank() && !body.uid.isNullOrBlank())
            saveProfile(body.uid, body.nickname, body.email, body.profileImgUrl)
            synchronized(store) { store.saveTokens(body.accessToken, refreshToken) }
            Result.success(
                LoginResponse(
                    isNewUser = false,
                    tempToken = "",
                    accessToken = body.accessToken,
                    refreshToken = refreshToken
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.failure(IllegalStateException(LOGIN_FAILED))
        }
    }

    suspend fun login(idToken: String, provider: String): Result<LoginResponse> =
        socialLogin { api.Login(LoginRequest(idToken, provider)) }

    suspend fun signupOauth(tempToken: String, nickname: String): Result<LoginResponse> =
        socialLogin { api.signupOauth("Bearer $tempToken", OAuthSignupRequest(nickname)) }

    private suspend fun socialLogin(
        request: suspend () -> Response<LoginResponse>
    ): Result<LoginResponse> {
        return try {
            val response = request()
            val body = response.body() ?: error("Login Failed : ${response.code()}")
            if (!body.isNewUser) {
                synchronized(store) { store.saveTokens(body.accessToken, body.refreshToken) }
            }
            Result.success(body)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    suspend fun autoLogin(): Result<LoginResponse>? {
        store.getRefreshToken() ?: return null
        return getUserProfile().map {
            LoginResponse(
                isNewUser = false,
                tempToken = "",
                accessToken = store.getAccessToken().orEmpty(),
                refreshToken = store.getRefreshToken().orEmpty()
            )
        }
    }

    suspend fun getUserProfile(): Result<UserInfoResponse> {
        return try {
            val response = userApi.getUserProfile()
            val profile = response.body() ?: error("Get Profile Failed : ${response.code()}")
            saveProfile(profile.uid, profile.nickname, profile.email, profile.profileImgUrl)
            Result.success(profile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    private suspend fun saveProfile(
        uid: String,
        nickname: String,
        email: String?,
        profileImgUrl: String?
    ) {
        saveMember(
            Member(
                uid = uid,
                name = nickname,
                email = email.orEmpty(),
                profileImageUrl = profileImgUrl.orEmpty()
            )
        )
        store.saveUid(uid)
    }

    suspend fun checkUserId(userId: String): DuplicateCheck =
        checkDuplicate { api.checkUserId(CheckUserIdRequest(userId)) }

    suspend fun checkNickname(nickname: String): DuplicateCheck =
        checkDuplicate { api.checkNickname(CheckNicknameRequest(nickname)) }

    private suspend fun checkDuplicate(
        request: suspend () -> Response<ResponseBody>
    ): DuplicateCheck {
        return try {
            val response = request()
            when {
                response.closeBodies() -> DuplicateCheck.AVAILABLE
                response.code() == 409 -> DuplicateCheck.DUPLICATE
                else -> DuplicateCheck.ERROR
            }
        } catch (_: IOException) {
            DuplicateCheck.ERROR
        }
    }

    suspend fun signup(request: SignupRequest): Boolean = try {
        api.signup(request).closeBodies()
    } catch (_: IOException) {
        false
    }

    suspend fun logout() {
        try {
            val token = store.getAccessToken() ?: return
            withTimeoutOrNull(LOGOUT_TIMEOUT_MS) {
                api.logout("Bearer $token").closeBodies()
            }
        } catch (_: IOException) {
            // 서버 연결이 끊겨도 기기에서 로그아웃할 수 있어야 한다.
        } finally {
            synchronized(store) { store.clearUser() }
        }
    }

    private fun Response<ResponseBody>.closeBodies(): Boolean {
        body()?.close()
        errorBody()?.close()
        return isSuccessful
    }

    private companion object {
        const val LOGIN_FAILED = "로그인에 실패했습니다."
        const val LOGOUT_TIMEOUT_MS = 5000L
    }
}
