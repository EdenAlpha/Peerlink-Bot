plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Compile only the networking classes under test, without the UI, VPN or game.
val hostFiles = tasks.register<Sync>("prepareHostFiles") {
    from("../app/src/main/java") {
        include("com/peerlink/app/bot/EngineAndroidHost.java")
        include("com/peerlink/app/bot/SoftwareGamepadEvents.java")
        include("com/peerlink/app/bot/BotRenderSurface.java")
        include("com/peerlink/app/bot/GameResourceImportProvider.java")
        include("com/peerlink/app/bot/EngineProcessExitReports.java")
        include("com/peerlink/app/bot/EngineNativeCrashTrace.java")
        include("com/peerlink/app/bot/ProtoFields.java")
    }
    into(layout.buildDirectory.dir("hostFiles"))
}
val udpTests = tasks.register<Sync>("prepareUdpTests") {
    from("../app/src/main/java") {
        include("com/peerlink/app/tunnel/StunBindingForwarder.kt")
        include("com/peerlink/app/tunnel/ReadinessSelector.kt")
        include("com/peerlink/app/tunnel/NativeBackendModels.kt")
        include("com/peerlink/app/tunnel/RoomDiscovery.kt")
        include("com/peerlink/app/tunnel/PacketParser.kt")
        include("com/peerlink/app/tunnel/StunFabricator.kt")
    }
    from("../app/src/test/java") {
        include("com/peerlink/app/tunnel/StunBindingForwarderTest.kt")
        include("com/peerlink/app/tunnel/StunFabricatorChecks.kt")
        include("com/peerlink/app/tunnel/StunFabricatorTest.kt")
    }
    from("../tests/kotlin") {
        include("AppState.kt")
    }
    into(layout.buildDirectory.dir("udpTests"))
}


android {
    namespace = "com.peerlink.enginehosttests"
    compileSdk = 36
    ndkVersion = "27.0.12077973"
    defaultConfig {
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("main").java.srcDir(layout.buildDirectory.dir("hostFiles").get().asFile)
    sourceSets.getByName("androidTest").java.srcDir(layout.buildDirectory.dir("udpTests").get().asFile)
}

tasks.named("preBuild") { dependsOn(hostFiles, udpTests) }

kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
