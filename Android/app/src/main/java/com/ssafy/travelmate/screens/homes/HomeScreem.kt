package com.ssafy.travelmate.screens.homes

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
fun HomeScreen(
    meViewModel: com.ssafy.travelmate.viewmodels.users.MeViewModel,
    homeViewModel: HomeViewModel,
    onLogout: () -> Unit
){
    val currentUser by meViewModel.currentUser.collectAsState()
    val loggingOut by homeViewModel.loggingOut.collectAsState()

    Text(
        text = "Home Screen",
        color =Color.Red,
        style = MaterialTheme.typography.titleLarge
    )

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (currentUser != null) {
                Text("안녕하세요, ${currentUser?.name}님!",
                    style = MaterialTheme.typography.headlineMedium,
                    color =Color.Red
                )
                Text(
                    "이메일: ${currentUser?.email}",
                            color =Color.Red
                )
            } else {
                Text("유저 정보를 불러오는 중...")
            }
            Spacer(modifier = Modifier.height(32.dp))
            Button(
                onClick = { homeViewModel.logout(onLogout) },
                enabled = !loggingOut,
                modifier = Modifier.testTag("home_logout")
            ) {
                Text("로그아웃")
            }
        }
    }
}
