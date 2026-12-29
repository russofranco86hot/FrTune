plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// dexlib2 arrastra Guava completo; CameraX/ML Kit solo traen el stub vacío «listenablefuture».
// Unificamos a una sola Guava (variante android) y quitamos el stub para evitar el choque de ListenableFuture.
configurations.all {
    exclude(group = "com.google.guava", module = "listenablefuture")
    resolutionStrategy { force("com.google.guava:guava:33.3.1-android") }
}

// Datos de firma: los inyecta CI desde los secrets del repositorio.
fun signingValue(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }
val releaseStore = signingValue("FRTUNE_KEYSTORE_FILE")

android {
    namespace = "com.frtune.toolkit"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.frtune.toolkit"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("FRTUNE_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("FRTUNE_VERSION_NAME") ?: "1.0.0"
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static") } }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    signingConfigs {
        if (releaseStore != null) create("release") {
            storeFile = file(releaseStore)
            storePassword = signingValue("FRTUNE_KEYSTORE_PASSWORD")
            keyAlias = signingValue("FRTUNE_KEY_ALIAS")
            keyPassword = signingValue("FRTUNE_KEY_PASSWORD") ?: signingValue("FRTUNE_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    splits.abi {
        isEnable = true
        reset()
        include("arm64-v8a", "armeabi-v7a", "x86_64")
        isUniversalApk = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    packaging.resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/**", "META-INF/*.md")
    // dexlib2, baksmali y smali traen cada uno un *.properties con el mismo nombre.
    packaging.resources.pickFirsts += setOf("baksmali.properties", "smali.properties", "dexlib2.properties", "META-INF/services/**")
    // proot/loader se empaquetan como .so pero son ejecutables: no comprimir (deben quedar en disco).
    packaging.jniLibs.useLegacyPackaging = true
    packaging.jniLibs.keepDebugSymbols += setOf("**/libproot.so", "**/libproot_loader.so")
    testOptions.unitTests {
        isIncludeAndroidResources = true
        // Robolectric descarga Android por su cuenta; Maven Central limita esas peticiones en CI, su espejo en Google no.
        all { it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2"); it.maxHeapSize = "2g"; it.systemProperty("frtune.shots", rootProject.file("build/shots").path)
            // Conscrypt (vía Robolectric) reflexiona en clases del JDK que el sistema de módulos cierra por defecto.
            it.jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED", "--add-opens=java.base/sun.security.x509=ALL-UNNAMED") }
    }
    lint { abortOnError = true; checkReleaseBuilds = false }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")

    // PDF
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    // QR
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    // Mapa
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    // Privilegios ADB sin PC
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Inspector de APK: desensamblado DEX a smali en el propio dispositivo.
    implementation("org.smali:dexlib2:2.5.2")
    implementation("org.smali:baksmali:2.5.2")
    // Guava (variante android) directa: la necesita dexlib2 y aporta ListenableFuture para CameraX.
    implementation("com.google.guava:guava:33.3.1-android")
    // Descompilación a Java y descodificación de recursos/manifiesto en el dispositivo.
    implementation("io.github.skylot:jadx-core:1.5.0")
    implementation("io.github.skylot:jadx-dex-input:1.5.0")
    // Parcheo de APK con frida-gadget: firmar (apksig) y descomprimir el gadget .so.xz.
    implementation("com.android.tools.build:apksig:8.9.2")
    implementation("org.tukaani:xz:1.10")
    // Conscrypt empaquetado: TLS 1.3 + exportación RFC 5705 (emparejamiento ADB) sin depender
    // del Conscrypt del sistema, restringido por hidden-API en Android reciente.
    implementation("org.conscrypt:conscrypt-android:2.5.2")
    // Descompresión del rootfs de Linux (proot): tar + xz (xz ya presente arriba).
    implementation("org.apache.commons:commons-compress:1.27.1")

    testImplementation("junit:junit:4.13.2")
    // PDFBox ya aporta BouncyCastle; dos versiones a la vez rompen las clases
    testImplementation("org.robolectric:robolectric:4.14.1") { exclude(group = "org.bouncycastle") }
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Conscrypt-android necesita JNI nativo que no existe en el JVM de los tests y choca con el
// Conscrypt que trae Robolectric; se excluye del classpath de pruebas (en el dispositivo sí va).
configurations.configureEach {
    if (name.contains("UnitTest")) exclude(group = "org.conscrypt", module = "conscrypt-android")
}
