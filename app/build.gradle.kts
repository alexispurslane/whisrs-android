import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("jacoco")
}

val generatedNetSecDir = layout.buildDirectory.dir("generated/res/networkSecurity")

android {
    namespace = "dev.alexispurslane.whisrs"
    compileSdk = 36
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "dev.alexispurslane.whisrs"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        val defaultServerUrl = (project.findProperty("whisrs.defaultServerUrl") as String?)
            ?: "ws://10.0.2.2:8772/realtime"
        val defaultModel = (project.findProperty("whisrs.defaultModel") as String?)
            ?: "sov-transcribe-1"
        val defaultKnownModels = (project.findProperty("whisrs.knownModels") as String?)
            ?: "sov-transcribe-1,nemotron-en,parakeet-tdt-clause,parakeet-eou"
        val escapedUrl = defaultServerUrl.replace("\\", "\\\\").replace("\"", "\\\"")
        val escapedModel = defaultModel.replace("\\", "\\\\").replace("\"", "\\\"")
        val escapedKnownModels = defaultKnownModels.replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$escapedUrl\"")
        buildConfigField("String", "DEFAULT_MODEL", "\"$escapedModel\"")
        buildConfigField("String", "KNOWN_MODELS", "\"$escapedKnownModels\"")
    }

    sourceSets["main"].res.srcDir(generatedNetSecDir)

    buildTypes {
        release {
            isMinifyEnabled = false
        }
        debug {
            enableUnitTestCoverage = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0")
    implementation("androidx.savedstate:savedstate-ktx:1.3.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.18.1")
}

jacoco {
    toolVersion = "0.8.12"
}

val generateNetworkSecurityConfig = tasks.register("generateNetworkSecurityConfig") {
    val defaultServerUrl = (project.findProperty("whisrs.defaultServerUrl") as String?)
        ?: "ws://10.0.2.2:8772/realtime"
    val extraDomainsRaw = (project.findProperty("whisrs.cleartextDomains") as String?) ?: ""
    inputs.property("defaultServerUrl", defaultServerUrl)
    inputs.property("cleartextDomains", extraDomainsRaw)
    outputs.dir(generatedNetSecDir)

    doLast {
        val entries = linkedMapOf<String, Boolean>(
            "ts.net" to true,
            "10.0.2.2" to false,
            "127.0.0.1" to false,
            "localhost" to false,
        )
        fun addHost(raw: String) {
            val host = raw.trim().removePrefix("[").removeSuffix("]")
            if (host.isEmpty()) return
            val isIpOrLocal = host.equals("localhost", ignoreCase = true) ||
                host.all { it.isDigit() || it == '.' || it == ':' }
            entries.putIfAbsent(host, !isIpOrLocal)
        }
        try {
            val uri = URI(defaultServerUrl.trim())
            if (uri.scheme.equals("ws", ignoreCase = true) && !uri.host.isNullOrBlank()) {
                addHost(uri.host)
            }
        } catch (_: Exception) {
            // Invalid URL is handled at runtime by validateSettings.
        }
        extraDomainsRaw.split(',').forEach(::addHost)

        fun xmlEscape(s: String): String = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

        val xmlDir = generatedNetSecDir.get().dir("xml").asFile
        xmlDir.mkdirs()
        val domainLines = entries.entries.joinToString("\n") { (host, subs) ->
            """        <domain includeSubdomains="$subs">${xmlEscape(host)}</domain>"""
        }
        xmlDir.resolve("network_security_config.xml").writeText(
            """
            |<?xml version="1.0" encoding="utf-8"?>
            |<network-security-config>
            |    <base-config cleartextTrafficPermitted="false" />
            |    <!-- VPN traffic (Tailscale/NetBird) is WireGuard-encrypted; allow ws:// to configured hosts and loopback. -->
            |    <domain-config cleartextTrafficPermitted="true">
            |$domainLines
            |    </domain-config>
            |</network-security-config>
            |
            """.trimMargin()
        )
    }
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(generateNetworkSecurityConfig)
}

tasks.register<JacocoReport>("jacocoCoreReport") {
    dependsOn("testDebugUnitTest")

    reports {
        xml.required.set(true)
        html.required.set(true)
    }

    val coreClasses = fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) {
        include("dev/alexispurslane/whisrs/core/**")
    }
    classDirectories.setFrom(coreClasses)
    sourceDirectories.setFrom(files("src/main/java"))
    executionData.setFrom(
        fileTree(layout.buildDirectory) {
            include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
            include("jacoco/testDebugUnitTest.exec")
        }
    )
}
