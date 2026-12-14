// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures

import com.intellij.codeInsight.daemon.quickFix.ActionHint
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.externalSystem.autoimport.AutoImportProjectTracker
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.psi.PsiFile
import com.intellij.psi.createSmartPointer
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TemporaryDirectory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.utils.vfs.refreshAndGetVirtualDirectory
import com.intellij.util.ArrayUtilRt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.configuration.KotlinDependencyProvider
import org.jetbrains.kotlin.idea.configuration.KotlinProjectConfigurationService
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.quickfix.QuickFixTest
import org.jetbrains.kotlin.idea.refactoring.refreshRecursively
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils.TestFile
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import kotlin.io.path.CopyActionResult
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.pathString
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.streams.asSequence
import kotlin.time.Duration.Companion.minutes

/**
 * Checks the unexpected diagnostics in the main file of a multi-file quick fix test.
 * [KotlinGradleMultiFileQuickFixTestFixture] calls it in a read action.
 */
fun interface UnexpectedErrorsChecker {
    fun checkUnexpectedErrors(mainFile: File, ktFile: KtFile, fileText: String)
}

/**
 * Creates the JUnit 6 form of the JUnit 4 `AbstractGradleMultiFileQuickFixTest`.
 * It creates a [kotlinGradleCodeInsightFixture], enables the auto-reload of the Gradle project, and prepares the `after` directory.
 *
 * The importing fixture needs [KotlinGradleMultiFileQuickFixTestFixture.configureImporting]:
 * ```
 * private val kotlinGradleFixture = kotlinGradleImportingFixture(gradleVersion, kotlinPluginVersion) {
 *     KotlinGradleMultiFileQuickFixTestFixture.configureImporting(it)
 * }
 * private val kotlinGradle by kotlinGradleFixture
 * private val quickFix by kotlinGradleFixture.kotlinGradleMultiFileQuickFixFixture { mainFile, ktFile, fileText -> }
 * ```
 *
 * [checkUnexpectedErrors] replaces the abstract `checkUnexpectedErrors`.
 * [actionPrefix] and [additionalToolDirectives] replace the open properties of the same names.
 */
@TestOnly
fun TestFixture<KotlinGradleImportingTestFixture>.kotlinGradleMultiFileQuickFixFixture(
    actionPrefix: String? = null,
    additionalToolDirectives: Array<String> = emptyArray(),
    checkUnexpectedErrors: UnexpectedErrorsChecker,
): TestFixture<KotlinGradleMultiFileQuickFixTestFixture> = testFixture("kotlinGradleMultiFileQuickFixFixture") {
    val kotlinGradle = this@kotlinGradleMultiFileQuickFixFixture.init()
    val codeInsightTestFixture = this@kotlinGradleMultiFileQuickFixFixture.kotlinGradleCodeInsightFixture().init()

    /* Setup 'after' directory: Ensure that we process it similar to the 'before', by also replacing test properties */
    val afterDirectory = TemporaryDirectory.generateTemporaryPath("${KotlinGradleMultiFileQuickFixTestFixture.TEST_DATA_DIR_NAME}.after")

    /* Some quick fix (e.g. AddKotlinLibraryQuickFix) will modify build scripts *and* re-sync the project */
    AutoImportProjectTracker.enableAutoReloadInTests(kotlinGradle.importing.testRootDisposable)

    val fixture = KotlinGradleMultiFileQuickFixTestFixture(
        kotlinGradle, codeInsightTestFixture, afterDirectory, actionPrefix, additionalToolDirectives, checkUnexpectedErrors
    )
    initialized(fixture) {
        @OptIn(ExperimentalPathApi::class)
        afterDirectory.deleteRecursively()
    }
}

/**
 * The members of the JUnit 4 `AbstractGradleMultiFileQuickFixTest`. [kotlinGradleMultiFileQuickFixFixture] creates it.
 */
class KotlinGradleMultiFileQuickFixTestFixture internal constructor(
    val kotlinGradle: KotlinGradleImportingTestFixture,
    val codeInsightTestFixture: CodeInsightTestFixture,
    private val afterDirectory: Path,
    private val actionPrefix: String?,
    override val additionalToolDirectives: Array<String>,
    private val unexpectedErrorsChecker: UnexpectedErrorsChecker,
) : QuickFixTest {

    private val importing: GradleImportingTestFixture get() = kotlinGradle.importing

    /** The `before` directory of the test data. */
    fun testDataDirectory(): File = kotlinGradle.testDataDirectory().resolve("before")

    val afterTestDataDirectory: File
        get() = testDataDirectory().parentFile.resolve("after")

    /**
     * The test data in one file, as an alternative to the `before` and `after` directories.
     * Each `// FILE: before/<path>` or `// FILE: after/<path>` part of the file holds one project file.
     */
    private val multiFileTestData: File?
        get() = File(testDataDirectory().parentFile.path + ".test").takeIf { it.isFile }

    @JvmOverloads
    fun doMultiFileQuickFixTest(
        ignoreChangesInBuildScriptFiles: Boolean = true,
        afterDirectorySanitizer: (sourcePath: Path, text: String) -> String = { _, text -> text },
        additionalResultFileFilter: (VirtualFile) -> Boolean = { true },
        customAction: (suspend () -> Unit)? = null,
    ) {
        val projectPath = importing.projectRoot.toNioPath()
        val mainFileInfo = setupProjectAndReturnMainFile(afterDirectorySanitizer)

        val mainPsiFile = mainFileInfo.psiFile
        val mainFileContent = mainFileInfo.fileText
        val mainFilePath = mainFileInfo.filePath

        timeoutRunBlocking(3.minutes) {
            val mainFilePointer = readAction { mainPsiFile.createSmartPointer() }
            val actions = codeInsightTestFixture.availableIntentions

            val action = if (customAction == null) {
                val actionHint = mainPsiFile.actionHint(mainFileContent)
                actionHint.findAndCheck(actions) { "Test file: ${projectPath.relativize(mainFilePath).pathString}" }
            }
            else {
                null
            }
            if (action != null || customAction != null) {
                val kotlinDependencyProvider = KotlinDependencyProvider.getInstance()
                val jobReference = AtomicReference<Job>()
                kotlinDependencyProvider.jobReference = jobReference
                if (action != null) {
                    codeInsightTestFixture.launchAction(action)
                }
                else {
                    customAction!!.invoke()
                }
                jobReference.getAndSet(null)?.join()

                KotlinProjectConfigurationService.getInstance(importing.project).awaitSyncFinished()

                IndexingTestUtil.waitUntilIndexesAreReady(importing.project)

                val expected = afterDirectory.refreshAndGetVirtualDirectory()
                val projectVFile = projectPath.refreshAndGetVirtualDirectory()

                refreshRecursively(expected)
                refreshRecursively(projectVFile)

                withContext(Dispatchers.EDT) {
                    writeIntentReadAction {
                        PlatformTestUtil.assertDirectoriesEqual(
                            expected,
                            projectVFile,
                            fun(vFile: VirtualFile): Boolean {
                                if (vFile.parent == projectVFile) {
                                    when (vFile.name) {
                                        ".gradle", "gradle", "build", "gradle.properties", "gradlew", "gradlew.bat", ".kotlin" -> return false
                                    }
                                }
                                // submodules could contain a build dir as well as a root project
                                // it usually contains commonizedNativeDistributionLocation.txt
                                when (vFile.name) {
                                    "build" -> return false
                                }

                                if (ignoreChangesInBuildScriptFiles && ".gradle" in vFile.name) return false

                                return additionalResultFileFilter(vFile)
                            },
                        )
                    }
                }
            }

            IndexingTestUtil.waitUntilIndexesAreReady(importing.project)

            CodeInsightTestFixtureImpl.instantiateAndRun(
                /* psiFile = */ codeInsightTestFixture.file,
                /* editor = */ codeInsightTestFixture.editor,
                /* toIgnore = */ ArrayUtilRt.EMPTY_INT_ARRAY,
                /* canChangeDocument = */ true,
                /* readEditorMarkupModel = */ true
            )

            readActionBlocking {
                val file = mainFilePointer.element ?: return@readActionBlocking
                DirectiveBasedActionUtils.checkAvailableActionsAreExpected(file, action?.let { actions - it } ?: actions)
                (file as? KtFile)?.let {
                    unexpectedErrorsChecker.checkUnexpectedErrors(mainFilePath.toFile(), it, mainFileContent)
                }
            }
        }
    }

    data class MainClassInfo(
        val psiFile: PsiFile,
        val filePath: Path,
        val fileText: String,
    )

    /** Creates the project files from the `before` directory or from the one-file test data. */
    @JvmOverloads
    fun configureByFiles(properties: Map<String, String>? = null): List<VirtualFile> {
        val testData = multiFileTestData
        if (testData == null) {
            return kotlinGradle.configureByFiles(testDataDirectory(), properties)
        }
        return testDataParts(testData, BEFORE_PREFIX).map { part ->
            importing.createProjectSubFile(
                part.name,
                kotlinGradle.configureKotlinVersionAndProperties(kotlinGradle.clearTextFromMarkup(part.content), properties),
            )
        }
    }

    fun setupProjectAndReturnMainFile(afterDirectorySanitizer: (sourcePath: Path, text: String) -> String): MainClassInfo {
        configureByFiles()
        val projectPath = importing.projectRoot.toNioPath()

        val (mainFilePath, mainFileText) = Files.walk(projectPath).asSequence()
                                               .filter { it.isRegularFile() }
                                               .firstNotNullOfOrNull {
                                                   val text = kotlin.runCatching { it.readText() }.getOrNull()
                                                   if (text?.startsWith("// \"") == true) it to text else null
                                               } ?: error("file with action is not found")

        importing.importProject()

        copyAfterDirectory(afterDirectorySanitizer)

        val psiFile = runReadAction {
            VirtualFileManager.getInstance().findFileByNioPath(mainFilePath)?.toPsiFile(importing.project)
        } as PsiFile

        val inspections = parseInspectionsToEnable(psiFile.virtualFile.path, mainFileText).toTypedArray()
        codeInsightTestFixture.enableInspections(*inspections)

        codeInsightTestFixture.configureFromExistingVirtualFile(psiFile.virtualFile)

        return MainClassInfo(psiFile, mainFilePath, mainFileText)
    }

    @OptIn(ExperimentalPathApi::class)
    private fun copyAfterDirectory(afterDirectorySanitizer: (Path, String) -> String) {
        val testData = multiFileTestData
        if (testData != null) {
            afterDirectory.createDirectories()
            for (part in testDataParts(testData, AFTER_PREFIX)) {
                val target = afterDirectory.resolve(part.name)
                target.parent.createDirectories()
                val sourcePath = afterTestDataDirectory.toPath().resolve(part.name)
                target.writeText(afterDirectorySanitizer(sourcePath, kotlinGradle.configureKotlinVersionAndProperties(part.content)))
            }
            return
        }

        afterTestDataDirectory.toPath().copyToRecursively(afterDirectory, followLinks = true, copyAction = { source, target ->

            if (source.isDirectory()) {
                target.createDirectory()
            }

            if (source.isRegularFile()) {
                target.writeText(
                    afterDirectorySanitizer(source, kotlinGradle.configureKotlinVersionAndProperties(source.readText()))
                )
            }

            CopyActionResult.CONTINUE
        })
    }

    private fun PsiFile.actionHint(contents: String): ActionHint {
        return ActionHint.parse(
            this, contents,
            actionPrefix?.let { ".*//(?: $it)?" } ?: "//",
            true)
    }

    private fun testDataParts(testData: File, prefix: String): List<TestFile> =
        KotlinTestUtils.loadBeforeAfterAndDependenciesText(testData.path)
            .filter { it.name.startsWith(prefix) }
            .map { TestFile(it.name.removePrefix(prefix), it.content) }

    companion object {
        internal const val TEST_DATA_DIR_NAME = "fixes"
        private const val BEFORE_PREFIX = "before/"
        private const val AFTER_PREFIX = "after/"

        /**
         * Sets the importing options of the JUnit 4 base: the test data directory name `fixes` and the JDK table with the
         * "Gradle JDK" that [gradleJdk] chooses.
         * The JDKs come from the environment variables `JDK_18`, `JDK_11`, `JDK_17_0` and `JAVA_HOME`, and from their aliases.
         */
        @JvmStatic
        @JvmOverloads
        fun configureImporting(
            options: KotlinGradleImportingFixtureOptions,
            gradleJdk: GradleJdkChooser = DEFAULT_GRADLE_JDK_CHOOSER,
        ) {
            options.testDataDirName = TEST_DATA_DIR_NAME
            options.importing = options.importing.andThen(Consumer { importingOptions ->
                importingOptions.configureJdkTable = Consumer { configureJdkTable(it, gradleJdk) }
            })
        }

        private fun configureJdkTable(importing: GradleImportingTestFixture, gradleJdk: GradleJdkChooser) {
            importing.cleanJdkTable()

            val roots = mutableSetOf<String>()
            val jdk8Home = System.getenv("JDK_18") ?: System.getenv("JAVA8_HOME")
            jdk8Home?.let { roots += it }

            val jdk11Home = System.getenv("JDK_11") ?: System.getenv("JAVA11_HOME")
            jdk11Home?.let { roots += it }

            val jdk17Home =
                System.getenv("JDK_17_0") ?: System.getenv("JAVA17_0_HOME") ?: System.getenv("JDK_17") ?: System.getenv("JAVA17_HOME")
            jdk17Home?.let { roots += it }

            val javaHome = System.getenv("JAVA_HOME") ?: error("env JAVA_HOME is not set")
            roots += javaHome
            VfsRootAccess.allowRootAccess(importing.testRootDisposable, *roots.toTypedArray())

            val javaSdk = JavaSdk.getInstance()
            val gradle = javaSdk.createJdk(
                "Gradle JDK",
                gradleJdk.gradleJdk(importing.currentGradleVersion, jdk8Home, jdk11Home, jdk17Home, javaHome),
            )

            importing.populateJdkTable(listOf(gradle))
        }

        /** The `gradleJdk` of the JUnit 4 base: JDK 17 for Gradle 7.3 and later, else JDK 11 or older. */
        @JvmField
        val DEFAULT_GRADLE_JDK_CHOOSER: GradleJdkChooser = GradleJdkChooser { gradleVersion, jdk8Home, jdk11Home, jdk17Home, javaHome ->
            if (gradleVersion >= GradleVersion.version("7.3")) {
                jdk17Home ?: javaHome
            }
            else {
                jdk11Home ?: jdk8Home ?: jdk17Home ?: javaHome
            }
        }
    }
}

/** Chooses the home path of the "Gradle JDK". It replaces the open `gradleJdk` of the JUnit 4 base. */
fun interface GradleJdkChooser {
    fun gradleJdk(gradleVersion: GradleVersion, jdk8Home: String?, jdk11Home: String?, jdk17Home: String?, javaHome: String): String
}
