// SPDX-License-Identifier: GPL-3.0-or-later
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "io.github.opendryfire"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.opendryfire"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Unsigned unless a keystore is configured (see README.md, "Release signing"); debug signing is used for local test APKs.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    lint {
        warningsAsErrors = false
        abortOnError = true
        error += listOf("SetWorldReadable", "SetWorldWritable", "UnsafeImplicitIntentLaunch", "TrustAllX509TrustManager", "AllowBackup")
    }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
    testOptions { unitTests.isIncludeAndroidResources = true }
    dependenciesInfo {
        // No Google-encrypted dependency blob in the APK (F-Droid friendliness, reproducibility).
        includeInApk = false
        includeInBundle = false
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // JVM UI smoke tests of the real app (Robolectric): never part of the APK.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
}

/**
 * Least-privilege gate (IMPLEMENTATION_PLAN §11.1): fails the build if the merged release manifest
 * requests any permission outside the reviewed allowlist.
 */
val allowedPermissions = setOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO", "android.permission.VIBRATE")
val verifyPermissions by tasks.registering {
    group = "verification"
    description = "Fails if the merged release manifest requests a permission outside the allowlist."
    dependsOn("processReleaseMainManifest")
    val manifestDir = layout.buildDirectory.dir("intermediates/merged_manifest/release")
    doLast {
        val file = manifestDir.get().asFileTree.matching { include("**/AndroidManifest.xml") }.singleFile
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
        val ns = "http://schemas.android.com/apk/res/android"
        val nodes = doc.getElementsByTagName("uses-permission")
        val found = (0 until nodes.length).map { nodes.item(it).attributes.getNamedItemNS(ns, "name").nodeValue }
        // The app's own signature-level permissions (e.g. androidx.core's DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION)
        // can only be held by apps signed with our key; they grant nothing to anyone else.
        val declared = doc.getElementsByTagName("permission")
        val ownSignature = (0 until declared.length).map { declared.item(it).attributes }
            .filter { it.getNamedItemNS(ns, "protectionLevel")?.nodeValue == "signature" }
            .map { it.getNamedItemNS(ns, "name").nodeValue }.toSet()
        val extra = found.filterNot { it in allowedPermissions || it in ownSignature }
        if (extra.isNotEmpty()) throw GradleException("Forbidden permissions in merged manifest: $extra")
        println("Permissions OK: $found")
    }
}
tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(verifyPermissions) }
