import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// For the computer that builds it.
val lwjglNatives = run {
    val system = System.getProperty("os.name")
    val isArm = System.getProperty("os.arch") in setOf("aarch64", "arm64")
    val name = when {
        system.startsWith("Mac") -> "macos"
        system.startsWith("Windows") -> "windows"
        else -> "linux"
    }
    "natives-$name" + if (isArm) "-arm64" else ""
}

dependencies {
    implementation(project(":terminal-ui"))
    implementation(project(":terminal-pty"))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.resources)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.material.colors)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jtoml)
    for (library in listOf(libs.lwjgl.core, libs.lwjgl.sdl)) {
        implementation(library)
        runtimeOnly(variantOf(library) { classifier(lwjglNatives) })
    }
    testImplementation(kotlin("test"))
}

compose.resources {
    packageOfResClass = "dev.varapp.materialterm.desktop.resources"
}

compose.desktop {
    application {
        mainClass = "dev.varapp.materialterm.desktop.MainKt"
        // LWJGL and pty4j call into native code.
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        // LWJGL otherwise uses a class that Java warns about on every start.
        jvmArgs("--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED")
        // Java would otherwise let garbage pile up to a quarter of the memory. Images alone may take 640 MB.
        jvmArgs("-Xmx1536m", "-XX:MaxNewSize=256m")
        // macOS only lets the first thread have windows.
        if (System.getProperty("os.name").startsWith("Mac")) jvmArgs("-XstartOnFirstThread")

        nativeDistributions {
            // The scripts for the shells have to be files.
            appResourcesRootDir = layout.projectDirectory.dir("resources")
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "material-term"
            packageVersion = "1.0.0"
            // Java otherwise only writes numbers the English way.
            modules("jdk.localedata")
        }
    }
}

// Everything but Java, for packages that use the one of the system.
tasks.register<Sync>("packageFiles") {
    description = "Gathers the app's files without Java, for packages that use the system's."
    val directory = layout.buildDirectory.dir("package-files")
    val options = compose.desktop.application.jvmArgs.toList()
    into(directory)
    into("lib") {
        from(tasks.jar, configurations.runtimeClasspath)
        duplicatesStrategy = DuplicatesStrategy.FAIL
    }
    into("resources") { from("resources/common") }
    inputs.property("options", options)
    doLast { directory.get().file("java-options").asFile.writeText(options.joinToString("\n", postfix = "\n")) }
}
