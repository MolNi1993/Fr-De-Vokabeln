import java.util.Properties
import java.util.zip.GZIPInputStream
import java.io.SequenceInputStream
import java.util.Collections

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun props(path: String): Properties? = rootProject.file(path).takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

/**
 * Das Woerterbuch liegt gepackt und in Teilen unter src/main/dictdata (dict.db.gz.00, .01, ...), weil GitHub
 * so grosse Einzeldateien ueber die Web-Schnittstelle nicht annimmt. Beim Bauen wird daraus assets/dict.db.
 * Neu packen: python3 tools/pack_dict.py <dict.db>
 */
abstract class UnpackDict : DefaultTask() {
    @get:InputFiles abstract val parts: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun unpack() {
        val files = parts.files.sortedBy { it.name }
        require(files.isNotEmpty()) { "Woerterbuch-Teile fehlen (src/main/dictdata/dict.db.gz.*)" }
        val out = outputDir.get().file("dict.db").asFile
        out.parentFile.mkdirs()
        val seq = SequenceInputStream(Collections.enumeration(files.map { it.inputStream() }))
        GZIPInputStream(seq.buffered(1 shl 20)).use { inp -> out.outputStream().use { inp.copyTo(it, 1 shl 20) } }
    }
}

val unpackDict = tasks.register<UnpackDict>("unpackDict") {
    parts.from(fileTree("src/main/dictdata") { include("dict.db.gz.*") })
}

// Private Ausgabe nur, wenn private-flavor.properties vorhanden ist (nicht Teil des GitHub-Quellcodes).
val privateFlavor = props("private-flavor.properties")
// Signaturschluessel liegen ausserhalb des veroeffentlichten Quellcodes im Ordner signing/.
val privatSigning = props("signing/privat.properties")
val githubSigning = props("signing/github.properties")

android {
    namespace = "app.frvokabeln"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "5.0"
        // Nur arm64 (aktuelle Android-Geraete); spart ~45 MB native ML-Kit-Bibliotheken anderer Architekturen
        ndk { abiFilters += listOf("arm64-v8a") }
        // nur die 11 Oberflaechensprachen behalten
        resourceConfigurations += listOf("de", "en", "zh", "hi", "es", "fr", "ar", "bn", "pt", "ru", "ur")
    }

    signingConfigs {
        fun Properties.toConfig(name: String) = create(name) {
            storeFile = rootProject.file("signing/" + getProperty("storeFile"))
            storePassword = getProperty("storePassword")
            keyAlias = getProperty("keyAlias")
            keyPassword = getProperty("keyPassword")
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
        privatSigning?.toConfig("privat")
        githubSigning?.toConfig("github")
    }

    flavorDimensions += "edition"
    productFlavors {
        create("github") {
            dimension = "edition"
            applicationId = "app.frvokabeln"
            resValue("string", "app_name", "Fr Vokabeln")
            buildConfigField("String", "PREFS_NAME", "\"frvokabeln\"")
            buildConfigField("String", "OUTPUT_FOLDER", "\"Fr Vokabeln\"")
            buildConfigField("String", "EXPORT_PREFIX", "\"FrVokabeln\"")
            buildConfigField("String", "LOG_PREFIX", "\"frvokabeln\"")
            signingConfigs.findByName("github")?.let { signingConfig = it }
        }
        if (privateFlavor != null) create("privat") {
            dimension = "edition"
            val p = privateFlavor
            applicationId = p.getProperty("applicationId")
            versionNameSuffix = p.getProperty("versionNameSuffix")
            resValue("string", "app_name", p.getProperty("appName"))
            buildConfigField("String", "PREFS_NAME", "\"" + p.getProperty("prefsName") + "\"")
            buildConfigField("String", "OUTPUT_FOLDER", "\"" + p.getProperty("outputFolder") + "\"")
            buildConfigField("String", "EXPORT_PREFIX", "\"" + p.getProperty("exportPrefix") + "\"")
            buildConfigField("String", "LOG_PREFIX", "\"" + p.getProperty("logPrefix") + "\"")
            manifestPlaceholders["legacyLauncher"] = p.getProperty("legacyLauncher")
            signingConfigs.findByName("privat")?.let { signingConfig = it }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        buildConfig = true
        viewBinding = true
        resValues = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2g"
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            it.systemProperty("readmeScreenshots", (project.findProperty("readmeScreenshots") ?: "false").toString())
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(unpackDict, UnpackDict::outputDir)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    implementation("com.google.mlkit:translate:17.0.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.xerial:sqlite-jdbc:3.46.1.3")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
