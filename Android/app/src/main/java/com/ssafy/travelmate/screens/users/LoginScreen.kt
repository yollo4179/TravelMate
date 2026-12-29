package com.ssafy.travelmate.screens.users

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.ssafy.travelmate.util.states.LoginState
import com.ssafy.travelmate.viewmodels.login.LoginViewModel

@Composable
fun LoginScreen(
    toHome: () -> Unit,
    toGreeting: () -> Unit,
    viewModel: LoginViewModel = hiltViewModel()
) {
    val userId by viewModel.userId.collectAsState()
    val password by viewModel.password.collectAsState()
    val state by viewModel.loginState.collectAsState()
    val enabled = state != LoginState.LoggingIn && state !is LoginState.LoggedIn

    LaunchedEffect(state) {
        if (state is LoginState.LoggedIn) toHome()
    }

    Column(
        modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Travel-Mate", style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(
            value = userId,
            onValueChange = viewModel::updateUserId,
            modifier = Modifier.fillMaxWidth().testTag("login_userId"),
            enabled = enabled,
            label = { Text("아이디") },
            placeholder = { Text("아이디를 입력하세요") },
            singleLine = true
        )
        OutlinedTextField(
            value = password,
            onValueChange = viewModel::updatePassword,
            modifier = Modifier.fillMaxWidth().testTag("login_password"),
            enabled = enabled,
            label = { Text("비밀번호") },
            placeholder = { Text("비밀번호를 입력하세요") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true
        )
        Button(
            onClick = viewModel::loginLocal,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("login_submit")
        ) {
            Text("로그인")
        }
        (state as? LoginState.Failed)?.let {
            Text(it.message, color = MaterialTheme.colorScheme.error)
        }
        TextButton(
            onClick = toGreeting,
            enabled = enabled,
            modifier = Modifier.testTag("login_back")
        ) {
            Text("처음으로")
        }
    }
}
