package com.ssafy.travelmate

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat.startActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ssafy.travelmate.base.SessionExpiry
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.kakao.sdk.common.util.Utility
import com.ssafy.travelmate.screens.users.GreetingScreen
import com.ssafy.travelmate.screens.users.LoginScreen
import com.ssafy.travelmate.screens.users.OAuthNicknameScreen
import com.ssafy.travelmate.screens.users.SignupScreen
import com.ssafy.travelmate.util.ui.UtilTheme
import com.ssafy.travelmate.ui.theme.TravelMateTheme
import com.ssafy.travelmate.util.events.GlobalEventBus
import com.ssafy.travelmate.viewmodels.greeting.GreetingViewModel
import com.ssafy.travelmate.viewmodels.login.LoginViewModel
import dagger.hilt.android.AndroidEntryPoint

internal const val OPEN_LOGIN = "open_login"

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        /*For Debug*/
        val keyHash = Utility.getKeyHash(this)
        Log.d("keyhash","keyhash:${keyHash}");

        setContent {
            TravelMateTheme(dynamicColor = false) {
                TravelMateApp(intent.getBooleanExtra(OPEN_LOGIN, false))
            }
        }
    }
}

@Composable
fun TravelMateApp(openLogin: Boolean = false) {
    val navController = rememberNavController()
    val backgroundBrush = UtilTheme().generateGradientBackground()
    val context = LocalContext.current

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            GlobalEventBus.sessionExpiredEvent.collect { reason ->
                val message = when (reason) {
                    SessionExpiry.TEMP_TOKEN -> "가입 시간이 초과되었습니다. 처음부터 다시 시도해주세요."
                    SessionExpiry.REFRESH_TOKEN -> "로그인이 만료되었습니다. 다시 로그인해주세요."
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                if (reason == SessionExpiry.TEMP_TOKEN) {
                    navController.navigateToGreeting()
                } else {
                    navController.navigate("login") {
                        popUpTo(navController.graph.id)
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    // Scafold는 fab, 상단 바 하단바를 제공 / 화면의 뼈대
    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundBrush)
                .padding(innerPadding)
        ){
            NavigatedScreens(
                navController = navController,
                context = context,
                openLogin = openLogin
            )

        }
    }
}

@Composable
fun NavigatedScreens(
    navController: NavHostController,
    context: Context,
    openLogin: Boolean
){

    NavHost(
        navController = navController,
        startDestination = if (openLogin) "login" else "greeting",
    ){
        composable("greeting"){
            GreetingScreen(
                viewModel = hiltViewModel<GreetingViewModel>(),
                toHome = { navController.navigateToHome() },
                toOAuthSignup = { tempToken -> navController.navigateToOAuthSignup(tempToken) },
                onClickLogin = {navController.navigate("login")},
                onClickSignUp = {navController.navigate("signup")}
            )
        }
        composable("login"){
            LoginScreen(
                toHome = {navController.navigateToHome()},
                toGreeting = {navController.navigateToGreeting()}
            )

        }
        composable("oauth_signup/{tempToken}"){ backStackEntry -> //greetingScreen에서 받아서 path에 넣는다.
            val tempToken = backStackEntry.arguments?.getString("tempToken") ?: ""
            OAuthNicknameScreen(
                tempToken = tempToken,
                viewModel = hiltViewModel<LoginViewModel>(),
                toHome = { navController.navigateToHome() }
            )
        }
        composable("signup"){
            SignupScreen(
                toGreeting = {navController.navigateToGreeting()},
                toLogin = {navController.navigateToLogin()}
            )
        }
        composable("home_activity_launcher"){
            //HomeScreen()
            LaunchedEffect(Unit) {
                val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                val intent = Intent(context, HomeActivity::class.java)
                intent.addFlags(flags)
                startActivity(context, intent, null)
            }
        }

    }
}

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    Text(
        text = "Welcome to $name!",
        modifier = modifier
    )
}

/***********navigateion 람다 함수 ***********/
fun NavController.navigateToHome() {
    //백스택 뺴버림
    this.navigate("home_activity_launcher") {
        //launchSingleTop = true
       // popUpTo("greeting") { inclusive = true } //이전의 화면기록을 지운다
    }
}
fun NavController.navigateToGreeting() {
    this.navigate("greeting") {
        popUpTo(graph.id)
        launchSingleTop = true
    }
}
fun NavController.navigateToSignUp() {
    this.navigate("signup") {
        launchSingleTop = true;
    }
}
fun NavController.navigateToLogin() {
    this.navigate("login") {
        popUpTo("signup") { inclusive = true }
        launchSingleTop = true
    }
}
fun NavController.navigateToOAuthSignup(tempToken: String) {
    this.navigate("oauth_signup/$tempToken") {
        launchSingleTop = true
    }
}
/***********navigateion 람다 함수 ***********/
