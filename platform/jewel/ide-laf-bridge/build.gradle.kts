import java.net.URI
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    jewel
    `jewel-check-public-api`
    alias(libs.plugins.composeDesktop)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ideaPluginModule)
    alias(libs.plugins.kotlinx.serialization)
}

// Because we need to define IJP dependencies, the dependencyResolutionManagement
// from settings.gradle.kts is overridden and we have to redeclare everything here.
repositories {
    google()
    mavenCentral()

    intellijPlatform {
        ivy {
            name = "PKGS IJ Snapshots"
            url = URI("https://cache-redirector.jetbrains.com/files/p/kpm/public/idea/snapshots/")
            patternLayout {
                artifact("[module]-[revision](-[classifier]).[ext]")
                artifact("[module]-[revision](.[classifier]).[ext]")
            }
            metadataSources { artifact() }
        }

        defaultRepositories()
    }
}

dependencies {
    api(projects.ui) { exclude(group = "org.jetbrains.kotlinx") }
    intellijPlatform {
        intellijIdea(libs.versions.idea)
        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.JUnit5)

        bundledPlugin("org.jetbrains.plugins.textmate")
        testBundledPlugin("com.intellij.xml")
    }

    implementation(libs.kotlinx.serialization.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(compose.desktop.uiTestJUnit4) { excludeCoroutines() }
    // The IntelliJ test framework of the IDE build needs the JUnit 6 API.
    testImplementation(platform(libs.junit6.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk) { excludeCoroutines() }
    testImplementation(compose.desktop.currentOs) {
        exclude(group = "org.jetbrains.compose.material")
        excludeCoroutines()
    }
    testRuntimeOnly(libs.intellijPlatform.java.rt)
}

fun ModuleDependency.excludeCoroutines() {
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
}

sourceSets {
    test { kotlin { srcDirs("ide-laf-bridge-tests/src/test/kotlin") } }

    // Compile-only stubs for platform API introduced with IJPL-250885 but not yet present in the
    // released IJP artifacts this build resolves. Never packaged; the platform's own classes win at
    // runtime. Delete together with ijp-api-stubs/ once libs.versions.toml's `idea` version ships
    // com.intellij.ide.KeyboardAwareContainer.
    val ijpApiStubs by creating { kotlin.srcDir("ijp-api-stubs/src/main/kotlin") }

    // Ensure monorepo :jb-icons-api precedes the older 262.x intellij.platform.core.ui.jar bundled in
    // IU-2026.2.3 (which carries the pre-IconDescriptor SwingIconKt / IconManager signatures).
    val jbIconsApi by configurations.creating { isTransitive = false }
    main { compileClasspath = jbIconsApi + compileClasspath + ijpApiStubs.output }
    test {
        compileClasspath = jbIconsApi + compileClasspath + ijpApiStubs.output
        runtimeClasspath = jbIconsApi + runtimeClasspath + ijpApiStubs.output
    }
}

dependencies {
    "jbIconsApi"(project(":jb-icons-api"))
    // Satisfies the project-wide Compose compiler plugin's runtime check for the stubs-only compilation.
    "ijpApiStubsCompileOnly"(compose.runtime)
}

// IntelliJ Platform's product-info.json injects -Dskiko.library.path pointing at the IDE's bundled Skiko binaries,
// which can mismatch the compose.desktop.currentOs Skiko version on the test classpath.
class StripSkikoLibraryPathArgumentProvider(
    @get:Nested val delegate: CommandLineArgumentProvider,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        delegate.asArguments().filterNot { it.startsWith("-Dskiko.library.path=") }
}

fun Test.stripSkikoLibraryPath() {
    systemProperties.remove("skiko.library.path")
    val wrappedProviders =
        jvmArgumentProviders.map {
            it as? StripSkikoLibraryPathArgumentProvider ?: StripSkikoLibraryPathArgumentProvider(it)
        }
    jvmArgumentProviders.clear()
    jvmArgumentProviders.addAll(wrappedProviders)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The thread leak check comes from the IDE build. Its list of JVM-wide threads can lag behind the monorepo, for
    // example on the Skia "Reference Cleaner" thread. Bazel runs the check.
    systemProperty(
        "junit.jupiter.extensions.autodetection.exclude",
        "com.intellij.testFramework.junit5.impl.ThreadLeakTrackerExtension",
    )
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    stripSkikoLibraryPath()
    // The platform-fixture integration tests under src/test/kotlin boot a real test application, which
    // needs the in-monorepo platform; they run via Bazel (ideLafBridge-tests_test, both locally and in the
    // ide_e2e_tests CI job). The standalone build compiles them against the SDK but must not execute them.
    exclude("**/JewelBridgeAction*IntegrationTest*")
}

afterEvaluate { tasks.withType<Test>().configureEach { stripSkikoLibraryPath() } }
