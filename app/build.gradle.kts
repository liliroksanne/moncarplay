import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.lilyroksanne.mon"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.lilyroksanne.mon"
        minSdk = 27
        targetSdk = 37
        versionCode = 87
        versionName = "2.59.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        
    }

    androidResources { noCompress += "zip" }

    buildTypes {
        release {
            isShrinkResources = true
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

base {
    archivesName.set("Mon-v${android.defaultConfig.versionName}")
}

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.75")
    // Corrutinas (requeridas para usar delay y llamadas asíncronas)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // DocumentFile para manejar SAF
    implementation("androidx.documentfile:documentfile:1.0.1")
// Room (SQLite)
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")



    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}

abstract class VerifySpanishSpeechModelTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val modelZip: RegularFileProperty

    @TaskAction
    fun verify() {
        val file = modelZip.get().asFile
        ZipFile(file).use { zip ->
            check(zip.getEntry("vosk-model-small-es-0.42/am/final.mdl") != null &&
                zip.getEntry("vosk-model-small-es-0.42/conf/model.conf") != null) {
                "El modelo local de reconocimiento en español está incompleto."
            }
        }
    }
}

val verifySpanishSpeechModel = tasks.register<VerifySpanishSpeechModelTask>("verifySpanishSpeechModel") {
    description = "Verifica la integridad del archivo zip del modelo de voz en español"
    group = "verification"
    modelZip.set(layout.projectDirectory.file("src/main/assets/vosk-es-0.42.zip"))
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(verifySpanishSpeechModel) }
