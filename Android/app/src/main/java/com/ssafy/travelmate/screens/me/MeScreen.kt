package com.ssafy.travelmate.screens.me

import androidx.compose.runtime.Composable
import com.ssafy.travelmate.viewmodels.users.MeViewModel
import androidx.hilt.navigation.compose.hiltViewModel
import com.ssafy.travelmate.screens.homes.HomeScreen
import com.ssafy.travelmate.screens.homes.HomeViewModel

@Composable
fun MeScreen(
    viewModel: MeViewModel,
    onLogout: () -> Unit,
    homeViewModel: HomeViewModel = hiltViewModel()
) {
    HomeScreen(viewModel, homeViewModel, onLogout)
}
