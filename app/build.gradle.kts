plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.example"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.hypnotix.iptv"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "1.5.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("releaseConfig") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("releaseConfig")
            ndk {
                debugSymbolLevel = "FULL"
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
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
    sourceSets {
        getByName("main") {
            java.setSrcDirs(emptyList<File>())
            kotlin.setSrcDirs(listOf(file("src/main/kotlin")))
        }
    }
}

tasks.matching { it.name.startsWith("ksp") }.configureEach {
    enabled = false
}

tasks.matching { it.name == "dexBuilderDebug" }.configureEach {
    outputs.upToDateWhen { false }
    doLast {
        val outDir = layout.buildDirectory.dir("intermediates/project_dex_archive/debug/dexBuilderDebug/out").get().asFile
        File(outDir, "com/example/BuildConfig.dex").delete()
    }
}

tasks.matching { it.name in listOf("mergeProjectDexDebug", "packageDebug") }.configureEach {
    outputs.upToDateWhen { false }
}

tasks.matching { it.name == "packageDebug" }.configureEach {
    doFirst {
        layout.buildDirectory.dir("intermediates/incremental/packageDebug").get().asFile.deleteRecursively()
    }
}

tasks.matching { it.name == "mergeProjectDexDebug" }.configureEach {
    doLast {
        val outDir = layout.buildDirectory.dir("intermediates/dex/debug/mergeProjectDexDebug").get().asFile
        val precompiledDir = file("precompiled-dex")
        for (i in 2..11) {
            val srcDex = File(precompiledDir, "classes$i.dex")
            if (srcDex.exists()) {
                val bucketDir = File(outDir, "${i + 18}")
                bucketDir.mkdirs()
                srcDex.copyTo(File(bucketDir, "classes.dex"), overwrite = true)
            }
        }
    }
}

tasks.matching { it.name == "dexBuilderRelease" }.configureEach {
    outputs.upToDateWhen { false }
    doLast {
        val outDir = layout.buildDirectory.dir("intermediates/project_dex_archive/release/dexBuilderRelease/out").get().asFile
        File(outDir, "com/example/BuildConfig.dex").delete()
    }
}

tasks.matching { it.name in listOf("minifyReleaseWithR8", "mergeDexRelease", "packageRelease", "buildReleasePreBundle", "packageReleaseBundle") }.configureEach {
    outputs.upToDateWhen { false }
}

tasks.matching { it.name == "packageRelease" }.configureEach {
    doFirst {
        layout.buildDirectory.dir("intermediates/incremental/packageRelease").get().asFile.deleteRecursively()
    }
}

tasks.matching { it.name == "minifyReleaseWithR8" }.configureEach {
    doFirst {
        val outDir = layout.buildDirectory.dir("intermediates/dex/release/minifyReleaseWithR8").get().asFile
        if (outDir.exists()) {
            outDir.listFiles()?.filter { it.name.endsWith(".dex") }?.forEach { it.delete() }
        }
    }
    doLast {
        val defaultOutDir = layout.buildDirectory.dir("intermediates/dex/release/minifyReleaseWithR8").get().asFile
        val outDir = if (File(defaultOutDir, "classes.dex").exists()) {
            defaultOutDir
        } else {
            outputs.files.files.firstOrNull { it.isDirectory && File(it, "classes.dex").exists() } ?: defaultOutDir
        }
        outDir.mkdirs()
        val precompiledDir = file("precompiled-dex")
        var nextIdx = (outDir.listFiles()?.count { it.name.endsWith(".dex") } ?: 1) + 1
        for (i in 2..11) {
            val srcDex = File(precompiledDir, "classes$i.dex")
            if (srcDex.exists()) {
                srcDex.copyTo(File(outDir, "classes$nextIdx.dex"), overwrite = true)
                nextIdx++
            }
        }
    }
}

tasks.matching { it.name == "mergeDexRelease" }.configureEach {
    doFirst {
        val outDir = layout.buildDirectory.dir("intermediates/dex/release/mergeDexRelease").get().asFile
        if (outDir.exists()) {
            outDir.listFiles()?.filter { it.name.endsWith(".dex") }?.forEach { it.delete() }
        }
    }
    doLast {
        val outDir = layout.buildDirectory.dir("intermediates/dex/release/mergeDexRelease").get().asFile
        val precompiledDir = file("precompiled-dex")
        var nextIdx = (outDir.listFiles()?.count { it.name.endsWith(".dex") } ?: 1) + 1
        for (i in 2..11) {
            val srcDex = File(precompiledDir, "classes$i.dex")
            if (srcDex.exists()) {
                srcDex.copyTo(File(outDir, "classes$nextIdx.dex"), overwrite = true)
                nextIdx++
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)

    // Coil Image Loader
    implementation(libs.coil.compose)
    implementation(libs.coil.svg)

    // Media3 ExoPlayer
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.exoplayer.hls)

    // Room Database
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Networking & Coroutines
    implementation(libs.okhttp)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.firebase:firebase-messaging:24.1.0")
    implementation("com.google.firebase:firebase-analytics:22.1.2")
    implementation("com.google.firebase:firebase-inappmessaging-display:21.0.1")
    implementation("com.google.firebase:firebase-config:22.0.1")
    compileOnly("com.github.bumptech.glide:glide:4.11.0")
    compileOnly("com.caverock:androidsvg-aar:1.4")

    // Google Mobile Ads SDK + UMP Consent + Partner Bidding Mediation Adapters
    implementation(libs.play.services.ads)
    implementation(libs.user.messaging.platform)
    implementation(libs.mediation.facebook)
    implementation(libs.mediation.applovin)
    implementation(libs.mediation.vungle)
    implementation(libs.mediation.unity)
    implementation(libs.mediation.inmobi)
    implementation(libs.mediation.fyber)
    implementation(libs.mediation.ironsource)

    // Google Play Billing Library
    implementation("com.android.billingclient:billing-ktx:8.0.0")

    // Google Play In-App Updates (official Play Store update availability check)
    implementation("com.google.android.play:app-update:2.1.0")
    implementation("com.google.android.play:app-update-ktx:2.1.0")

    testImplementation(libs.junit)
    testImplementation(libs.androidx.junit)
    testImplementation("com.github.bumptech.glide:glide:4.11.0")
    testImplementation("com.caverock:androidsvg-aar:1.4")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
