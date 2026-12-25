plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.agdroid"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.agdroid"
        minSdk = 29
        targetSdk = 37
        versionCode = 16
        versionName = "0.12.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // релизная подпись: ключ вне репозитория (~/.config/agdroid/release.jks), пароль даёт scripts/release.sh
    // из связки ключей macOS через переменную окружения. Без пароля релиз собирается неподписанным.
    val releasePass = System.getenv("AGDROID_KS_PASS")
    signingConfigs {
        if (releasePass != null) create("release") {
            storeFile = file(System.getenv("AGDROID_KS_FILE") ?: (System.getProperty("user.home") + "/.config/agdroid/release.jks"))
            storePassword = releasePass
            keyAlias = "agdroid"
            keyPassword = releasePass
        }
    }

    buildTypes {
        // карта покрытия (scripts/coverage-map.sh): JaCoCo только по -Pcoverage, обычный прогон тестов без него быстрее
        debug { enableUnitTestCoverage = project.hasProperty("coverage") }
        release {
            // R8 ужимает (иконки Compose, лишнее из AndroidX), но не переименовывает; sshlib, Termux, Tink — целиком
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
            // проверка ужатой сборки поверх отладочной без потери сопряжения: -Pr8check подписывает её отладочным ключом
            if (project.hasProperty("r8check")) signingConfig = signingConfigs.getByName("debug")
        }
    }

    testOptions {
        // Robolectric читает ресурсы и манифест приложения
        unitTests.isIncludeAndroidResources = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.biometric) // окно отпечатка или PIN для ключа телефона (DeviceKey.gate)
    implementation(libs.androidx.webkit) // профили WebView: свои куки у страниц --persistent и у каждой обычной
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.coroutines.android)
    implementation(project(":terminal"))
    implementation(libs.sshlib)
    implementation(libs.tink) // Ed25519 для одноразового ключа сопряжения; у sshlib он только runtime
    implementation(libs.kotlinx.serialization.json)
    // QR-код сопряжения: CameraX и ZXing, без Google Play services (F-Droid, телефоны без Google)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
    // интеграционные: настоящий ssh-сервер в JVM с подставным agtermctl
    testImplementation(libs.sshd.core)
    testImplementation(libs.eddsa)
    // UI на JVM (Robolectric)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    // e2e на телефоне
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.uiautomator)
    // Compose UI Test тянет старый Espresso, который ломается на Android 17 (нет InputManager.getInstance)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
}

// История изменений в приложении (Настройки ▸ О приложении): оба CHANGELOG кладутся в assets/changelog при сборке
abstract class ChangelogAssets : DefaultTask() {
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:OutputDirectory abstract val out: DirectoryProperty
    @TaskAction fun copy() {
        val dir = out.get().asFile.resolve("changelog")
        dir.deleteRecursively(); dir.mkdirs()
        sources.forEach { it.copyTo(dir.resolve(it.name), overwrite = true) }
    }
}
val changelogAssets = tasks.register<ChangelogAssets>("changelogAssets") {
    sources.from(rootProject.file("CHANGELOG.md"), rootProject.file("CHANGELOG.ru.md"))
}
androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(changelogAssets, ChangelogAssets::out) }
}

// Тесты на JVM гоняем на Java 21 (требование Robolectric для свежих SDK), сборка остаётся на 17
tasks.withType<Test>().configureEach {
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

// Robolectric грузит классы приложения своим загрузчиком: без includeNoLocationClasses JaCoCo не видит в них ни строки
if (project.hasProperty("coverage")) apply(plugin = "jacoco")
if (project.hasProperty("coverage")) tasks.withType<Test>().configureEach {
    extensions.getByType<JacocoTaskExtension>().apply {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}
