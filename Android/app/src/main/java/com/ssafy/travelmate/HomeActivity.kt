package com.ssafy.travelmate

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.ssafy.travelmate.conversation.ConversationScreen
import com.ssafy.travelmate.conversation.ConversationViewModel
import com.ssafy.travelmate.screens.me.MeScreen
import com.ssafy.travelmate.screens.me.TravelPlanningScreen
import com.ssafy.travelmate.ui.theme.TravelMateTheme
import com.ssafy.travelmate.util.events.GlobalEventBus
import com.ssafy.travelmate.viewmodels.search.SearchViewModel
import com.ssafy.travelmate.viewmodels.search.TravelPlanningViewModel
import com.ssafy.travelmate.viewmodels.users.MeViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class HomeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                GlobalEventBus.sessionExpiredEvent.collect {
                    Toast.makeText(
                        this@HomeActivity,
                        "로그인이 만료되었습니다. 다시 로그인해주세요.",
                        Toast.LENGTH_SHORT
                    ).show()
                    openLogin()
                }
            }
        }

        setContent {
            TravelMateTheme(dynamicColor = false) {
                TravelMateAppHome(onLogout = ::openLogin)
            }
        }
    }

    internal fun openLogin() {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(OPEN_LOGIN, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        startActivity(intent)
    }
}

private enum class HomeTab(val label: String, val icon: ImageVector) {
    CHAT("대화", Icons.Default.Face),
    PLAN("일정", Icons.Default.DateRange),
    PROFILE("나", Icons.Default.Person)
}

@Composable
fun TravelMateAppHome(onLogout: () -> Unit) {
    val navController = rememberNavController()
    val entry by navController.currentBackStackEntryAsState()
    val conversation = hiltViewModel<ConversationViewModel>()
    val search = hiltViewModel<SearchViewModel>()
    val planning = hiltViewModel<TravelPlanningViewModel>()
    val profile = hiltViewModel<MeViewModel>()
    val state by conversation.state.collectAsStateWithLifecycle()
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        conversation.onPermissionResult(it.values.any { granted -> granted })
    }
    LaunchedEffect(state.permissionRequested) {
        if (state.permissionRequested) {
            conversation.permissionLaunched()
            permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            NavigationBar {
                HomeTab.entries.forEach { tab ->
                    NavigationBarItem(
                        modifier = Modifier.testTag("tab_${tab.name}"),
                        selected = entry?.destination?.route == tab.name,
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                        onClick = {
                            navController.navigate(tab.name) {
                                popUpTo(navController.graph.startDestinationId) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    )
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = HomeTab.CHAT.name,
            modifier = Modifier.padding(padding)
        ) {
            composable(HomeTab.CHAT.name) { ConversationScreen(conversation) }
            composable(HomeTab.PLAN.name) { TravelPlanningScreen(planning, search) }
            composable(HomeTab.PROFILE.name) { MeScreen(profile, onLogout) }
        }
    }
}
