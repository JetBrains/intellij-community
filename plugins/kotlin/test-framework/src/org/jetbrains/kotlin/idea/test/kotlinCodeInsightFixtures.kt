// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test

import com.intellij.codeInsight.daemon.impl.EditorTracker
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.kotlin.idea.test.CompilerTestDirectives.COMPILER_ARGUMENTS_DIRECTIVE
import org.jetbrains.kotlin.idea.test.util.slashedPath
import java.io.File

/**
 * Creates a project with one module of [descriptor] for all the tests of a class. Declare it in a companion object.
 * Give the same [descriptor] to [kotlinLightCodeInsightFixture].
 */
@TestOnly
fun kotlinProjectFixture(
    descriptor: LightProjectDescriptor = KotlinLightProjectDescriptor.INSTANCE,
): TestFixture<LightJavaProject> = lightJavaProjectFixture(descriptor)

/**
 * Creates a [LightJavaCodeInsightTestFixture] for one test, as [KotlinLightCodeInsightFixtureTestCase] sets it up.
 * Declare it as an instance field.
 *
 * The main file of the test is the `@TestMetadata` file of the test method, in the test data directory of the test class.
 * Without the annotation, it is the test name with the `.kt` extension.
 * The directives of the main file select the descriptor with [kotlinProjectDescriptorFromFileDirective].
 * Without a directive, the test gets [defaultDescriptor]. Give the descriptor of [projectFixture] here,
 * so that such a test uses the module of the class.
 * When [descriptor] is set, each test gets it, and the directives select no descriptor.
 * Use it for a JUnit 3 base that overrides `getProjectDescriptor()` with a constant.
 * When [descriptorForMainFile] is set, it selects the descriptor of each test from the main file, and the directives select no descriptor.
 * Use it for a JUnit 3 base that selects the descriptor from the test name.
 * A `WITH_LIBRARY` directive adds the compiled library to the module for the test.
 *
 * The fixture sets the Kotlin official code style for the test and resets it after the test.
 * The test data path is the test data directory of the test class.
 *
 * A test whose descriptor is not equal to the descriptor of [projectFixture] gets a new module, and the module of the class
 * comes back after the test. When most tests of a class select the same descriptor, give that descriptor to both fixtures.
 *
 * The fixture differs from the JUnit 3 base in three points:
 * - The source root is a directory on disk, not in `temp:///`.
 * - A descriptor that overrides [LightProjectDescriptor.setUpProject] fails, for example [KotlinMultiModuleProjectDescriptor].
 *   No file directive selects such a descriptor.
 * - The fixture does not collect the logged exceptions, as `captureExceptions` does.
 */
@TestOnly
fun kotlinLightCodeInsightFixture(
    projectFixture: TestFixture<LightJavaProject>,
    defaultDescriptor: LightProjectDescriptor = KotlinLightProjectDescriptor.INSTANCE,
    descriptor: LightProjectDescriptor? = null,
    descriptorForMainFile: ((mainFile: File) -> LightProjectDescriptor)? = null,
): TestFixture<LightJavaCodeInsightTestFixture> = testFixture("kotlinLightCodeInsightFixture") { context ->
    val testClass = context.extensionContext.requiredTestClass
    val testMethod = context.extensionContext.requiredTestMethod
    val testDataDirectory = File(TestMetadataUtil.getTestDataPath(testClass))
    val mainFileName = KotlinTestUtils.getMethodMetadata(testMethod) ?: (PlatformTestUtil.getTestName(testMethod.name, false) + ".kt")
    val mainFile = File(testDataDirectory, mainFileName)
    val testDescriptor = descriptor ?: descriptorForMainFile?.invoke(mainFile) ?: kotlinProjectDescriptorFromFileDirective(mainFile, defaultDescriptor)

    val fixture = lightJavaCodeInsightFixture(projectFixture, { testDescriptor }).init()
    fixture.testDataPath = testDataDirectory.slashedPath
    val project = fixture.project
    enableKotlinOfficialCodeStyle(project)
    VfsRootAccess.allowRootAccess(fixture.testRootDisposable, KotlinRoot.DIR.path)
    EditorTracker.getInstance(project)
    invalidateLibraryCache(project)
    val mockLibraryFacility = loadMockLibraryFacility(mainFile)?.also { it.setUp(fixture.module) }

    initialized(fixture) {
        runAll(
            { mockLibraryFacility?.tearDown(fixture.module) },
            { KotlinSdkType.removeKotlinSdkInTests() },
            { disableKotlinOfficialCodeStyle(project) },
        )
    }
}

/**
 * Returns the descriptor that the directives of [file] select, as [KotlinLightCodeInsightFixtureTestCase] reads them.
 * Without a directive, or without the file, it returns [defaultDescriptor].
 */
@TestOnly
fun kotlinProjectDescriptorFromFileDirective(file: File, defaultDescriptor: LightProjectDescriptor): LightProjectDescriptor {
    if (!file.exists()) {
        return defaultDescriptor
    }

    val fileText = FileUtil.loadFile(file, true)

    val minJavaVersion = InTextDirectivesUtils.findStringWithPrefixes(fileText, "MIN_JAVA_VERSION:")?.toInt()

    if (minJavaVersion != null && !(InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME") ||
                InTextDirectivesUtils.isDirectiveDefined(fileText, "WITH_STDLIB"))
    ) {
        error("MIN_JAVA_VERSION so far is supported for RUNTIME/WITH_STDLIB only")
    }
    return when {
        InTextDirectivesUtils.isDirectiveDefined(fileText, "NO_DIRECTORY_PACKAGES") ->
            KotlinWithoutDirectoryPackagesProjectDescriptor

        InTextDirectivesUtils.isDirectiveDefined(fileText, "SINGLE_FILE_SOURCE_ROOT") ->
            KotlinSingleFileSourceRootProjectDescriptor

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME_WITH_SOURCES") ->
            ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME_WITHOUT_SOURCES") ->
            ProjectDescriptorWithStdlibSources.getInstanceNoSources()

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME_WITH_KOTLIN_TEST") ->
            KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithKotlinTest()

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME_WITH_FULL_JDK") ->
            KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME_WITH_JDK_10") ->
            KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk10()

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME_WITH_REFLECT") ->
            KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithReflect()

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME_WITH_SCRIPT_RUNTIME") ->
            KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithScriptRuntime()

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME_WITH_STDLIB_JDK8") ->
            KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()

        InTextDirectivesUtils.isDirectiveDefined(fileText, "RUNTIME") ||
                InTextDirectivesUtils.isDirectiveDefined(fileText, "WITH_STDLIB") -> {
            val instance = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// WITH_STDLIB ")
                ?.let { version -> KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance(version) }
                ?: KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
            if (minJavaVersion != null) {
                object : KotlinWithJdkAndRuntimeLightProjectDescriptor(
                    instance.libraryFiles,
                    instance.librarySourceFiles,
                    LanguageLevel.parse(minJavaVersion.toString())!!,
                ) {
                    val sdkValue by lazy { mockSdkOfJavaVersion(minJavaVersion) }
                    override fun getSdk(): Sdk = sdkValue
                }
            } else {
                instance
            }
        }

        InTextDirectivesUtils.isDirectiveDefined(fileText, "JS_WITH_STDLIB") ->
            KotlinStdJSWithStdLibProjectDescriptor

        InTextDirectivesUtils.isDirectiveDefined(fileText, "JS_WITH_DOM_API_COMPAT") ->
            KotlinStdJSWithDomApiCompatProjectDescriptor

        InTextDirectivesUtils.isDirectiveDefined(fileText, "JS") ->
            KotlinStdJSProjectDescriptor

        InTextDirectivesUtils.isDirectiveDefined(fileText, "ENABLE_MULTIPLATFORM") ->
            KotlinProjectDescriptorWithFacet.KOTLIN_STABLE_WITH_MULTIPLATFORM

        InTextDirectivesUtils.isDirectiveDefined(fileText, "WITH_COROUTINES") ->
            KotlinWithJdkAndRuntimeLightProjectDescriptor(
                KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance().libraryFiles +
                        listOf(TestKotlinArtifacts.kotlinxCoroutines, TestKotlinArtifacts.coroutineContext), emptyList()
            )

        else -> defaultDescriptor
    }
}

private fun mockSdkOfJavaVersion(javaVersion: Int): Sdk = when (javaVersion) {
    6 -> IdeaTestUtil.getMockJdk16()
    8 -> IdeaTestUtil.getMockJdk18()
    9 -> IdeaTestUtil.getMockJdk9()
    11, 17 -> {
        if (Runtime.version().feature() >= javaVersion) {
            PluginTestCaseBase.fullJdk()
        } else {
            error("JAVA_HOME have to point at least to JDK 11")
        }
    }

    else -> error("Unsupported JDK version $javaVersion")
}

internal fun loadMockLibraryFacility(file: File): MockLibraryFacility? {
    if (!file.exists() || !file.isFile) {
        return null
    }
    val fileText = FileUtil.loadFile(file, true)
    val withLibraryDirective = InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "WITH_LIBRARY:")

    when (withLibraryDirective.size) {
        0 -> return null
        1 -> {
            val libraryDir = file.parentFile!!.resolve(withLibraryDirective.single())
            return MockLibraryFacility(
                source = libraryDir,
                options = parseExtraLibraryCompileOptions(libraryDir),
            )
        }

        else -> error("Only one library directive is allowed")
    }
}

private fun parseExtraLibraryCompileOptions(libraryDir: File): List<String> {
    val extraDirectivesFile = libraryDir.resolve("directives.test")
    if (extraDirectivesFile.exists()) {
        val extraDirectivesFileText = FileUtil.loadFile(extraDirectivesFile, true)
        val extraCompilerArguments =
            InTextDirectivesUtils.findStringWithPrefixes(extraDirectivesFileText, COMPILER_ARGUMENTS_DIRECTIVE)
        if (extraCompilerArguments != null) {
            return extraCompilerArguments.split(" ")
        }
    }
    return emptyList()
}
