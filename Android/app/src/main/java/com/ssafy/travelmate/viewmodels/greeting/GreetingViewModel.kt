package com.ssafy.travelmate.viewmodels.greeting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ssafy.travelmate.repositories.AuthRepository
import com.ssafy.travelmate.util.states.LoginState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class GreetingViewModel @Inject constructor(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _loginState = MutableStateFlow<LoginState>(LoginState.Idle)
    val loginState: StateFlow<LoginState> = _loginState.asStateFlow()

    fun resetState() {
        _loginState.value = LoginState.Idle
    }

    fun login(provider: String, fetchToken: suspend () -> String?) {
        viewModelScope.launch {
            try {
                _loginState.value = LoginState.LoggingIn

                val token = fetchToken()
                    ?: throw Exception("토큰을 가져올 수 없습니다")

                val response = authRepository.login(token, provider).getOrThrow()

                if (!response.isNewUser) authRepository.getUserProfile().getOrThrow()
                _loginState.value = LoginState.LoggedIn(response)
            } catch (e: Exception) {
                _loginState.value = LoginState.Failed(e.message ?: "로그인에 실패했습니다")
            }
        }
    }

    fun checkAutoLogin() {
        viewModelScope.launch {
            val result = authRepository.autoLogin() ?: return@launch
            _loginState.value = result.fold(
                onSuccess = { LoginState.LoggedIn(it) },
                onFailure = { LoginState.Failed(it.message ?: "자동 로그인에 실패했습니다") }
            )
        }
    }
}
