package com.ssafy.travelmate.data.remote.dto.requests.login

data class LoginRequest(
    val idToken: String,
    val provider: String // "GOOGLE" , "KAKAO" , "NAVER"
)

data class OAuthSignupRequest(
    val nickname: String//일단 닉네임만 받습니다.
)

data class LocalLoginRequest(
    val userId: String,
    val password: String
)

data class SignupRequest(
    val userId: String,
    val email: String,
    val password: String,
    val nickname: String
)

data class CheckUserIdRequest(val userId: String)
data class CheckNicknameRequest(val nickname: String)
