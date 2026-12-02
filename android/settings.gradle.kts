pluginManagement {
    val flutterSdkPath = run {
        val properties = java.util.Properties()
        val local = file("local.properties")
        if (local.exists()) local.inputStream().use { properties.load(it) }
        val sdk = properties.getProperty("flutter.sdk") ?: System.getenv("FLUTTER_ROOT")
        require(!sdk.isNullOrBlank()) { "Configure o Flutter SDK no Android Studio e execute flutter pub get / flutter run na raiz do projeto." }
        sdk
    }
    includeBuild("$flutterSdkPath/packages/flutter_tools/gradle")
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
plugins {
    id("dev.flutter.flutter-plugin-loader") version "1.0.0"
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
}
include(":app")
