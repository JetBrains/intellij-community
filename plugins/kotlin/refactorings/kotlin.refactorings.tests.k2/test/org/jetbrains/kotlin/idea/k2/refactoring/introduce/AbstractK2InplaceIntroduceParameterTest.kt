// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.java.refactoring.ExtractMethodInplaceTestUtil
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.refactoring.InplaceIntroduceTestUtil
import com.intellij.refactoring.introduce.inplace.AbstractInplaceIntroducer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.KotlinFirIntroduceParameterHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.KotlinInplaceParameterIntroducerBase
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.KotlinIntroduceParameterHelper
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Introduces a parameter for the selection in the main file with the inplace template of [KotlinFirIntroduceParameterHandler], as the
 * user does: the template starts with the suggested name, the test answers the panel of the template and finishes it, and the result is
 * compared with the `.after` file. The directives:
 * - `// CHANGED_NAME: <name>` types another name into the template,
 * - `// SINGLE_REPLACE` unchecks "Replace all occurrences",
 * - `// WITH_DEFAULT_VALUE` starts the template with "Introduce default value" checked, as the helper of the handler can.
 */
abstract class AbstractK2InplaceIntroduceParameterTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun doTest(path: String) {
        val mainFile = File(path)
        fixture.testDataPath = mainFile.parent
        val file = fixture.configureByFile(mainFile.name)
        val fileText = runReadActionBlocking { file.text }
        val changedName = InTextDirectivesUtils.findListWithPrefixes(fileText, "// CHANGED_NAME: ").firstOrNull()
        val isSingleReplace = InTextDirectivesUtils.isDirectiveDefined(fileText, "// SINGLE_REPLACE")
        val withDefaultValue = InTextDirectivesUtils.isDirectiveDefined(fileText, "// WITH_DEFAULT_VALUE")

        InplaceIntroduceTestUtil.withInplaceRename<RuntimeException>(fixture) {
            runInEdtAndWait {
                val editor = fixture.editor
                KotlinTestHelpers.registerChooserInterceptor(fixture.testRootDisposable)
                allowAnalysisOnEdt {
                    InplaceHandler(withDefaultValue).invoke(fixture.project, editor, fixture.file, null)
                }
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                val introducer = AbstractInplaceIntroducer.getActiveIntroducer(editor) as? KotlinInplaceParameterIntroducerBase<*, *>
                val templateState = TemplateManagerImpl.getTemplateState(editor)
                require(introducer != null && templateState != null) { "The inplace template did not start" }
                if (isSingleReplace) {
                    introducer.isReplaceAllOccurrences = false
                }
                if (changedName != null) {
                    ExtractMethodInplaceTestUtil.renameTemplate(templateState, changedName)
                }
                // Enter finishes the template in a command
                InplaceIntroduceTestUtil.runInCommand(fixture.project) {
                    allowAnalysisOnEdt {
                        templateState.gotoEnd(false)
                        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                    }
                }
            }
        }
        KotlinTestUtils.assertEqualsToFile(File(mainFile.parent, "${mainFile.name}.after"), runReadActionBlocking { fixture.file.text })
    }

    /** The handler that starts the inplace template in a test, where the legacy test runs the refactoring without it. */
    private class InplaceHandler(withDefaultValue: Boolean) : KotlinFirIntroduceParameterHandler(DefaultValueHelper(withDefaultValue)) {
        override fun isWithoutUi(): Boolean = false
    }

    private class DefaultValueHelper(private val withDefaultValue: Boolean) : KotlinIntroduceParameterHelper<KtNamedDeclaration> {
        override fun configure(descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>): IntroduceParameterDescriptor<KtNamedDeclaration> =
            descriptor.copy(withDefaultValue = withDefaultValue)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
