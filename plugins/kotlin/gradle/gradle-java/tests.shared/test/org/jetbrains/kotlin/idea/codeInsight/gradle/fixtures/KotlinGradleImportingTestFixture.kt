// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.ProcessOutputType
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.GradleImportFailureHandler
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.gradle.testFramework.util.VersionMatcher
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.service.notification.ExternalSystemProgressNotificationManager
import com.intellij.openapi.externalSystem.task.TaskCallback
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdkVersion
import com.intellij.openapi.projectRoots.JavaSdkVersionUtil
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderEntry
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.ThreadLeakTracker
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.application
import com.intellij.util.containers.orNull
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jps.model.module.JpsModuleSourceRootType
import org.jetbrains.kotlin.gradle.ProjectInfo
import org.jetbrains.kotlin.gradle.multiplatformTests.KotlinMppTestProperties
import org.jetbrains.kotlin.gradle.multiplatformTests.TestConfiguration
import org.jetbrains.kotlin.gradle.multiplatformTests.TestVersion
import org.jetbrains.kotlin.gradle.multiplatformTests.TestWithKotlinPluginAndGradleVersions
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.orderEntries.OrderEntriesChecker
import org.jetbrains.kotlin.gradle.multiplatformTests.testFeatures.checkers.workspace.GeneralWorkspaceChecks
import org.jetbrains.kotlin.idea.base.test.AndroidStudioTestUtils
import org.jetbrains.kotlin.idea.codeInsight.gradle.BuildGradleModelDebuggerOptions
import org.jetbrains.kotlin.idea.codeInsight.gradle.BuiltGradleModel
import org.jetbrains.kotlin.idea.codeInsight.gradle.GradleKotlinTestUtils
import org.jetbrains.kotlin.idea.codeInsight.gradle.HighlightingCheck
import org.jetbrains.kotlin.idea.codeInsight.gradle.ImportStatusCollector
import org.jetbrains.kotlin.idea.codeInsight.gradle.buildGradleModel
import org.jetbrains.kotlin.idea.codeInsight.gradle.map
import org.jetbrains.kotlin.idea.codeInsight.gradle.matches
import org.jetbrains.kotlin.idea.codeInsight.gradle.parseKotlinVersionRequirement
import org.jetbrains.kotlin.idea.gradleTooling.KotlinMPPGradleModel
import org.jetbrains.kotlin.idea.gradleTooling.KotlinMPPGradleModelBinary
import org.jetbrains.kotlin.idea.test.GradleProcessOutputInterceptor
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils.getTestDataFileName
import org.jetbrains.kotlin.idea.test.TestMetadataUtil.getTestData
import org.jetbrains.kotlin.tooling.core.KotlinToolingVersion
import org.jetbrains.kotlin.tooling.core.withLinearClosure
import org.jetbrains.plugins.gradle.service.project.open.createLinkSettings
import org.jetbrains.plugins.gradle.tooling.annotation.PluginTargetVersions
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions
import java.io.ByteArrayInputStream
import java.io.File
import java.io.ObjectInputStream
import java.lang.reflect.Method
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Predicate
import java.util.function.UnaryOperator
import kotlin.io.path.Path
import kotlin.reflect.KClass

/**
 * The hooks of [kotlinGradleImportingFixture].
 * Each property changes one default of the fixture.
 */
class KotlinGradleImportingFixtureOptions {

    /** The name of the test data directory. The test data directory is `idea/tests/testData/gradle/<testDataDirName>/<test name>`. */
    var testDataDirName: String = ""

    /** A custom test data directory. The value `null` keeps the default rule, see [KotlinGradleImportingTestFixture.testDataDirectory]. */
    var testDataDirectory: Function<KotlinGradleImportingTestFixture, File>? = null

    /** Removes the markup from a file text. [KotlinGradleImportingTestFixture.configureByFiles] applies it to each file text. */
    var clearTextFromMarkup: UnaryOperator<String> = UnaryOperator.identity()

    /** Adds entries to [KotlinGradleImportingTestFixture.defaultProperties]. */
    var additionalProperties: Consumer<MutableMap<String, String>> = Consumer { }

    /**
     * Changes the options of the Gradle importing fixture after the Kotlin defaults.
     * Use it for the platform hooks, for example `importSpec` or `configureJdkTable`.
     */
    var importing: Consumer<GradleImportingFixtureOptions> = Consumer { }
}

/**
 * Creates a fixture that imports a Kotlin Gradle project of [gradleVersion] in each test.
 * With [kotlinPluginVersion], the test also runs with this Kotlin Gradle plugin version.
 *
 * It creates a [gradleImportingFixture] with the Kotlin JDK choice, the Kotlin Gradle VM options, the Kotlin import failure message,
 * and warnings allowed below Gradle 8.0. [KotlinGradleImportingTestFixture.importing] is that fixture.
 * Before the project setup, it applies the checks of `@PluginTargetVersions` and [AndroidImportingTest], and the Android Studio skip.
 *
 * Declare it as an instance property, so that each test gets a new project:
 * ```
 * @TestApplication
 * @ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
 * @KotlinGradleImportingVersionsSource
 * class MyTest(gradleVersion: String) {
 *     private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { it.testDataDirName = "myTests" }
 *     private val importing get() = kotlinGradle.importing
 * }
 * ```
 */
@TestOnly
fun kotlinGradleImportingFixture(
    gradleVersion: String,
    kotlinPluginVersion: KotlinPluginVersionParam? = null,
    configure: Consumer<KotlinGradleImportingFixtureOptions> = Consumer { },
): TestFixture<KotlinGradleImportingTestFixture> = testFixture("kotlinGradleImportingFixture($gradleVersion, $kotlinPluginVersion)") { context ->
    val options = KotlinGradleImportingFixtureOptions()
    configure.accept(options)
    val testClass = context.extensionContext.testClass.orNull()
    val testMethod = context.extensionContext.testMethod.orNull()

    // These checks run before the project setup
    var androidProperties = emptyMap<String, String>()
    if (kotlinPluginVersion != null && testMethod != null) {
        checkPluginTargetVersions(testMethod, GradleVersion.version(gradleVersion), kotlinPluginVersion.version)
        androidProperties = checkAndroidImportingTest(testMethod, GradleVersion.version(gradleVersion))
    }
    Assumptions.assumeFalse(AndroidStudioTestUtils.skipIncompatibleTestAgainstAndroidStudio())
    allowAndroidLongRunningThreads()

    val importing = gradleImportingFixture(gradleVersion) { importingOptions ->
        importingOptions.isWarningsAllowed = Predicate { it.baseVersion < GradleVersion.version("8.0") }
        importingOptions.requireJdkHome = Function { kotlinRequireJdkHome(it) }
        importingOptions.gradleVmOptions = Consumer {
            it.add("-XX:MaxMetaspaceSize=512m")
            it.add("-XX:+HeapDumpOnOutOfMemoryError")
            it.add("-XX:HeapDumpPath=${System.getProperty("user.dir")}")
        }
        importingOptions.importFailureHandler = KOTLIN_IMPORT_FAILURE_HANDLER
        options.importing.accept(importingOptions)
    }.init()

    GradleProcessOutputInterceptor.install(importing.testRootDisposable)
    val fixture = KotlinGradleImportingTestFixture(importing, kotlinPluginVersion, options, testClass, androidProperties)
    ExternalSystemProgressNotificationManager.getInstance().addNotificationListener(fixture.importStatusCollector)
    if (kotlinPluginVersion != null) {
        fixture.setUpSystemProperties()
    }
    initialized(fixture) {
        ExternalSystemProgressNotificationManager.getInstance().removeNotificationListener(fixture.importStatusCollector)
    }
}

private val LOG = logger<KotlinGradleImportingTestFixture>()

private val ANDROID_LONG_RUNNING_THREADS_ALLOWED = AtomicBoolean(false)

/** The Android plugin starts these threads in the background. They live until the application ends. */
private fun allowAndroidLongRunningThreads() {
    if (ANDROID_LONG_RUNNING_THREADS_ALLOWED.compareAndSet(false, true)) {
        ThreadLeakTracker.longRunningThreadCreated(application, "AndroidAdbSessionHost", "InnocuousThread-")
    }
}

/** Returns JDK 17 for Gradle 7.3 or higher, else JDK 11. See https://docs.gradle.org/current/userguide/compatibility.html. */
private fun kotlinRequireJdkHome(importing: GradleImportingTestFixture): String {
    val defaultJdkHome = { importing.requireDefaultJdkHome() }
    return if (importing.currentGradleVersion >= GradleVersion.version("7.3")) {
        // Version 7.3 or higher supports JDK_17
        System.getenv("JDK_17_0") ?: System.getenv("JDK_17") ?: System.getenv("JAVA17_HOME") ?: run {
            val message = "Missing JDK_17_0 or JAVA17_HOME environment variable"
            if (GradleImportingTestFixture.IS_UNDER_TEAMCITY) LOG.error(message) else LOG.warn(message)
            defaultJdkHome()
        }
    }
    else {
        // Versions below 7.3 shall run with JDK 11 (supported since Gradle 5)
        System.getenv("JDK_11") ?: System.getenv("JAVA11_HOME") ?: run {
            val message = "Missing JDK_11 or JAVA11_HOME environment variable"
            if (GradleImportingTestFixture.IS_UNDER_TEAMCITY) LOG.error(message) else LOG.warn(message)
            defaultJdkHome()
        }
    }
}

/** Fails the test on an import failure. It adds the intercepted Gradle output to the message. */
private val KOTLIN_IMPORT_FAILURE_HANDLER = GradleImportFailureHandler { _, errorMessage, errorDetails ->
    val gradleOutput = GradleProcessOutputInterceptor.getInstance()?.getOutput().orEmpty()

    // Typically Gradle error message consists of a line with the description of the error followed by
    // a multi-line stacktrace. The idea is to cut off the stacktrace if it is already contained in
    // the intercepted Gradle process output to avoid unnecessary verbosity.
    val compactErrorMessage = when (val indexOfNewLine = errorMessage.indexOf('\n')) {
        -1 -> errorMessage
        else -> {
            val compactErrorMessage = errorMessage.substring(0, indexOfNewLine)
            val theRest = errorMessage.substring(indexOfNewLine + 1)
            if (theRest in gradleOutput) compactErrorMessage else errorMessage
        }
    }

    val failureMessage = buildString {
        append("Gradle import failed: ").append(compactErrorMessage).append('\n')
        if (!errorDetails.isNullOrBlank()) append("Error details: ").append(errorDetails).append('\n')
        append("Gradle process output (BEGIN):\n")
        append(gradleOutput)
        if (!gradleOutput.endsWith('\n')) append('\n')
        append("Gradle process output (END)")
    }
    fail<Unit>(failureMessage)
}

/** The check of the JUnit 4 `PluginTargetVersionsRule`. */
private fun checkPluginTargetVersions(method: Method, gradleVersion: GradleVersion, kotlinPluginVersion: KotlinToolingVersion) {
    val targetVersions = method.getAnnotation(PluginTargetVersions::class.java)
    require(targetVersions == null || method.getAnnotation(TargetVersions::class.java) == null) {
        "Annotations ${TargetVersions::class.java.name} and ${PluginTargetVersions::class.java.name} could not be used together. "
    }
    if (targetVersions == null) return
    val gradleRequirement = targetVersions.gradleVersion
    val pluginRequirement = targetVersions.pluginVersion
    val gradleMatches = gradleRequirement.isEmpty() || VersionMatcher(gradleVersion).isVersionMatch(gradleRequirement, true)
    val pluginMatches = parseKotlinVersionRequirement(pluginRequirement).matches(kotlinPluginVersion)
    if (!gradleMatches || !pluginMatches) {
        Assumptions.abort<Unit>(
            "Test is marked ignored due to unmet requirements\n" +
            "Gradle version: $gradleVersion | Requirement: $gradleRequirement\n" +
            "Plugin version: $kotlinPluginVersion | Requirement: $pluginRequirement"
        )
    }
}

/**
 * Aborts a test with [AndroidImportingTest] below Gradle 8.2.
 * It returns the Android Gradle plugin properties, or an empty map when the test has no such annotation.
 */
private fun checkAndroidImportingTest(method: Method, gradleVersion: GradleVersion): Map<String, String> {
    method.getAnnotation(AndroidImportingTest::class.java)
    ?: method.declaringClass
        ?.withLinearClosure { it.declaringClass }.orEmpty()
        .firstNotNullOfOrNull { it.getAnnotation(AndroidImportingTest::class.java) }
    ?: return emptyMap()

    val requiredGradleVersion = GradleVersion.version("8.2")
    Assumptions.assumeTrue(gradleVersion >= requiredGradleVersion) {
        "Android Test requires $requiredGradleVersion or higher. Found ${gradleVersion.version}"
    }
    return mapOf(
        "android_gradle_plugin_version" to "8.5.2",
        "compile_sdk_version" to "31",
        "build_tools_version" to "28.0.3",
    )
}

/**
 * The test data, import and check helpers of a Kotlin Gradle importing test, and the members for a Kotlin Gradle plugin version.
 * [kotlinGradleImportingFixture] creates it.
 * The platform importing members are on [importing].
 * The members that need a Kotlin Gradle plugin version fail when the fixture has no such version.
 */
class KotlinGradleImportingTestFixture internal constructor(
    /** The Gradle importing fixture of the test. */
    val importing: GradleImportingTestFixture,
    private val kotlinPluginVersionParam: KotlinPluginVersionParam?,
    private val options: KotlinGradleImportingFixtureOptions,
    private val testClass: Class<*>?,
    private val androidProperties: Map<String, String>,
) : TestWithKotlinPluginAndGradleVersions {

    val project: Project get() = importing.project

    val importStatusCollector: ImportStatusCollector = ImportStatusCollector()

    override val kotlinPluginVersion: TestVersion<KotlinToolingVersion>
        get() = TestVersion(checkNotNull(kotlinPluginVersionParam) { "Missing 'kotlinPluginVersionParam'" }.version, null)

    override val testGradleVersion: TestVersion<GradleVersion>
        get() = TestVersion(GradleVersion.version(importing.gradleVersion), null)

    internal fun setUpSystemProperties() {
        val testRootDisposable = importing.testRootDisposable
        /*
        Commonizer runner forwarded this property and failed, because IntelliJ might set a custom
        ClassLoader, which will not be available for the Commonizer.
        */
        if (kotlinPluginVersion.version < KotlinToolingVersion("1.5.20")) {
            val classLoaderKey = "java.system.class.loader"
            System.getProperty(classLoaderKey)?.let { configuredClassLoader ->
                System.clearProperty(classLoaderKey)
                Disposer.register(testRootDisposable) {
                    System.setProperty(classLoaderKey, configuredClassLoader)
                }
            }
        }

        val gradleNativeKey = "org.gradle.native"
        System.getProperty(gradleNativeKey).let { configuredGradleNative ->
            System.setProperty(gradleNativeKey, "false")
            Disposer.register(testRootDisposable) {
                if (configuredGradleNative == null) System.clearProperty(gradleNativeKey)
                else System.setProperty(gradleNativeKey, configuredGradleNative)
            }
        }
    }

    /**
     * The test data directory of the test. [KotlinGradleImportingFixtureOptions.testDataDirectory] can replace the rule.
     * The rule: a class with `@TestMetadata` uses its directory and the `@TestMetadata` of the test method.
     * Else the directory is `idea/tests/testData/gradle/<testDataDirName>/<test name>`.
     * The test name is the method name without the `test` prefix, with a lowercase first letter, up to the first `_` or space.
     */
    fun testDataDirectory(): File {
        val custom = options.testDataDirectory
        if (custom != null) {
            return custom.apply(this)
        }
        val clazz = testClass
        return clazz?.let { getTestData(it) }?.toString()?.let {
            val test = getTestDataFileName(clazz, importing.methodName) ?: error("No @TestMetadata for ${clazz.name}")
            File(it, test)
        } ?: run {
            val baseDir = IDEA_TEST_DATA_DIR.resolve("gradle/${options.testDataDirName}")
            File(baseDir, importing.getTestName(true).substringBefore("_").substringBefore(" "))
        }
    }

    /** The properties that [configureKotlinVersionAndProperties] puts into the test data when the call gives no properties. */
    val defaultProperties: Map<String, String>
        get() {
            val properties = mutableMapOf("kotlin_plugin_version" to LATEST_STABLE_GRADLE_PLUGIN_VERSION)
            if (kotlinPluginVersionParam != null) {
                properties.putAll(androidProperties)
                properties["kotlin_plugin_version"] = kotlinPluginVersion.version.toString()
                properties["kotlin_plugin_repositories"] = repositories(false)
                properties["kts_kotlin_plugin_repositories"] = repositories(true)
            }
            options.additionalProperties.accept(properties)
            return properties
        }

    fun configureKotlinVersionAndProperties(text: String, properties: Map<String, String>? = null): String {
        var result = text
        (properties ?: defaultProperties).forEach { (key, value) ->
            result = result.replace(Regex("""\{\s*\{\s*${key}\s*}\s*}"""), value)
        }

        return result
    }

    @JvmOverloads
    fun configureByFiles(properties: Map<String, String>? = null): List<VirtualFile> = configureByFiles(testDataDirectory(), properties)

    /** Creates the project files from the files of [rootDir], except the files with [AFTER_SUFFIX]. */
    fun configureByFiles(rootDir: File, properties: Map<String, String>?): List<VirtualFile> {
        assert(rootDir.exists()) { "Directory ${rootDir.path} doesn't exist" }

        return rootDir.walk().mapNotNull {
            when {
                it.isDirectory -> null

                !it.name.endsWith(AFTER_SUFFIX) -> {
                    val text = configureKotlinVersionAndProperties(
                        options.clearTextFromMarkup.apply(FileUtil.loadFile(it, /* convertLineSeparators = */ true)),
                        properties
                    )
                    val relativePath = it.path.substringAfter(rootDir.path + File.separator)
                    val afterFile = rootDir.parentFile.toPath().resolve("after").resolve(relativePath)
                    val virtualFile = importing.createProjectSubFile(relativePath, text)

                    // Real file with expected testdata allows to throw nicer exceptions in
                    // case of mismatch, as well as open interactive diff window in IDEA
                    virtualFile.putUserData(
                        VfsTestUtil.TEST_DATA_FILE_PATH,
                        afterFile.takeIf(Files::exists)?.toCanonicalPath() ?: it.absolutePath
                    )

                    virtualFile
                }

                else -> null
            }
        }.toList()
    }

    /** Replaces the `clearTextFromMarkup` hook call for a text that the test reads itself. */
    fun clearTextFromMarkup(text: String): String = options.clearTextFromMarkup.apply(text)

    @JvmOverloads
    fun checkFiles(files: List<VirtualFile>, properties: Map<String, String>? = null) {
        FileDocumentManager.getInstance().saveAllDocuments()

        files.filter {
            it.name == GradleConstants.DEFAULT_SCRIPT_NAME
            || it.name == GradleConstants.KOTLIN_DSL_SCRIPT_NAME
            || it.name == GradleConstants.SETTINGS_FILE_NAME
            || it.name == GradleConstants.KOTLIN_DSL_SETTINGS_FILE_NAME
        }
            .forEach {
                if (it.name == GradleConstants.SETTINGS_FILE_NAME &&
                    !File(testDataDirectory(), GradleConstants.SETTINGS_FILE_NAME + AFTER_SUFFIX).exists()
                ) return@forEach
                if (it.name == GradleConstants.KOTLIN_DSL_SETTINGS_FILE_NAME &&
                    !File(testDataDirectory(), GradleConstants.KOTLIN_DSL_SETTINGS_FILE_NAME + AFTER_SUFFIX).exists()
                ) return@forEach

                val actualText = configureKotlinVersionAndProperties(LoadTextUtil.loadText(it).toString(), properties)
                val gradleVersion = importing.gradleVersion
                val expectedFileName = if (File(testDataDirectory(), it.name + ".$gradleVersion" + AFTER_SUFFIX).exists()) {
                    it.name + ".$gradleVersion" + AFTER_SUFFIX
                }
                else {
                    it.name + AFTER_SUFFIX
                }
                val expectedFile = File(testDataDirectory(), expectedFileName)
                KotlinTestUtils.assertEqualsToFile(expectedFile, actualText) { s -> configureKotlinVersionAndProperties(s, properties) }
            }
    }

    /**
     * Compares expected (with ".after" postfix) and actual files with directory traversal.
     */
    @JvmOverloads
    fun checkFilesInMultimoduleProject(
        files: List<VirtualFile>,
        subModules: List<String>,
        properties: Map<String, String>? = null,
    ) {
        FileDocumentManager.getInstance().saveAllDocuments()

        files.filter {
            it.name == GradleConstants.DEFAULT_SCRIPT_NAME
            || it.name == GradleConstants.KOTLIN_DSL_SCRIPT_NAME
            || it.name == GradleConstants.SETTINGS_FILE_NAME
            || it.name == GradleConstants.KOTLIN_DSL_SETTINGS_FILE_NAME
        }
            .forEach {
                if (it.name == GradleConstants.SETTINGS_FILE_NAME &&
                    !File(testDataDirectory(), GradleConstants.SETTINGS_FILE_NAME + AFTER_SUFFIX).exists()
                ) return@forEach
                if (it.name == GradleConstants.KOTLIN_DSL_SETTINGS_FILE_NAME &&
                    !File(testDataDirectory(), GradleConstants.KOTLIN_DSL_SETTINGS_FILE_NAME + AFTER_SUFFIX).exists()
                ) return@forEach

                val actualText = configureKotlinVersionAndProperties(LoadTextUtil.loadText(it).toString(), properties)
                var moduleForBuildScript = ""
                for (module in subModules) {
                    if (it.path.substringBefore("/" + it.name).endsWith(module)) {
                        moduleForBuildScript = module
                        break
                    }
                }
                val gradleVersion = importing.gradleVersion
                val expectedFileName =
                    if (File(File(testDataDirectory(), moduleForBuildScript), it.name + ".$gradleVersion" + AFTER_SUFFIX).exists()) {
                        it.name + ".$gradleVersion" + AFTER_SUFFIX
                    }
                    else {
                        it.name + AFTER_SUFFIX
                    }
                val expectedFile = File(
                    testDataDirectory(), if (moduleForBuildScript.isNotEmpty()) {
                        "$moduleForBuildScript/$expectedFileName"
                    }
                    else expectedFileName
                )
                KotlinTestUtils.assertEqualsToFile(expectedFile, actualText) { s -> configureKotlinVersionAndProperties(s, properties) }
            }
    }

    /**
     * Specifies the Android SDK, then imports the project.
     * The `importProject()` of [importing] imports without the Android SDK step.
     */
    fun importProject(skipIndexing: Boolean?) {
        AndroidStudioTestUtils.specifyAndroidSdk(Path(importing.projectPath))
        importing.importProject(skipIndexing)
    }

    fun importProjectFromTestData(): List<VirtualFile> {
        val files = configureByFiles()
        importing.importProject()
        return files
    }

    inline fun <reified T : Any> buildGradleModel(debuggerOptions: BuildGradleModelDebuggerOptions? = null): BuiltGradleModel<T> =
        buildGradleModel(T::class, debuggerOptions)

    fun <T : Any> buildGradleModel(
        clazz: KClass<T>,
        debuggerOptions: BuildGradleModelDebuggerOptions? = null,
    ): BuiltGradleModel<T> =
        buildGradleModel(
            importing.projectRoot.toNioPath().toFile(),
            GradleVersion.version(importing.gradleVersion),
            importing.requireJdkHome(),
            clazz,
            null,
            debuggerOptions
        )

    fun buildKotlinMPPGradleModel(
        debuggerOptions: BuildGradleModelDebuggerOptions? = null,
    ): BuiltGradleModel<KotlinMPPGradleModel> = buildGradleModel<KotlinMPPGradleModelBinary>(debuggerOptions)
        .map { model -> ObjectInputStream(ByteArrayInputStream(model.data)).readObject() as KotlinMPPGradleModel }

    fun getSourceRootInfos(moduleName: String): List<Pair<String, JpsModuleSourceRootType<*>>> {
        return ModuleRootManager.getInstance(importing.getModule(moduleName)).contentEntries.flatMap { contentEntry ->
            contentEntry.sourceFolders.map { sourceFolder ->
                sourceFolder.url.replace(importing.projectPath, "") to sourceFolder.rootType
            }
        }
    }

    fun assertNoBuildErrorEventsReported() {
        val buildErrors = importStatusCollector.buildErrors
        assertTrue(buildErrors.isEmpty()) { "No error events was expected to be reported: $buildErrors" }
    }

    fun assertNoModuleDepForModule(moduleName: String, depName: String) {
        val deps = collectModuleDeps<ModuleOrderEntry>(moduleName, depName)
        assertTrue(deps.isEmpty()) { "No dependency '$depName' was expected: $deps" }
    }

    fun assertNoLibraryDepForModule(moduleName: String, depName: String) {
        val deps = collectModuleDeps<LibraryOrderEntry>(moduleName, depName)
        assertTrue(deps.isEmpty()) { "No dependency '$depName' was expected: $deps" }
    }

    private inline fun <reified T : OrderEntry> collectModuleDeps(moduleName: String, depName: String): List<T> {
        return importing.getRootManager(moduleName).orderEntries.asList().filterIsInstance<T>().filter { it.presentableName == depName }
    }

    @JvmOverloads
    fun linkProject(projectFilePath: String = importing.projectPath) {
        val localFileSystem = StandardFileSystems.local()
        val projectFile = localFileSystem.refreshAndFindFileByPath(projectFilePath)
                          ?: error("Failed to find projectFile: $projectFilePath")

        val settings = createLinkSettings(projectFile.toNioPath(), project)

        ExternalSystemUtil.linkExternalProject(
            /* externalSystemId = */ GradleConstants.SYSTEM_ID,
            /* projectSettings = */ settings,
            /* project = */ project,
            /* importResultCallback = */ null,
            /* isPreviewMode = */ false,
            /* progressExecutionMode = */ ProgressExecutionMode.MODAL_SYNC
        )
    }

    @JvmOverloads
    fun runTaskAndGetErrorOutput(projectPath: String, taskName: String, scriptParameters: String = ""): String {
        val taskErrOutput = StringBuilder()
        val stdErrListener = object : ExternalSystemTaskNotificationListener {
            override fun onTaskOutput(id: ExternalSystemTaskId, text: String, processOutputType: ProcessOutputType) {
                if (processOutputType.isStderr) {
                    taskErrOutput.append(text)
                }
            }
        }
        val notificationManager = ExternalSystemProgressNotificationManager.getInstance()
        notificationManager.addNotificationListener(stdErrListener)
        try {
            val settings = ExternalSystemTaskExecutionSettings()
            settings.externalProjectPath = projectPath
            settings.taskNames = listOf(taskName)
            settings.scriptParameters = scriptParameters
            settings.externalSystemIdString = GradleConstants.SYSTEM_ID.id

            val future = CompletableFuture<String>()
            ExternalSystemUtil.runTask(
                settings, DefaultRunExecutor.EXECUTOR_ID, project, GradleConstants.SYSTEM_ID,
                object : TaskCallback {
                    override fun onSuccess() {
                        future.complete(taskErrOutput.toString())
                    }

                    override fun onFailure() {
                        future.complete(taskErrOutput.toString())
                    }
                }, ProgressExecutionMode.IN_BACKGROUND_ASYNC
            )
            return future.get(10, TimeUnit.SECONDS)
        }
        finally {
            notificationManager.removeNotificationListener(stdErrListener)
        }
    }

    fun assertModuleSdk(moduleName: String, expectedLevel: JavaSdkVersion?) {
        val module = importing.getModule(moduleName)
        val sdk = ModuleRootManager.getInstance(module).sdk
        assertEquals(expectedLevel, JavaSdkVersionUtil.getJavaSdkVersion(sdk))
    }

    fun getModule(name: String): Module = importing.getModule(name)

    // ---------------------------------------------------------------------------------------------------------------------------------
    // Members for a Kotlin Gradle plugin version
    // ---------------------------------------------------------------------------------------------------------------------------------

    fun repositories(useKts: Boolean): String = GradleKotlinTestUtils.listRepositories(
        useKts, testGradleVersion.version, kotlinPluginVersion.version
    )

    @JvmOverloads
    fun checkProjectStructure(
        exhaustiveModuleList: Boolean = true,
        exhaustiveSourceSourceRootList: Boolean = true,
        exhaustiveDependencyList: Boolean = true,
        body: ProjectInfo.() -> Unit = {},
    ) {
        org.jetbrains.kotlin.gradle.checkProjectStructure(
            project,
            importing.projectPath,
            exhaustiveModuleList,
            exhaustiveSourceSourceRootList,
            exhaustiveDependencyList,
            false,
            body
        )
    }

    @JvmOverloads
    fun createHighlightingCheck(
        testLineMarkers: Boolean = true,
        severityLevel: HighlightSeverity = HighlightSeverity.GENERIC_SERVER_ERROR_OR_WARNING,
        correspondingFilePostfix: String = "",
    ): HighlightingCheck {
        return HighlightingCheck(
            project = project,
            projectPath = importing.projectPath,
            testDataDirectory = testDataDirectory(),
            testLineMarkers = testLineMarkers,
            severityLevel = severityLevel,
            correspondingFilePostfix = correspondingFilePostfix
        )
    }

    @JvmOverloads
    fun checkHighlightingOnAllModules(testLineMarkers: Boolean = true) {
        createHighlightingCheck(testLineMarkers).invokeOnAllModules()
    }

    @JvmOverloads
    fun checkWorkspaceModel(
        testClassifier: String? = null,
        configure: TestConfiguration.() -> Unit = {},
    ) {
        val testConfiguration = TestConfiguration().apply {
            // Temporary hack for older usages (they were expecting K/N Dist to be leniently folded)
            getConfiguration(OrderEntriesChecker).hideKonanDist = true
            getConfiguration(GeneralWorkspaceChecks).testClassifier = testClassifier
            configure()
        }

        val testProperties = KotlinMppTestProperties.constructRaw(kotlinPluginVersion, testGradleVersion)

        OrderEntriesChecker.check(
            project,
            testDataDirectory(),
            importing.projectRoot.toNioPath().toFile(),
            testProperties,
            testConfiguration,
        )
    }

    fun kotlinPluginVersionMatches(versionRequirement: String): Boolean {
        return parseKotlinVersionRequirement(versionRequirement).matches(kotlinPluginVersion.version)
    }

    /**
     * Since 1.8.0, because we no longer support 1.6 jvm target, we are going to merge
     * kotlin-stdlib-jdk[7|8] into kotlin-stdlib. So we won't add the dependency to -jdk[7|8] by default.
     * That was implemented in the kotlin/4441033134a383b718 commit, and then, the logic was temporarily reverted
     * in the kotlin/928e0e7fb8b3 commit
     */
    fun isStdlibJdk78AddedByDefault(): Boolean = kotlinPluginVersion.version >= KotlinToolingVersion("1.5.0-M1")

    fun isKgpDependencyResolutionEnabled(): Boolean = kotlinPluginVersion.version >= KotlinToolingVersion("1.8.20-beta-0")

    fun gradleVersionMatches(version: String): Boolean {
        return VersionMatcher(GradleVersion.version(importing.gradleVersion)).isVersionMatch(version, true)
    }

    /** For representation differences between KGP-based and non-KGP-based import. */
    fun nativeDistLibraryDependency(libraryName: String, libraryPlatform: String?): Regex {
        val namePart = "Kotlin/Native(:| ${kotlinPluginVersion} -) (platform\\.)?$libraryName"
        val platformPart = " \\| $libraryPlatform".takeIf { libraryPlatform != null } ?: ".*"

        return Regex("$namePart$platformPart")
    }

    companion object {
        const val AFTER_SUFFIX: String = ".after"

        const val LATEST_STABLE_GRADLE_PLUGIN_VERSION: String = "2.0.0"

        /** The Gradle versions of [KotlinGradleImportingVersionsSource]. */
        val SUPPORTED_GRADLE_VERSIONS: List<String> = listOf("6.8.3", "7.6.5")//, "9.0.0", "9.1.0") // To support them in KTIJ-36754

        /** The name pattern of a `@ParameterizedClass` with [MultiplePluginVersionsSource]. */
        const val KOTLIN_AND_GRADLE_PARAMETERS_NAME: String = "Gradle-{0}, KotlinGradlePlugin-{1}"

        // https://kotlinlang.org/docs/gradle-configure-project.html#targeting-the-jvm
        val GRADLE_TO_KGP_VERSION: Map<String, String> = mapOf(
            "7.6.4" to "1.9.10",
            "8.6" to "1.9.20"
        )
    }
}
