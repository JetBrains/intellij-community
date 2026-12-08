// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.codeStyle.JavaCodeStyleSettings
import com.intellij.psi.impl.PsiImplUtil
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.jetbrains.kotlin.test.util.invalidateCaches
import java.io.File
import java.util.regex.Pattern
import kotlin.time.Duration.Companion.minutes

private val testHeaderPattern: Pattern = Pattern.compile("//(expression|statement|method)\n")

private const val JPA_ANNOTATIONS_DIRECTIVE = "ADD_JPA_ANNOTATIONS"
private const val KOTLIN_API_DIRECTIVE = "ADD_KOTLIN_API"
private const val JAVA_API_DIRECTIVE = "ADD_JAVA_API"
private const val JUNIT_ANNOTATIONS_DIRECTIVE = "ADD_JUNIT_TEST_ANNOTATIONS"
private const val MOCKITO_ANNOTATIONS_DIRECTIVE = "ADD_MOCKITO_ANNOTATIONS"
internal const val LOMBOK_ANNOTATIONS_DIRECTIVE = "ADD_LOMBOK_ANNOTATIONS"
private const val PREPROCESSOR_EXTENSIONS_DIRECTIVE = "INCLUDE_J2K_PREPROCESSOR_EXTENSIONS"
private const val POSTPROCESSOR_EXTENSIONS_DIRECTIVE = "INCLUDE_J2K_POSTPROCESSOR_EXTENSIONS"

/**
 * Creates a [JavaToKotlinSingleFileConverterTester] on [codeInsightFixture] for one test.
 *
 * The fixture adds a `java.lang.Record` class to the module and turns on the external annotations of the Java code style.
 * After the test, it turns them off and invalidates the K2 caches of the project.
 * With [partial], the tester converts only the declaration at the caret.
 */
@TestOnly
fun javaToKotlinSingleFileConverterFixture(
    codeInsightFixture: TestFixture<JavaCodeInsightTestFixture>,
    partial: Boolean = false,
): TestFixture<JavaToKotlinSingleFileConverterTester> = testFixture("javaToKotlinSingleFileConverterFixture") {
    val fixture = codeInsightFixture.init()
    val project = fixture.project
    fixture.addJavaLangRecordClass()
    JavaCodeStyleSettings.getInstance(project).USE_EXTERNAL_ANNOTATIONS = true
    initialized(JavaToKotlinSingleFileConverterTester(fixture, partial)) {
        runAll(
            { project.invalidateCaches() },
            { JavaCodeStyleSettings.getInstance(project).USE_EXTERNAL_ANNOTATIONS = false },
        )
    }
}

/**
 * Runs a J2K test of one Java file on [fixture].
 *
 * The first line of the Java file can be `//expression`, `//statement` or `//method`. Then the tester converts only this part.
 * Otherwise, it converts the whole file and adds the K2 errors of the result to the actual text.
 * The tester compares the result with the `.kt` file, or with the `.k2.kt` file when it exists.
 * The directives of the Java file add the test libraries, the external files and the J2K extensions of the test.
 *
 * The tester runs on a background thread. The conversion runs in a coroutine with a timeout of 2 minutes.
 */
@TestOnly
class JavaToKotlinSingleFileConverterTester internal constructor(
    private val fixture: JavaCodeInsightTestFixture,
    private val partial: Boolean,
) {
    private val project: Project get() = fixture.project

    /**
     * Runs the test of the Java file [javaPath].
     */
    fun doTest(javaPath: String) {
        val javaFile = File(javaPath)
        val fileContents = javaFile.readText().getTextWithoutDirectives()

        IgnoreTests.runTestIfNotDisabledByFileDirective(javaFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            withCustomCompilerOptions(fileContents, project, fixture.module) {
                doTest(javaFile, fileContents)
            }
        }
    }

    private fun doTest(javaFile: File, fileContents: String) {
        val (prefix, javaCode) = getPrefixAndJavaCode(fileContents)
        val directives = KotlinTestUtils.parseDirectives(javaCode)

        addExternalFiles(javaFile)
        addDependencies(directives)

        val settings = configureSettings(directives)

        if (directives.contains(PREPROCESSOR_EXTENSIONS_DIRECTIVE)) {
            J2kPreprocessorExtension.EP_NAME.point.registerExtension(
                J2kTestPreprocessorExtension,
                fixture.testRootDisposable
            )
        }

        if (directives.contains(POSTPROCESSOR_EXTENSIONS_DIRECTIVE)) {
            J2kPostprocessorExtension.EP_NAME.point.registerExtension(
                J2kTestPostprocessorExtension,
                fixture.testRootDisposable
            )
        }

        val convertedText = convertJavaToKotlin(prefix, javaCode, settings)
        val expectedFile = getExpectedFile(javaFile, isCopyPaste = false)

        val actualText = if (prefix == "file") {
            val kotlinFile = createKotlinFile(convertedText)
            runReadAction { getK2FileTextWithErrors(kotlinFile) }
        } else {
            convertedText
        }

        KotlinTestUtils.assertEqualsToFile(expectedFile, actualText)
    }

    private object J2kTestPreprocessorExtension : J2kPreprocessorExtension {
        override suspend fun processFiles(
            project: Project,
            files: List<PsiJavaFile>,
        ) {
            for (file in files) {
                val method = readAction {
                    file.classes.firstOrNull()?.findDescendantOfType<PsiMethod> {
                        it.name != "main" && !it.isConstructor && !it.name.startsWith("get") && !it.name.startsWith("set")
                    }
                } ?: continue

                edtWriteAction {
                    PsiImplUtil.setName(checkNotNull(method.nameIdentifier), "prebar")
                }
            }
        }
    }

    private object J2kTestPostprocessorExtension : J2kPostprocessorExtension {
        override suspend fun processFiles(
            project: Project,
            files: List<KtFile>,
        ) {
            for (file in files) {
                val firstNamedParameter = readAction {
                    file.findDescendantOfType<KtParameter> { it.nameIdentifier != null }
                } ?: continue

                val references = readAction { ReferencesSearch.search(firstNamedParameter, LocalSearchScope(file)).findAll() }
                edtWriteAction {
                    PsiImplUtil.setName(checkNotNull(firstNamedParameter.nameIdentifier), "postbar")
                }
                for (reference in references) {
                    edtWriteAction {
                        PsiImplUtil.setName(reference.element, "postbar")
                    }
                }
            }
        }
    }

    private fun addDependencies(directives: Directives) {
        if (directives.contains(JPA_ANNOTATIONS_DIRECTIVE)) fixture.addJpaAnnotations()
        if (directives.contains(KOTLIN_API_DIRECTIVE)) fixture.addSharedTestDataFile("KotlinApi.kt", "kotlinApi")
        if (directives.contains(JAVA_API_DIRECTIVE)) fixture.addSharedTestDataFile("JavaApi.java", "javaApi")
        if (directives.contains(JUNIT_ANNOTATIONS_DIRECTIVE)) fixture.addJunitTestAnnotations()
        if (directives.contains(MOCKITO_ANNOTATIONS_DIRECTIVE)) fixture.addMockitoAnnotations()
    }

    private fun addExternalFiles(javaFile: File) {
        val externalFileName = "${javaFile.nameWithoutExtension}.external"
        val externalFiles = javaFile.parentFile.listFiles { _, name ->
            name == "$externalFileName.kt" || name == "$externalFileName.java"
        }!!.filterNotNull()

        for (externalFile in externalFiles) {
            fixture.addTestFile(externalFile)
        }
    }

    private fun getPrefixAndJavaCode(fileContents: String): Pair<String, String> {
        val matcher = testHeaderPattern.matcher(fileContents)
        return if (matcher.find()) {
            Pair(matcher.group().trim().substring(2), matcher.replaceFirst(""))
        } else {
            Pair("file", fileContents)
        }
    }

    private fun configureSettings(directives: Directives): ConverterSettings =
        ConverterSettings.defaultSettings.copy().apply {
            directives["FORCE_NOT_NULL_TYPES"]?.let {
                forceNotNullTypes = it.toBoolean()
            }
            directives["SPECIFY_LOCAL_VARIABLE_TYPE_BY_DEFAULT"]?.let {
                specifyLocalVariableTypeByDefault = it.toBoolean()
            }
            directives["SPECIFY_FIELD_TYPE_BY_DEFAULT"]?.let {
                specifyFieldTypeByDefault = it.toBoolean()
            }
            directives["OPEN_BY_DEFAULT"]?.let {
                openByDefault = it.toBoolean()
            }
            directives["PUBLIC_BY_DEFAULT"]?.let {
                publicByDefault = it.toBoolean()
            }
            directives["BASIC_MODE"]?.let {
                basicMode = it.toBoolean()
            }
        }

    private fun convertJavaToKotlin(prefix: String, javaCode: String, settings: ConverterSettings): String {
        return when (prefix) {
            "expression" -> expressionToKotlin(javaCode, settings)
            "statement" -> statementToKotlin(javaCode, settings)
            "method" -> methodToKotlin(javaCode, settings)
            "file" -> fileToKotlin(
                javaCode,
                settings,
            )

            else -> error("Specify what it is: method, statement or expression using the first line of test data file")
        }
    }

    /**
     * Converts the Java file [text] with [settings], and returns the Kotlin text.
     */
    fun fileToKotlin(
        text: String,
        settings: ConverterSettings,
    ): String {
        return if (partial) partialFileToKotlin(text, settings) else wholeFileToKotlin(text, settings)
    }

    private fun wholeFileToKotlin(text: String, settings: ConverterSettings): String {
        val file = createJavaFile(text)

        timeoutRunBlocking(CONVERSION_TIMEOUT) {
            project.service<JavaToKotlinService>().convert(listOf(file), fixture.module, settings)
        }
        return runReadAction { (file.containingDirectory.findFile(file.name.replace(".java", ".kt")) as KtFile).text }
    }

    private fun partialFileToKotlin(text: String, settings: ConverterSettings): String {
        val file = createJavaFile(text)
        val selectedElement = runReadAction { fixture.elementAtCaret }

        val result = timeoutRunBlocking(CONVERSION_TIMEOUT) {
            withCommandOnEdt(project) {
                val converter = JavaToKotlinConverter(
                    project = project,
                    targetModule = fixture.module,
                    settings = settings
                )
                converter.filesToKotlinPartiallyInTests(
                    files = listOf(element = file),
                    selectedDeclaration = runReadAction { selectedElement.findDeclarationToConvert() },
                )
            }
        }

        return result.kotlinCodeByJavaFile.getValue(file)
    }

    private fun methodToKotlin(text: String, settings: ConverterSettings): String {
        val result = fileToKotlin("final class C {$text}", settings)
        return result
            .substringBeforeLast("}")
            .replace("internal class C {", "\n")
            .replace("internal object C {", "\n")
            .trimIndent().trim()
    }

    private fun statementToKotlin(text: String, settings: ConverterSettings): String {
        val funBody = text.lines().joinToString(separator = "\n", transform = { "  $it" })
        val result = methodToKotlin("public void main() {\n$funBody\n}", settings)

        return result
            .substringBeforeLast("}")
            .replaceFirst("fun main() {", "\n")
            .trimIndent().trim()
    }

    private fun expressionToKotlin(code: String, settings: ConverterSettings): String {
        val result = statementToKotlin("final Object o =$code}", settings)
        return result
            .replaceFirst("val o: Any? = ", "")
            .replaceFirst("val o: Any = ", "")
            .replaceFirst("val o = ", "")
            .trim()
    }

    private fun createJavaFile(text: String): PsiJavaFile =
        fixture.configureByText("converterTestFile.java", text) as PsiJavaFile

    private fun createKotlinFile(text: String): KtFile =
        fixture.configureByText("converterTestFile.kt", text) as KtFile
}

private val CONVERSION_TIMEOUT = 2.minutes

private fun PsiElement.findDeclarationToConvert(): PsiElement =
    generateSequence(this) { it.parent }
        .firstOrNull { it is PsiClass || it is PsiField || it is PsiMethod }
        ?: error("Partial conversion supports only class, field, or method selections")
