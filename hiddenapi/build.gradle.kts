import java.util.Properties

// Firmas de API interna de Android que el puente usa en tiempo de compilacion. Solo se compila
// contra ellas (compileOnly): no entran en el APK; en la tablet se usan las clases reales.
plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val sdkDir: String = run {
    val props = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { props.load(it) }
    props.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME") ?: error("Falta sdk.dir en local.properties")
}

dependencies {
    compileOnly(files("$sdkDir/platforms/android-36/android.jar"))
}
