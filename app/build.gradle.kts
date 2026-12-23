import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.inventory.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.inventory.app"
        minSdk = 31
        targetSdk = 35
        versionCode = 4
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // ponytail: signed with this computer's debug key. Android rejects updates signed with another key, so a move
            // to a real key makes every user uninstall first. Until then, back up ~/.android/debug.keystore.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

/** Copies the notices that prebuilt libraries carry into the app, because Android leaves them out of the APK. */
abstract class CopyLibraryNotices : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val libraries: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = outputDir.get().asFile.apply { deleteRecursively() }.resolve("licenses/bundled").apply { mkdirs() }
        val seen = mutableSetOf<String>()
        for (library in libraries.files.sortedBy { it.name }) {
            val text = ZipFile(library).use { zip ->
                listOf("LICENSE", "THIRD_PARTY_NOTICE.txt", "third_party_licenses.txt").mapNotNull(zip::getEntry)
                    .joinToString("\n\n") { entry -> zip.getInputStream(entry).use { it.readBytes().decodeToString() } }
            }
            if (text.isNotBlank() && seen.add(text)) target.resolve("${library.nameWithoutExtension}.txt").writeText(text)
        }
    }
}

androidComponents {
    onVariants { variant ->
        val task = tasks.register<CopyLibraryNotices>("copy${variant.name.replaceFirstChar(Char::uppercase)}LibraryNotices") {
            libraries.from(
                variant.runtimeConfiguration.incoming.artifactView {
                    attributes { attribute(Attribute.of("artifactType", String::class.java), "aar") }
                    lenient(true)
                }.files.filter { it.extension == "aar" },
            )
        }
        variant.sources.assets?.addGeneratedSourceDirectory(task, CopyLibraryNotices::outputDir)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.partial.content)
    implementation(libs.ktor.server.auto.head.response)
    implementation(libs.ktor.serialization.kotlinx.json)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.video)
    implementation(libs.camerax.view)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)

    implementation(libs.coil.compose)
    implementation(libs.okhttp)
    implementation(libs.commons.net)
    implementation(libs.smbj)
    implementation(libs.zxing.core)
    implementation(libs.androidx.work.runtime)
    implementation(libs.litertlm.android)
    implementation(libs.mlkit.genai.prompt)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.room.testing)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.ftpserver.core)
    testImplementation(libs.androidx.work.testing)
}
