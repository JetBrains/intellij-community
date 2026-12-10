// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.liveTemplates.k2.macro

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.kotlinTestDataFixture
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Paths
import kotlin.io.path.name
import kotlin.time.Duration.Companion.minutes

/**
 * The base of the generated live template tests. The generated `@Test` methods call [performTest].
 */
abstract class AbstractK2LiveTemplateTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)

        const val TEMPLATE_DIRECTIVE = "TEMPLATE:"
    }

    private val testData by kotlinTestDataFixture(projectFixture)

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @BeforeEach
    fun setUpTemplateTesting() {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
    }

    /**
     * Expands the template of the test data directory in the main file of the test, and compares the result with the `.after` file.
     * The template state lives on the EDT, so the whole sequence runs there.
     */
    protected fun performTest(): Unit = timeoutRunBlocking(1.minutes) {
        withContext(Dispatchers.EDT) {
            val myFixture = testData.fixture
            val disableDirective = IgnoreTests.DIRECTIVES.IGNORE_K2
            IgnoreTests.runTestIfNotDisabledByFileDirective(testData.testRootPath.resolve(testData.testMethodPath), disableDirective, "after") {
                testData.configureByDefaultFile()
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                templateName.let(myFixture::type)

                val fileText = myFixture.file.text
                val template = InTextDirectivesUtils.findStringWithPrefixes(fileText, TEMPLATE_DIRECTIVE)

                if (template != null) {
                    myFixture.type(template.replace("\\t", "\t"))
                } else {
                    myFixture.type("\t")
                }
                testData.checkContentByExpectedPath(".after")
            }
            val templateState = TemplateManagerImpl.getTemplateState(myFixture.editor)
            if (templateState?.isFinished() == false) {
                myFixture.project.executeCommand("") { templateState.gotoEnd(false) }
            }
        }
    }

    private val templateName: String
        get() = Paths.get(testData.testDataPath).name
}
