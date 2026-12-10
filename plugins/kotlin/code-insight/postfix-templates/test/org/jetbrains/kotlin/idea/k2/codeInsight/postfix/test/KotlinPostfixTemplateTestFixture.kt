// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.postfix.test

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.codeInsight.template.postfix.templates.LanguagePostfixTemplate
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplate
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplateProvider
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplatesUtils
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitForAllDocumentsCommitted
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.base.util.isInDumbMode
import org.jetbrains.kotlin.idea.codeInsight.postfix.KotlinPostfixTemplateInfo
import org.jetbrains.kotlin.idea.test.KotlinIndexingModeTemplate
import org.jetbrains.kotlin.idea.test.KotlinTestDataFixture
import org.jetbrains.kotlin.idea.test.kotlinIndexingModeFixture
import org.jetbrains.kotlin.idea.test.kotlinTestDataFixture
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.test.InTextDirectivesUtils
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import kotlin.io.path.name
import kotlin.io.path.relativeTo
import kotlin.time.Duration.Companion.minutes

/**
 * Creates a [KotlinPostfixTemplateTestFixture] for one test. Declare it as an instance field.
 *
 * Give it a project of [com.intellij.testFramework.fixtures.lightJavaProjectFixture] in a companion object.
 * In a class with [KotlinIndexingModeTemplate], the fixture sets up the indexing mode of the current run.
 * [registerAdditionalTemplates] registers more templates before the test looks up its template. It gets the text of the main file.
 */
internal fun kotlinPostfixTemplateFixture(
    projectFixture: TestFixture<LightJavaProject>,
    registerAdditionalTemplates: KotlinPostfixTemplateTestFixture.(fileText: String) -> Unit = {},
): TestFixture<KotlinPostfixTemplateTestFixture> = testFixture("kotlinPostfixTemplateFixture") { context ->
    val testData = kotlinTestDataFixture(projectFixture).init()
    val indexingMode = kotlinIndexingModeFixture().init()
    val fixture = testData.fixture
    TemplateManagerImpl.setTemplateTesting(fixture.testRootDisposable)
    val shutdownToken = if (indexingMode == IndexingMode.SMART) null else indexingMode.setUpTest(fixture.project, fixture.testRootDisposable)
    val extensionContext = context.extensionContext
    val postfixFixture = KotlinPostfixTemplateTestFixture(
        testData, extensionContext.requiredTestClass, extensionContext.requiredTestMethod.name, registerAdditionalTemplates,
    )
    initialized(postfixFixture) {
        shutdownToken?.let { indexingMode.tearDownTest(fixture.project, it) }
    }
}

/**
 * The fixture of a postfix template test with its test data in the `@TestMetadata` directory of the test class.
 * Create it with [kotlinPostfixTemplateFixture].
 *
 * The name of the test data directory is the key of the template. In the `oldTestData` directory, the main file holds the key.
 */
internal class KotlinPostfixTemplateTestFixture(
    /**
     * The test data fixture of the test.
     */
    val testData: KotlinTestDataFixture,
    private val testClass: Class<*>,
    private val testName: String,
    private val registerAdditionalTemplates: KotlinPostfixTemplateTestFixture.(fileText: String) -> Unit,
) {
    /**
     * The postfix template provider of Kotlin.
     */
    val kotlinPostfixTemplateProvider: PostfixTemplateProvider
        get() = LanguagePostfixTemplate.LANG_EP.forLanguage(KotlinLanguage.INSTANCE)

    /**
     * Opens the main file of the test, expands the template, and compares the result with the `.after` file.
     * In the dumb mode, the test ignores a failure when the template is not dumb aware.
     * The template state lives on the EDT, so the whole sequence runs there.
     */
    fun performTest(): Unit = timeoutRunBlocking(1.minutes) {
        withContext(Dispatchers.EDT) {
            val myFixture = testData.fixture
            val disableDirective = IgnoreTests.DIRECTIVES.IGNORE_K2
            testData.configureByDefaultFile()
            registerAdditionalTemplates(myFixture.file.text)
            templateName?.let { myFixture.type(".$it") }

            val fileText = myFixture.file.text
            val template = InTextDirectivesUtils.findStringWithPrefixes(fileText, TEMPLATE_DIRECTIVE)

            val templateKey = templateName ?: run {
                val text = myFixture.editor.getDocument().getText(TextRange(0, myFixture.editor.getCaretModel().offset))
                text.substringAfterLast(".")
            }
            val projectInDumbMode = myFixture.project.isInDumbMode
            val postfixTemplate: PostfixTemplate? =
                PostfixTemplatesUtils.getAvailableTemplates(kotlinPostfixTemplateProvider)
                    .firstOrNull { it.key == ".$templateKey" }
            val postfixTemplateDumbAware = DumbService.Companion.isDumbAware(postfixTemplate)
            try {
                IgnoreTests.runTestIfNotDisabledByFileDirective(testData.testRootPath.resolve(testData.testMethodPath), disableDirective, "after") {
                    check(postfixTemplate != null) { "Unable to find PostfixTemplate for `$templateKey`" }

                    KotlinTestHelpers.registerChooserInterceptor(myFixture.testRootDisposable) { options -> options.last() }

                    if (template != null) {
                        myFixture.type(template.replace("\\t", "\t"))
                    } else {
                        myFixture.type("\t")
                    }
                    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
                    waitForAllDocumentsCommitted(10, TimeUnit.SECONDS)

                    val allowMultipleExpressions = InTextDirectivesUtils.isDirectiveDefined(fileText, ALLOW_MULTIPLE_EXPRESSIONS)
                    val suggestedExpressions = with(KotlinPostfixTemplateInfo) { myFixture.file.suggestedExpressions }

                    if (suggestedExpressions.size > 1) {
                        assertTrue(allowMultipleExpressions, "Only one expression should be suggested, but $suggestedExpressions were found")
                    } else {
                        assertFalse(
                            allowMultipleExpressions,
                            "$ALLOW_MULTIPLE_EXPRESSIONS is declared in file, but $suggestedExpressions were found",
                        )
                    }

                    testData.checkContentByExpectedPath(".after", addSuffixAfterExtension = isOldTestData)
                }
            } catch (e: Throwable) {
                // ignore failed test when postfixTemplate is not dumbAware and project in dumbMode
                if (!(projectInDumbMode && !postfixTemplateDumbAware)) {
                    throw e
                } else {
                    LOG.info("$testName is ignored as $postfixTemplate is not dumbAware while project is in dumbMode")
                }
            } finally {
                val templateState = TemplateManagerImpl.getTemplateState(myFixture.editor)
                if (templateState?.isFinished() == false) {
                    myFixture.project.executeCommand("") { templateState.gotoEnd(false) }
                }
            }
        }
    }

    private val templateName: String?
        get() = if (!isOldTestData) Paths.get(testData.testDataPath).name else null

    private val isOldTestData: Boolean
        get() = Paths.get(testData.testDataPath)
            .relativeTo(KotlinTestHelpers.getTestRootPath(testClass))
            .toString()
            .contains("oldTestData")

    private companion object {
        val LOG = logger<KotlinPostfixTemplateTestFixture>()

        const val ALLOW_MULTIPLE_EXPRESSIONS: String = "ALLOW_MULTIPLE_EXPRESSIONS"
        const val TEMPLATE_DIRECTIVE: String = "TEMPLATE:"
    }
}
