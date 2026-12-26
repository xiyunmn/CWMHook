import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val majorVersion = 2
val minorVersion = 0
val patchVersion = 1

val baseVersionName = "$majorVersion.$minorVersion.$patchVersion"
val gitCommitCount = providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("git", "-c", "safe.directory=${rootProject.projectDir.invariantSeparatorsPath}", "rev-list", "--count", "HEAD")
}.standardOutput.asText.get().trim().toInt()
val revisionVersionCode = 100_000 + gitCommitCount * 2
val ciRevision = providers.gradleProperty("CI_VERSION_NAME").orNull
require(ciRevision == null || ciRevision.matches(Regex("r$gitCommitCount[.][0-9a-f]{7,40}"))) {
    "CI_VERSION_NAME must be r$gitCommitCount.<short SHA> for this checkout."
}
val ciVersionName = ciRevision?.let { "$baseVersionName.$it" }

fun versionNameForBuildType(buildType: String) = ciVersionName ?: when (buildType) {
    "debug" -> "$baseVersionName-debug"
    "beta" -> "$baseVersionName-beta"
    else -> baseVersionName
}

fun versionCodeForBuildType(buildType: String) =
    revisionVersionCode + if (buildType == "release" && ciVersionName == null) 1 else 0

fun apkFileNameForBuildType(buildType: String) =
    if (ciVersionName != null) "CWMHook-$ciVersionName.apk" else "CWMHook-v$baseVersionName-$buildType.apk"

android {
    namespace = "com.xiyunmn.cwmhook"
    compileSdk = 37

    buildFeatures {
        buildConfig = true
        compose = true
    }

    val releaseStoreFile = providers.gradleProperty("RELEASE_STORE_FILE").orNull
    val releaseStorePassword = providers.gradleProperty("RELEASE_STORE_PASSWORD").orNull
    val releaseKeyAlias = providers.gradleProperty("RELEASE_KEY_ALIAS").orNull
    val releaseKeyPassword = providers.gradleProperty("RELEASE_KEY_PASSWORD").orNull
    val releaseSigningProvided = listOf(
        releaseStoreFile,
        releaseStorePassword,
        releaseKeyAlias,
        releaseKeyPassword,
    ).all { !it.isNullOrBlank() }
    val releaseSigningPartiallyProvided = listOf(
        releaseStoreFile,
        releaseStorePassword,
        releaseKeyAlias,
        releaseKeyPassword,
    ).any { !it.isNullOrBlank() }

    if (releaseSigningProvided) {
        signingConfigs {
            create("release") {
                storeFile = file(requireNotNull(releaseStoreFile))
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    } else if (releaseSigningPartiallyProvided) {
        project.logger.warn(
            "[CWMHook] Release signing properties are incomplete; beta/release builds will be unsigned."
        )
    }

    defaultConfig {
        applicationId = "com.xiyunmn.cwmhook"
        minSdk = 28
        targetSdk = 37
        versionCode = versionCodeForBuildType("release")
        versionName = ciVersionName ?: baseVersionName
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-debug"
            isDebuggable = true
            isMinifyEnabled = false
            isShrinkResources = false
        }

        create("beta") {
            versionNameSuffix = "-beta"
            signingConfig = signingConfigs.findByName("release")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            matchingFallbacks += listOf("release")
        }

        release {
            signingConfig = signingConfigs.findByName("release")
            if (signingConfig == null) {
                project.logger.lifecycle(
                    "[CWMHook] :app:release uses unsigned output (no release keystore configured)."
                )
            }
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        val buildType = variant.buildType ?: "release"
        if (buildType == "release") {
            // 手动发行与分支 CI 共用这个变体，保留所有支持的 ABI。
            check(variant.isMinifyEnabled && variant.shrinkResources)
            variant.packaging.dex.useLegacyPackaging.set(true)
            variant.packaging.jniLibs.useLegacyPackaging.set(true)
            variant.androidResources.localeFilters.addAll("zh", "en")
        }
        val moduleVersionName = versionNameForBuildType(buildType)
        variant.outputs.forEach { output ->
            output.versionName.set(moduleVersionName)
            output.versionCode.set(versionCodeForBuildType(buildType))
            output.outputFileName.set(apkFileNameForBuildType(buildType))
        }

        val suffix = variant.name.replaceFirstChar { it.uppercase() }
        tasks.withType<Sync>().matching { it.name == "process${suffix}JavaRes" }.configureEach {
            inputs.property("moduleVersionName", moduleVersionName)
            filteringCharset = "UTF-8"
            filesMatching("META-INF/xposed/module.prop") {
                filter { line -> if (line.startsWith("version=")) "version=$moduleVersionName" else line }
            }
        }
    }
}

val validateModulePropVersion = tasks.register("validateModulePropVersion") {
    val xposed = layout.projectDirectory.dir("src/main/resources/META-INF/xposed")
    val moduleProp = xposed.file("module.prop").asFile
    val javaInit = xposed.file("java_init.list").asFile
    val nativeInit = xposed.file("native_init.list").asFile
    inputs.files(moduleProp, javaInit, nativeInit)
    inputs.property("baseVersionName", baseVersionName)
    val expectedVersion = baseVersionName

    doLast {
        val entries = javaInit.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        if (entries != listOf("com.xiyunmn.cwmhook.entry.CiweiMaoHookModule") || nativeInit.exists()) {
            throw GradleException("CWMHook requires CiweiMaoHookModule as its only Xposed entry point.")
        }

        val properties = Properties().apply { moduleProp.reader().use(::load) }
        val expected = mapOf(
            "version" to expectedVersion,
            "minApiVersion" to "102",
            "targetApiVersion" to "102",
            "autoHotReload" to "true",
        )
        for ((key, value) in expected) {
            val actual = properties.getProperty(key)
            if (actual != value) throw GradleException("module.prop requires $key=$value, found $actual")
        }
    }
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(validateModulePropVersion)
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    lintChecks("io.github.libxposed:lint:1.0.0")
    implementation("org.luckypray:dexkit:2.3.0")
    implementation("androidx.compose.ui:ui:1.11.2")
    implementation("androidx.compose.foundation:foundation:1.11.2")
    implementation("androidx.compose.animation:animation:1.11.2")
    implementation("androidx.lifecycle:lifecycle-runtime:2.11.0")
    implementation("androidx.savedstate:savedstate:1.4.0")
    implementation("androidx.navigationevent:navigationevent-compose:1.1.2")
    implementation("io.github.suqi8.coui.kmp:coui-ui-android:2.3.0")
    implementation("io.github.suqi8.coui.kmp:coui-preference-android:2.3.0")
    implementation("com.composables:icons-lucide-android:2.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
