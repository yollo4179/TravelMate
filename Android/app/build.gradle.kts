import java.util.Properties
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id ("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "com.ssafy.travelmate"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ssafy.travelmate"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val envFile = project.rootProject.file(".env")
        val env = Properties().apply {
            if (envFile.exists()) {
                envFile.inputStream().use { load(it) }
            }
        }
        buildConfigField("String", "NAVER_CLIENT_ID", "\"${env.getProperty("NAVER_CLIENT_ID") ?: ""}\"")
        buildConfigField("String", "NAVER_CLIENT_SECRET", "\"${env.getProperty("NAVER_CLIENT_SECRET") ?: ""}\"")
        buildConfigField("String", "KAKAO_NATIVE_APP_KEY", "\"${env.getProperty("KAKAO_NATIVE_APP_KEY") ?: ""}\"")
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"${env.getProperty("GOOGLE_CLIENT_ID") ?: ""}\"")
        val serverUrl = providers.gradleProperty("serverUrl")
            .orElse(env.getProperty("SERVER_URL") ?: "")
            .get()
        buildConfigField("String", "SERVER_URL", "\"$serverUrl\"")


        manifestPlaceholders["naverClientIdScheme"] = "nid${env.getProperty("NAVER_CLIENT_ID") ?: ""}".lowercase()
        manifestPlaceholders["kakaoNativeAppKeyScheme"] = "kakao${env.getProperty("KAKAO_NATIVE_APP_KEY") ?: ""}".lowercase()
        manifestPlaceholders["kakaoNativeAppKey"] = "${env.getProperty("KAKAO_NATIVE_APP_KEY") ?: ""}"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

@CacheableTask
abstract class GenerateLiLiAssets : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val originals: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val source = originals.get().asFile
        val destination = output.get().asFile.resolve("lili")
        destination.mkdirs()
        val catalog = source.resolve("catalog.json")
        val entries = (JsonSlurper().parse(catalog) as Map<*, *>)["assets"] as List<*>
        val files = entries.map { (it as Map<*, *>)["file"] as String }
        require(files.distinct().size == files.size)
        destination.listFiles()?.filter { it.name !in files && it.name != catalog.name }?.forEach { it.delete() }
        catalog.copyTo(destination.resolve(catalog.name), overwrite = true)
        val images = files.map { name -> name to ImageIO.read(source.resolve(name)) }
        var height = 1200
        do {
            images.forEach { (name, original) ->
                val width = original.width * height / original.height
                val scaled = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
                val graphics = scaled.createGraphics()
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                    graphics.drawImage(original, 0, 0, width, height, null)
                } finally {
                    graphics.dispose()
                }
                ImageIO.write(scaled, "png", destination.resolve(name))
            }
            height = height * 9 / 10
        } while (destination.listFiles().orEmpty().sumOf { it.length() } > 20_000_000 && height >= 128)
    }
}

val liLiOriginals = rootProject.layout.projectDirectory.dir("../Resouces/Images/LiLi")
val generateLiLiAssets = tasks.register<GenerateLiLiAssets>("generateLiLiAssets") {
    originals.set(liLiOriginals)
    output.set(layout.buildDirectory.dir("generated/liliAssets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(generateLiLiAssets, GenerateLiLiAssets::output)
}
tasks.withType<Test>().configureEach {
    systemProperty("lili.originals", liLiOriginals.asFile.absolutePath)
    inputs.dir(liLiOriginals)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    implementation("androidx.appcompat:appcompat:1.6.1")
    // 네비게이션
    implementation("androidx.navigation:navigation-compose:2.8.7")


    //retrofit
    // https://github.com/square/retrofit
    implementation ("com.squareup.retrofit2:retrofit:2.9.0")
    // https://github.com/square/okhttp
    implementation ("com.squareup.okhttp3:okhttp:4.9.0")
    // https://github.com/square/retrofit/tree/master/retrofit-converters/gson
    implementation ("com.squareup.retrofit2:converter-gson:2.9.0")
    // https://github.com/square/okhttp/tree/master/okhttp-logging-interceptor
    implementation ("com.squareup.okhttp3:logging-interceptor:4.9.0")


    //Room 의존성 추가
    implementation ("androidx.room:room-runtime:2.7.0")
    annotationProcessor("androidx.room:room-compiler:2.7.0")
    implementation ("androidx.room:room-ktx:2.7.0")
//kapt --> ksp
    ksp("androidx.room:room-compiler:2.7.0")

    //Coil로 이미지 로딩.
    implementation("io.coil-kt:coil-compose:2.5.0")

    //google 계정 연동 의존성
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    // Kakao SDK
    implementation("com.kakao.sdk:v2-all:2.20.1")
    implementation(libs.kakao.sdk.user)


    //네이버 SDK 의존성 추가
    implementation("com.navercorp.nid:oauth:5.9.1")

    //EncryptedSharedPreference 사용을 위한 젯펙 시큐리티 속성 추가
    implementation("androidx.security:security-crypto-ktx:1.1.0-alpha06")

    // Hilt
    implementation("com.google.dagger:hilt-android:2.51.1")
    ksp("com.google.dagger:hilt-compiler:2.51.1")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")

    // --- 아래 테스트 및 디버그 의존성들을 추가해 주세요 ---
    testImplementation(libs.junit)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.9.0")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)

    // 프리뷰 및 레이아웃 인스펙터를 위해 필수
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)


    // 카카오맵 SDK (2D 지도)
    implementation("com.kakao.maps.open:android:2.12.8") // 최신 버전은 디벨로퍼스 문서에서 확인

    // 네트워크 (카카오 로컬 API 호출용)
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")

}
