// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.generate

import com.intellij.codeInsight.generation.EqualsHashCodeTemplatesManagerBase
import com.intellij.openapi.util.io.FileUtil
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.codeInsight.generate.KotlinCodeInsightActionTester
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.KotlinEqualsHashCodeTemplatesManager
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.KotlinGenerateEqualsAndHashcodeAction
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Runs the "Generate equals() and hashCode()" tests of [KotlinCodeInsightActionTester] with [KotlinGenerateEqualsAndHashcodeAction].
 *
 * The `// TEMPLATES: ` directive gives the IntelliJ templates of the Template list for the class at the caret, separated by commas.
 */
abstract class AbstractFirGenerateHashCodeAndEqualsActionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest(
            { path ->
                val expectedTemplates = InTextDirectivesUtils.findStringWithPrefixes(FileUtil.loadFile(File(path), true), "// TEMPLATES: ")
                    ?.split(",")
                    ?.map { it.trim() }
                KotlinCodeInsightActionTester(
                    fixture,
                    createAction = { KotlinGenerateEqualsAndHashcodeAction() },
                    performAction = { action ->
                        expectedTemplates?.let(::checkTemplates)
                        KotlinCodeInsightActionTester.performAction(action)
                    },
                ).doHashCodeAndEqualsTest(path)
            },
            javaClass,
            testDataFilePath,
        )
    }

    /**
     * Compares the IntelliJ templates that the Template list shows for the class at the caret with [expectedTemplates].
     * The user templates are not compared.
     */
    private fun checkTemplates(expectedTemplates: List<String>) {
        val klass = fixture.file.findElementAt(fixture.caretOffset)?.getNonStrictParentOfType<KtClass>()
            ?: error("No class at the caret")
        val manager = KotlinEqualsHashCodeTemplatesManager.getInstance()
        val templates = manager.runWithExtensionTemplatesFor(klass) {
            manager.allTemplates
                .filter { it.isDefault }
                .map(EqualsHashCodeTemplatesManagerBase::getTemplateBaseName)
                .distinct()
        }
        assertEquals(expectedTemplates, templates)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
