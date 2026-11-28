plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    `maven-publish`
}

val sdkVersion = providers.gradleProperty("titli.version").get()
// On JitPack the artifact is published under the coordinates JitPack serves for this repository
// (com.github.titli-video-sdk:titli-video-sdk-android:<tag>); anywhere else under com.titliapp.videosdk.
val onJitPack = System.getenv("JITPACK") == "true"
val pubGroup = if (onJitPack) System.getenv("GROUP") ?: "com.github.titli-video-sdk" else "com.titliapp.videosdk"
val pubArtifact = if (onJitPack) System.getenv("ARTIFACT") ?: "titli-video-sdk-android" else "titli-video-sdk"

android {
    namespace = "com.titliapp.videosdk"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "SDK_VERSION", "\"$sdkVersion\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(17) }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

dependencies {
    // Apache-2.0, see NOTICE
    api("io.livekit:livekit-android:2.30.0")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    api(composeBom)
    api("androidx.compose.ui:ui")
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    // android.jar only has org.json stubs; the unit tests run on the JVM with the real implementation.
    testImplementation("org.json:json:20240303")
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = pubGroup
            artifactId = pubArtifact
            version = sdkVersion
            afterEvaluate { from(components["release"]) }
            pom {
                name.set("Titli Video SDK for Android")
                description.set("Metered 1:1 audio and video calls with only an App Key (Quick mode) or a token minted by your backend (Secure mode), plus a prebuilt Jetpack Compose call screen.")
                url.set("https://videosdk.titliapp.com")
                licenses {
                    license {
                        name.set("Titli Video SDK licence (proprietary)")
                        url.set("https://github.com/titli-video-sdk/titli-video-sdk-android/blob/main/LICENSE")
                    }
                }
                developers {
                    developer {
                        name.set("Titli Video SDK")
                        email.set("hello@titliapp.com")
                        organizationUrl.set("https://videosdk.titliapp.com")
                    }
                }
                scm {
                    url.set("https://github.com/titli-video-sdk/titli-video-sdk-android")
                    connection.set("scm:git:https://github.com/titli-video-sdk/titli-video-sdk-android.git")
                }
            }
        }
    }
    repositories {
        maven {
            name = "local"
            url = uri(rootProject.layout.buildDirectory.dir("maven"))
        }
    }
}
