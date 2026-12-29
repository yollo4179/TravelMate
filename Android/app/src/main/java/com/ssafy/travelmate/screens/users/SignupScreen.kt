package com.ssafy.travelmate.screens.users

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.ssafy.travelmate.repositories.DuplicateCheck
import com.ssafy.travelmate.viewmodels.login.SignupField
import com.ssafy.travelmate.viewmodels.login.SignupStatus
import com.ssafy.travelmate.viewmodels.login.SignupViewModel

@Composable
fun SignupScreen(
    toGreeting: () -> Unit,
    toLogin: () -> Unit,
    viewModel: SignupViewModel = hiltViewModel()
) {
    val form by viewModel.form.collectAsState()
    val enabled = form.status == SignupStatus.EDITING
    val errorColor = MaterialTheme.colorScheme.error

    if (form.status == SignupStatus.COMPLETE) {
        AlertDialog(
            onDismissRequest = toLogin,
            text = { Text("회원가입이 완료되었습니다. 로그인 후 서비스를 이용해주세요.") },
            confirmButton = {
                TextButton(onClick = toLogin, modifier = Modifier.testTag("signup_confirm")) {
                    Text("확인")
                }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("회원 가입", style = MaterialTheme.typography.headlineMedium)
        Text("회원 가입을 위해서 아래 양식을 작성해주세요.")
        CheckableField(
            value = form.userId,
            onChange = viewModel::updateUserId,
            label = "아이디",
            placeholder = "Enter username",
            tag = "signup_userId",
            enabled = enabled,
            check = form.userIdCheck,
            focused = form.focused == SignupField.USER_ID,
            onFocus = { viewModel.focus(SignupField.USER_ID, it) },
            onCheck = viewModel::checkUserId
        )
        OutlinedTextField(
            value = form.password,
            onValueChange = viewModel::updatePassword,
            modifier = Modifier.fillMaxWidth().testTag("signup_password")
                .onFocusChanged { viewModel.focus(SignupField.PASSWORD, it.isFocused) },
            enabled = enabled,
            label = { Text("비밀번호") },
            placeholder = { Text("Enter password") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true
        )
        if (form.focused == SignupField.PASSWORD && form.password.isNotEmpty() && !form.validPassword) {
            Text("8자 이상, 영문, 숫자, 특수문자를 포함해야 합니다.", color = errorColor)
        }
        OutlinedTextField(
            value = form.email,
            onValueChange = viewModel::updateEmail,
            modifier = Modifier.fillMaxWidth().testTag("signup_email")
                .onFocusChanged { viewModel.focus(SignupField.EMAIL, it.isFocused) },
            enabled = enabled,
            label = { Text("이메일") },
            placeholder = { Text("Enter email") },
            singleLine = true
        )
        if (form.focused == SignupField.EMAIL && form.email.isNotEmpty() && !form.validEmail) {
            Text("올바른 이메일 형식이 아닙니다.", color = errorColor)
        }
        CheckableField(
            value = form.nickname,
            onChange = viewModel::updateNickname,
            label = "닉네임",
            placeholder = "Enter nickname",
            tag = "signup_nickname",
            enabled = enabled,
            check = form.nicknameCheck,
            focused = form.focused == SignupField.NICKNAME,
            onFocus = { viewModel.focus(SignupField.NICKNAME, it) },
            onCheck = viewModel::checkNickname
        )
        Row(
            modifier = Modifier.testTag("signup_agree").toggleable(
                value = form.agreed,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = viewModel::updateAgreement
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = form.agreed,
                onCheckedChange = null,
                enabled = enabled
            )
            Text("I agree on blabla.")
        }
        if (form.showAgreementWarning) Text("약관 동의가 필요합니다.", color = errorColor)
        Button(
            onClick = viewModel::submit,
            modifier = Modifier.fillMaxWidth().testTag("signup_submit"),
            enabled = form.canSubmit
        ) {
            Text("Submit")
        }
        if (form.advice.isNotEmpty()) Text(form.advice, color = errorColor)
        TextButton(
            onClick = toGreeting,
            modifier = Modifier.testTag("signup_back"),
            enabled = enabled
        ) {
            Text("처음으로")
        }
    }
}

@Composable
private fun CheckableField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    placeholder: String,
    tag: String,
    enabled: Boolean,
    check: DuplicateCheck?,
    focused: Boolean,
    onFocus: (Boolean) -> Unit,
    onCheck: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.weight(1f).testTag(tag).focusRequester(focusRequester)
                .onFocusChanged { onFocus(it.isFocused) },
            enabled = enabled,
            label = { Text(label) },
            placeholder = { Text(placeholder) },
            singleLine = true
        )
        OutlinedButton(
            onClick = {
                focusRequester.requestFocus()
                onCheck()
            },
            modifier = Modifier.testTag("${tag}_check"),
            enabled = enabled
        ) {
            Text("중복 확인")
        }
    }
    if (!focused && check != DuplicateCheck.AVAILABLE) return
    val message = when (check) {
        DuplicateCheck.AVAILABLE -> "사용 가능한 ${label}입니다."
        DuplicateCheck.DUPLICATE -> "이미 존재하는 ${label}입니다."
        DuplicateCheck.ERROR -> "서버 통신 오류가 발생했습니다."
        DuplicateCheck.EMPTY -> "${label}를 입력해주세요."
        null -> return
    }
    val color = if (check == DuplicateCheck.AVAILABLE) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.error
    Text(message, color = color)
}
