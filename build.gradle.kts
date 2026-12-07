import org.gradle.internal.os.OperatingSystem

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.kapt)
    `maven-publish`
}

group = "org.punkrecordz"
version = "2.1.0"

java {
    withSourcesJar()
    withJavadocJar()
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
            artifactId = "totem"
        }
    }
    repositories {
        maven {
            name = "GitHubPackages"
            val repository = System.getenv("GITHUB_REPOSITORY") ?: "punkrecordz/totem"
            url = uri("https://maven.pkg.github.com/$repository")
            credentials {
                username = System.getenv("GITHUB_ACTOR")
                password = System.getenv("GITHUB_TOKEN")
            }
        }
    }
}

repositories {
    mavenCentral()
    maven { url = uri("https://jitpack.io/") }
}

dependencies {
    implementation(libs.kotlin.stdlib)

    testImplementation(libs.querz.nbt)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotest.property)
    testImplementation(libs.jmh.core)
    kaptTest(libs.jmh.generator)
}

fun getPlatformDirectoryName(): String {
    val operatingSystem = OperatingSystem.current()
    val architecture = System.getProperty("os.arch").lowercase()

    val osName = when {
        operatingSystem.isWindows -> "windows"
        operatingSystem.isMacOsX -> "macos"
        operatingSystem.isLinux -> "linux"
        else -> throw GradleException("Unsupported OS: ${operatingSystem.name}")
    }

    val archName = when (architecture) {
        "amd64", "x86_64", "x64" -> "x86_64"
        "aarch64", "arm64" -> "aarch64"
        else -> throw GradleException("Unsupported architecture: $architecture")
    }

    return "${osName}_${archName}"
}

fun getLibraryFileName(): String {
    val operatingSystem = OperatingSystem.current()
    return when {
        operatingSystem.isWindows -> "totem_sys.dll"
        operatingSystem.isMacOsX -> "libtotem_sys.dylib"
        operatingSystem.isLinux -> "libtotem_sys.so"
        else -> throw GradleException("Unsupported OS")
    }
}

val skipRustBuild = providers.gradleProperty("skipRustBuild")
    .map { rawValue -> rawValue.isEmpty() || rawValue.equals("true", ignoreCase = true) }
    .orElse(false)

val compileRust = tasks.register<Exec>("compileRust") {
    onlyIf { !skipRustBuild.get() }
    workingDir = file("native")
    commandLine("cargo", "build", "--release")
}

val copyNativeLibrary = tasks.register<Copy>("copyNativeLibrary") {
    onlyIf { !skipRustBuild.get() }
    dependsOn(compileRust)
    val platformDir = getPlatformDirectoryName()
    val libName = getLibraryFileName()
    from(file("native/target/release/$libName"))
    into(file("src/main/resources/natives/$platformDir"))
}

tasks.processResources {
    dependsOn(copyNativeLibrary)
}

tasks.named<Jar>("sourcesJar") {
    dependsOn(copyNativeLibrary)
}

tasks.test {
    dependsOn(copyNativeLibrary, tasks.processResources)
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register<JavaExec>("runJmh") {
    dependsOn(copyNativeLibrary, tasks.processResources, tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "org.punkrecordz.totem.JmhBenchmarks"
    jvmArgs(
        "--enable-native-access=ALL-UNNAMED",
        "-Xms6g",
        "-Xmx8g",
        "-XX:+AlwaysPreTouch",
    )
}

tasks.register<JavaExec>("runAnvilBench") {
    dependsOn(copyNativeLibrary, tasks.processResources, tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "org.punkrecordz.totem.bench.AnvilThroughputBenchmarkKt"
    systemProperties(
        System.getProperties()
            .filterKeys { propertyKey -> propertyKey.toString().startsWith("totem.bench.") }
            .mapKeys { (propertyKey, _) -> propertyKey.toString() },
    )
    jvmArgs(
        "--enable-native-access=ALL-UNNAMED",
        "-Xms2g",
        "-Xmx4g",
    )
}

tasks.register<JavaExec>("runVarIntJmh") {
    dependsOn(copyNativeLibrary, tasks.processResources, tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "org.punkrecordz.totem.VarIntBenchmarks"
    jvmArgs(
        "--enable-native-access=ALL-UNNAMED",
        "-Xms6g",
        "-Xmx8g",
        "-XX:+AlwaysPreTouch",
    )
}

kotlin {
    jvmToolchain(24)
}
