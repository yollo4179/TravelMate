package com.ssafy.travelmate.viewmodels.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ssafy.travelmate.data.remote.dto.responses.login.LoginResponse
import com.ssafy.travelmate.repositories.AuthRepository
import com.ssafy.travelmate.util.states.LoginState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val repository: AuthRepository
) : ViewModel() {
    private val _loginState = MutableStateFlow<LoginState>(LoginState.Idle)
    val loginState = _loginState.asStateFlow()
    private val _userId = MutableStateFlow("")
    val userId = _userId.asStateFlow()
    private val _password = MutableStateFlow("")
    val password = _password.asStateFlow()

    private val _nickname = MutableStateFlow("")
    val nickname = _nickname.asStateFlow()

    fun updateNickname(value: String) {
        _nickname.value = value
    }

    fun updateUserId(value: String) {
        _userId.value = value
    }

    fun updatePassword(value: String) {
        _password.value = value
    }

    fun resetState() {
        _loginState.value = LoginState.Idle
    }

    fun loginLocal() {
        if (_userId.value.isEmpty() || _password.value.isEmpty()) {
            _loginState.value = LoginState.Failed("아이디와 비밀번호를 모두 입력해주세요.")
            return
        }
        submit { repository.loginLocal(_userId.value, _password.value) }
    }

    fun login(idToken: String, provider: String) {
        submit {
            repository.login(idToken, provider).onSuccess {
                if (!it.isNewUser) repository.getUserProfile()
            }
        }
    }

    fun signupOauth(nickname: String, tempToken: String) {
        submit {
            repository.signupOauth(tempToken, nickname).onSuccess { repository.getUserProfile() }
        }
    }

    fun checkAutoLogin() {
        submit { repository.autoLogin() }
    }

    private fun submit(request: suspend () -> Result<LoginResponse>?) {
        if (_loginState.value == LoginState.LoggingIn) return
        _loginState.value = LoginState.LoggingIn
        viewModelScope.launch {
            _loginState.value = request()?.fold(
                onSuccess = { LoginState.LoggedIn(it) },
                onFailure = { LoginState.Failed(it.message ?: "로그인에 실패했습니다.") }
            ) ?: LoginState.Idle
        }
    }
}
