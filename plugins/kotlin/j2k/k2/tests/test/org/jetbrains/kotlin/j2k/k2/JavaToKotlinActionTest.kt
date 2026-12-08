//  Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class JavaToKotlinActionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    private val actionManager: ActionManager
        get() = ActionManager.getInstance()

    @Test
    fun testStandaloneActionVisibleWhenNoAiPlugin() {
        myFixture.configureByText(
            "Test.java", """
            public class Test {
                public void foo() {}
            }
        """.trimIndent()
        )

        val standaloneAction = actionManager.getAction("ConvertJavaToKotlin")
            ?: throw AssertionError("ConvertJavaToKotlin action should be registered")

        val actionGroup = actionManager.getAction("ConvertJavaToKotlinGroup") as? DefaultActionGroup
            ?: throw AssertionError("ConvertJavaToKotlinGroup action group should be registered")

        val standaloneEvent = createActionEvent()
        val groupEvent = createActionEvent()

        runReadAction { standaloneAction.update(standaloneEvent) }
        runReadAction { actionGroup.update(groupEvent) }

        assertTrue(
            standaloneEvent.presentation.isEnabledAndVisible,
            "Standalone action should be visible when group has only 1 action"
        )

        assertFalse(
            groupEvent.presentation.isEnabledAndVisible,
            "Action group should be hidden when it has only 1 child"
        )

        assertEquals(
            "Convert Java to Kotlin",
            standaloneAction.templatePresentation.text,
            "Standalone action should have the default text"
        )
    }

    @Test
    fun testActionGroupVisibleWhenAiPluginPresent() {
        myFixture.configureByText(
            "Test.java", """
            public class Test {
                public void foo() {}
            }
        """.trimIndent()
        )

        val standaloneAction = actionManager.getAction("ConvertJavaToKotlin")
            ?: throw AssertionError("ConvertJavaToKotlin action should be registered")

        val actionGroup = actionManager.getAction("ConvertJavaToKotlinGroup") as? DefaultActionGroup
            ?: throw AssertionError("ConvertJavaToKotlinGroup action group should be registered")

        val builtInActionInGroup = actionManager.getAction("ConvertJavaToKotlinInGroup")
            ?: throw AssertionError("ConvertJavaToKotlinInGroup action should be registered")

        val mockAiAction = object : AnAction("AI-assisted") {
            override fun actionPerformed(e: AnActionEvent) {}
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabledAndVisible = true
            }
        }

        actionGroup.add(mockAiAction)

        try {
            val standaloneEvent = createActionEvent()
            val groupEvent = createActionEvent()

            runReadAction { standaloneAction.update(standaloneEvent) }
            runReadAction { actionGroup.update(groupEvent) }

            assertFalse(
                standaloneEvent.presentation.isVisible,
                "Standalone action should be hidden when group has 2+ actions"
            )

            assertTrue(
                groupEvent.presentation.isEnabledAndVisible,
                "Action group should be visible when it has 2+ children"
            )

            assertTrue(
                groupEvent.presentation.isPopupGroup,
                "Action group should be a popup"
            )

            assertEquals(
                "Static Analysis",
                builtInActionInGroup.templatePresentation.text,
                "Static Analysis action in group should have 'Static Analysis' text"
            )
        } finally {
            actionGroup.remove(mockAiAction)
        }
    }

    @Test
    fun testStandaloneActionHiddenWithNonJavaFile() {
        myFixture.configureByText(
            "Test.kt", """
            class Test {
                fun foo() {}
            }
        """.trimIndent()
        )

        val standaloneAction = actionManager.getAction("ConvertJavaToKotlin")
            ?: throw AssertionError(
                "ConvertJavaToKotlin action should be registered. " +
                        "Available actions: ${actionManager.getActionIdList("").joinToString { it }}"
            )

        val event = createActionEvent()
        runReadAction { standaloneAction.update(event) }

        assertFalse(
            event.presentation.isEnabledAndVisible,
            "Standalone action should be disabled for non-Java files"
        )
    }

    @Test
    fun testActionHiddenForEmptyDirectory() {
        myFixture.configureByText("Dummy.java", "class Dummy {}")

        val emptyDir = WriteAction.computeAndWait<_, Exception> {
            myFixture.file.virtualFile.parent.createChildDirectory(this, "emptyPkg")
        }
        try {
            val event = createActionEventForFiles(emptyDir)
            runReadAction { standaloneAction().update(event) }

            assertFalse(
                event.presentation.isEnabledAndVisible,
                "Action should not be visible for an empty package directory"
            )
        } finally {
            WriteAction.runAndWait<Exception> { emptyDir.delete(this) }
        }
    }

    @Test
    fun testActionHiddenForPackageWithoutJavaFiles() {
        val kotlinFile = myFixture.addFileToProject("kotlinOnlyPkg/subPkg/Foo.kt", "class Foo")
        val packageDir = kotlinFile.virtualFile.parent.parent

        val event = createActionEventForFiles(packageDir)
        runReadAction { standaloneAction().update(event) }

        assertFalse(
            event.presentation.isEnabledAndVisible,
            "Action should not be visible for a package whose subpackages contain no Java files"
        )
    }

    @Test
    fun testActionVisibleForPackageWithJavaFileInSubpackage() {
        val javaFile = myFixture.addFileToProject("javaPkg/subPkg/Foo.java", "public class Foo {}")
        val packageDir = javaFile.virtualFile.parent.parent

        val event = createActionEventForFiles(packageDir)
        runReadAction { standaloneAction().update(event) }

        assertTrue(
            event.presentation.isEnabledAndVisible,
            "Action should be visible for a package with a Java file in a subpackage"
        )
    }

    private fun standaloneAction(): AnAction =
        actionManager.getAction("ConvertJavaToKotlin")
            ?: throw AssertionError("ConvertJavaToKotlin action should be registered")

    private fun createActionEventForFiles(vararg files: VirtualFile): AnActionEvent {
        val dataContext = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, myFixture.project)
            .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(*files))
            .add(DataKey.create<Module>("module"), myFixture.module)
            .build()

        return TestActionEvent.createTestEvent(dataContext)
    }

    private fun createActionEvent(): AnActionEvent {
        val dataContext = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, myFixture.project)
            .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(myFixture.file.virtualFile))
            .add(CommonDataKeys.PSI_FILE, myFixture.file)
            .add(CommonDataKeys.EDITOR, myFixture.editor)
            .build()

        return TestActionEvent.createTestEvent(dataContext)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}