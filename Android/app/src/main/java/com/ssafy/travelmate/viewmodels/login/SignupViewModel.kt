package com.ssafy.travelmate.viewmodels.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ssafy.travelmate.data.remote.dto.requests.login.SignupRequest
import com.ssafy.travelmate.repositories.AuthRepository
import com.ssafy.travelmate.repositories.DuplicateCheck
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

private val EMAIL_PATTERN = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
private val PASSWORD_PATTERN = Regex("""(?=.*[A-Za-z])(?=.*\d)(?=.*[@$!%*#?&])[A-Za-z\d@$!%*#?&]{8,}""")

enum class SignupField {
    USER_ID, PASSWORD, EMAIL, NICKNAME
}

enum class SignupStatus {
    EDITING, SUBMITTING, COMPLETE
}

data class SignupForm(
    val userId: String = "",
    val password: String = "",
    val email: String = "",
    val nickname: String = "",
    val agreed: Boolean = false,
    val userIdCheck: DuplicateCheck? = null,
    val nicknameCheck: DuplicateCheck? = null,
    val focused: SignupField? = null,
    val status: SignupStatus = SignupStatus.EDITING,
    val serverError: String = ""
) {
    val validPassword get() = PASSWORD_PATTERN.matches(password)
    val validEmail get() = EMAIL_PATTERN.matches(email.trim())

    private val validationMessage: String
        get() = when {
            userId.isBlank() -> "아이디를 입력해주세요."
            userIdCheck != DuplicateCheck.AVAILABLE -> "아이디 중복 확인이 필요합니다."
            password.isBlank() -> "비밀번호를 입력해주세요."
            !validPassword -> "비밀번호 요구 조건이 맞지 않습니다."
            email.isBlank() -> "이메일을 입력해주세요."
            !validEmail -> "올바른 이메일 형식이 아닙니다."
            nickname.isBlank() -> "닉네임을 입력해주세요."
            nicknameCheck != DuplicateCheck.AVAILABLE -> "닉네임 중복 확인이 필요합니다."
            !agreed -> "약관 동의가 필요합니다."
            else -> ""
        }

    val advice get() = serverError.ifEmpty { validationMessage }
    val canSubmit get() = status == SignupStatus.EDITING && validationMessage.isEmpty()
    val showAgreementWarning get() = !agreed && copy(agreed = true).validationMessage.isEmpty()
}

@HiltViewModel
class SignupViewModel @Inject constructor(
    private val repository: AuthRepository
) : ViewModel() {
    private val _form = MutableStateFlow(SignupForm())
    val form = _form.asStateFlow()
    private var userIdJob: Job? = null
    private var nicknameJob: Job? = null

    fun updateUserId(value: String) {
        if (value == _form.value.userId) return
        userIdJob?.cancel()
        _form.update { it.copy(userId = value, userIdCheck = null) }
    }

    fun updateNickname(value: String) {
        if (value == _form.value.nickname) return
        nicknameJob?.cancel()
        _form.update { it.copy(nickname = value, nicknameCheck = null) }
    }

    fun updatePassword(value: String) {
        _form.update { it.copy(password = value) }
    }

    fun updateEmail(value: String) {
        _form.update { it.copy(email = value) }
    }

    fun updateAgreement(agreed: Boolean) {
        _form.update { it.copy(agreed = agreed) }
    }

    fun focus(field: SignupField, focused: Boolean) {
        _form.update {
            if (focused) it.copy(focused = field)
            else if (it.focused == field) it.copy(focused = null)
            else it
        }
    }

    fun checkUserId() {
        val value = _form.value.userId
        if (value.isBlank()) {
            _form.update { it.copy(userIdCheck = DuplicateCheck.EMPTY) }
            return
        }
        if (userIdJob?.isActive == true) return
        _form.update { it.copy(userIdCheck = null, serverError = "") }
        userIdJob = viewModelScope.launch {
            val result = repository.checkUserId(value)
            ensureActive()
            _form.update { if (it.userId == value) it.copy(userIdCheck = result) else it }
        }
    }

    fun checkNickname() {
        val value = _form.value.nickname
        if (value.isBlank()) {
            _form.update { it.copy(nicknameCheck = DuplicateCheck.EMPTY) }
            return
        }
        if (nicknameJob?.isActive == true) return
        _form.update { it.copy(nicknameCheck = null, serverError = "") }
        nicknameJob = viewModelScope.launch {
            val result = repository.checkNickname(value)
            ensureActive()
            _form.update { if (it.nickname == value) it.copy(nicknameCheck = result) else it }
        }
    }

    fun submit() {
        val current = _form.value
        if (!current.canSubmit) return
        _form.update { it.copy(status = SignupStatus.SUBMITTING, serverError = "") }
        viewModelScope.launch {
            val success = repository.signup(
                SignupRequest(
                    userId = current.userId,
                    email = current.email,
                    password = current.password,
                    nickname = current.nickname
                )
            )
            _form.update {
                if (success) it.copy(status = SignupStatus.COMPLETE)
                else it.copy(
                    serverError = "회원가입 중 오류가 발생했습니다. 다시 시도해주세요.",
                    status = SignupStatus.EDITING
                )
            }
        }
    }
}
