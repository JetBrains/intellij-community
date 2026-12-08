// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.k2.codeinsight.fixes.replaceWith.DeprecatedSymbolUsageFix
import org.jetbrains.kotlin.idea.quickfix.replaceWith.ReplaceWithData
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test

@TestApplication
@TestRoot("idea/tests")
@TestDataPath("/")
@TestMetadata("testData/quickfix.special/deprecatedSymbolUsage")
class DeprecatedSymbolUsageFixSpecialTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun testMemberInCompiledClass() {
        doTest("this.matches(input)")
    }

    @Test
    fun testDefaultParameterValuesFromLibrary() {
        doTest("""prefix + joinTo(StringBuilder(), separator, "", postfix, limit, truncated, transform)""")
    }

    @Test
    fun testUnusedLambdaArgument() {
        doTest("newFunction(x, { it * 2 })")
    }

    private fun doTest(pattern: String) {
        val testPath = fixture.getTestName(true) + ".kt"
        fixture.configureByFile(testPath)

        val nameExpression = runReadAction {
            val offset = fixture.editor.caretModel.offset
            val element = fixture.file.findElementAt(offset)
            element!!.parents.firstNotNullOf { it as? KtSimpleNameExpression }
        }
        runInEdtAndWait {
            val project = fixture.project
            val fix = ActionUtil.underModalProgress(project, "") {
                DeprecatedSymbolUsageFix(nameExpression,
                    ReplaceWithData(pattern, emptyList(), false))
            }

            WriteCommandAction.runWriteCommandAction(project) {
                fix.invoke(project, fixture.editor, fixture.file)
            }
        }

        fixture.checkResultByFile("$testPath.after")
    }

    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
