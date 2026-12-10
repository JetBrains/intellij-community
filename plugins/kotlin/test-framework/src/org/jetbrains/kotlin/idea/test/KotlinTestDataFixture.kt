// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test

import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.JUnit4Assertions
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.base.test.NewLightKotlinCodeInsightFixtureTestCase
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.test.directives.LanguageSettingsDirectives
import org.jetbrains.kotlin.test.directives.model.DirectivesContainer
import org.jetbrains.kotlin.test.directives.model.RegisteredDirectives
import org.jetbrains.kotlin.test.services.impl.RegisteredDirectivesParser
import java.io.File
import java.io.FileNotFoundException
import java.lang.reflect.Method
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.writeText

/**
 * Creates a [KotlinTestDataFixture] for one test, as [NewLightKotlinCodeInsightFixtureTestCase] sets it up.
 * Declare it as an instance field.
 *
 * Give it a project of [com.intellij.testFramework.fixtures.lightJavaProjectFixture] in a companion object.
 * Give that project fixture the descriptor that the JUnit 3 class returns from `getProjectDescriptor()`.
 * The JUnit 3 base without an override uses [com.intellij.testFramework.fixtures.JavaLightProjectDescriptors.JAVA_LATEST].
 *
 * The code-insight fixture is [lightJavaCodeInsightFixture]. The fixture sets no Kotlin code style, as the JUnit 3 base.
 * When the test class has a `@TestMetadata` annotation, the test data path is the test data directory of the class.
 * [directivesContainer] gives the directives that [KotlinTestDataFixture.directives] reads.
 */
@TestOnly
fun kotlinTestDataFixture(
    projectFixture: TestFixture<LightJavaProject>,
    directivesContainer: DirectivesContainer = LanguageSettingsDirectives,
): TestFixture<KotlinTestDataFixture> = testFixture("kotlinTestDataFixture") { context ->
    val fixture = lightJavaCodeInsightFixture(projectFixture).init()
    val testClass = context.extensionContext.requiredTestClass
    val testDataFixture = KotlinTestDataFixture(fixture, testClass, context.extensionContext.requiredTestMethod, directivesContainer)
    if (testClass.isAnnotationPresent(TestMetadata::class.java)) {
        fixture.testDataPath = testDataFixture.testDataPath
    }
    initialized(testDataFixture) {}
}

/**
 * The fixture of a test with its test data in the `@TestMetadata` directory of the test class.
 * It replaces [NewLightKotlinCodeInsightFixtureTestCase]. Create it with [kotlinTestDataFixture].
 *
 * The `@TestRoot` annotation of the top-level class and the `@TestMetadata` annotation of the test class give the test data directory.
 * The `@TestMetadata` annotation of the test method gives the main file of the test, relative to that directory.
 */
@TestOnly
class KotlinTestDataFixture internal constructor(
    /**
     * The code-insight fixture of the test.
     */
    val fixture: LightJavaCodeInsightTestFixture,
    private val testClass: Class<*>,
    private val testMethod: Method,
    private val directivesContainer: DirectivesContainer,
) {
    /**
     * The test data directory of the test class, with a trailing separator.
     */
    val testDataPath: String by lazy {
        val testClassPath = testClass.getAnnotation(TestMetadata::class.java)?.value
            ?: error("@${TestMetadata::class.java} annotation not found on class '${testClass.name}'")
        val pathString = KotlinTestHelpers.getTestRootPath(testClass).resolve(testClassPath).absolutePathString()
        if (pathString.endsWith(File.separatorChar)) pathString else pathString + File.separatorChar
    }

    /**
     * The test data directory of the test class.
     */
    val testRootPath: Path
        get() = Paths.get(testDataPath)

    /**
     * The main file of the test, relative to [testRootPath].
     */
    val testMethodPath: Path by lazy {
        val testMethodPath = testMethod.getAnnotation(TestMetadata::class.java)?.value
            ?: error("@${TestMetadata::class.java} annotation not found on method '${testMethod.name}'")
        Paths.get(testMethodPath)
    }

    /**
     * The directives of the file that the fixture opened first.
     */
    val directives: RegisteredDirectives by lazy {
        val directiveParser = RegisteredDirectivesParser(directivesContainer, JUnit4Assertions)
        runReadAction { fixture.file.text }.lineSequence().forEach(directiveParser::parse)
        directiveParser.build()
    }

    /**
     * Compares [actual] with the expected file of [expectedSuffix]. The expected file is the main file with [expectedSuffix]
     * before its extension.
     */
    fun checkTextByExpectedPath(expectedSuffix: String, actual: String) {
        val expectedPath = Paths.get(testDataPath, getExpectedPath(expectedSuffix))
        KotlinTestHelpers.assertEqualsToPath(expectedPath, actual)
    }

    /**
     * Opens the main file of the test.
     */
    fun configureByDefaultFile(): PsiFile {
        return fixture.configureByFile(testMethodPath.toString())
    }

    /**
     * Opens the Java file of the main file, when the path of the main file contains `withJava`.
     */
    fun configureAdditionalJavaFile(): PsiFile? {
        val testFilePath = testMethodPath.toString()
        if (testFilePath.contains("withJava")) {
            return fixture.configureByFile(testFilePath.replace("kt", "java"))
        }
        return null
    }

    /**
     * Opens each dependency file of the main file that exists, for example `<main file>.dependency.kt`.
     */
    fun configureDependencies() {
        val dependencySuffixes = listOf(".dependency.kt", ".dependency.java", ".dependency1.kt", ".dependency2.kt")
        for (suffix in dependencySuffixes) {
            val dependencyPath = testMethodPath.toString().replace(".kt", suffix)
            if (File(testDataPath, dependencyPath).exists()) {
                fixture.configureByFile(dependencyPath)
            }
        }
    }

    /**
     * Compares the text of the editor with the expected file of [expectedSuffix].
     * The expected file is the main file with [expectedSuffix] before its extension,
     * or after the extension with [addSuffixAfterExtension].
     * When the expected file does not exist, the fixture writes it with the actual text, and the test fails.
     */
    fun checkContentByExpectedPath(expectedSuffix: String, addSuffixAfterExtension: Boolean = false) {
        val expectedPathString = getExpectedPath(expectedSuffix, addSuffixAfterExtension)
        try {
            fixture.checkResultByFile(expectedPathString, /* ignoreTrailingWhitespaces = */ true)
        } catch (e: RuntimeException) {
            if (e.cause !is FileNotFoundException) throw e
            val absoluteExpectedPath = Paths.get(testDataPath).resolve(expectedPathString)
            if (absoluteExpectedPath.exists()) throw e

            val mainFile = fixture.file
            val originalVirtualFile = when (val virtualFile = mainFile.virtualFile) {
                is VirtualFileWindow -> virtualFile.delegate
                else -> virtualFile
            }
            val targetFile = runReadAction { fixture.psiManager.findFile(originalVirtualFile) } ?: mainFile
            absoluteExpectedPath.writeText(runReadAction { targetFile.text })
            throw AssertionError("Expected file didn't exist. New file was created (${absoluteExpectedPath.absolutePathString()}).")
        }
    }

    private fun getExpectedPath(expectedSuffix: String, addSuffixAfterExtension: Boolean = false): String = buildString {
        append(testMethodPath.nameWithoutExtension)
        if (!addSuffixAfterExtension) append(expectedSuffix)
        append(".")
        append(testMethodPath.extension)
        if (addSuffixAfterExtension) append(expectedSuffix)
    }
}
