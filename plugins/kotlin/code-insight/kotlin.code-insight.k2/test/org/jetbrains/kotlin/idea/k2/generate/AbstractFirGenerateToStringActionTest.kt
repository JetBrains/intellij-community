// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.generate

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.Presentation
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.codeInsight.generate.KotlinCodeInsightActionTester
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.KotlinGenerateToStringAction
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Runs the "Generate toString()" tests of [KotlinCodeInsightActionTester] with [KotlinGenerateToStringAction].
 *
 * The `// GENERATOR: ` and `// GENERATE_SUPER_CALL` directives select the template of the action.
 */
abstract class AbstractFirGenerateToStringActionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest(
            { KotlinCodeInsightActionTester(fixture, createAction = { KotlinGenerateToStringAction() }, performAction = ::performAction).doTest(it) },
            javaClass,
            testDataFilePath,
        )
    }

    private fun performAction(action: AnAction): Presentation {
        val file = fixture.file
        val fileText = file.text
        val generator = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// GENERATOR: ")
        val generateSuperCall = InTextDirectivesUtils.isDirectiveDefined(fileText, "// GENERATE_SUPER_CALL")
        val template = when {
            generator == "MULTIPLE_TEMPLATES" && generateSuperCall -> KotlinBundle.message("action.generate.tostring.template.multiple.with.super")
            generator == "MULTIPLE_TEMPLATES" -> KotlinBundle.message("action.generate.tostring.template.multiple")
            generator == "SINGLE_TEMPLATE" && generateSuperCall -> KotlinBundle.message("action.generate.tostring.template.single.with.super")
            else -> KotlinBundle.message("action.generate.tostring.template.single")
        }
        val klass = file.findElementAt(fixture.editor.caretModel.offset)?.getStrictParentOfType<KtClassOrObject>()
        try {
            with(KotlinGenerateToStringAction) {
                klass?.adjuster = { it.copy(templateName = template) }
            }
            return KotlinCodeInsightActionTester.performAction(action)
        } finally {
            with(KotlinGenerateToStringAction) { klass?.adjuster = null }
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
