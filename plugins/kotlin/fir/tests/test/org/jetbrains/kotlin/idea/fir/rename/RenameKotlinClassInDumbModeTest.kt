// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.rename

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.refactoring.actions.RenameElementAction
import com.intellij.refactoring.actions.RenameFileAction
import com.intellij.refactoring.rename.RenameDialog
import com.intellij.refactoring.rename.RenameHandlerRegistry
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.UiInterceptors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
@RegistryKey(key = "rename.files.in.dumb.mode.enable", value = "true")
open class RenameKotlinClassInDumbModeTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun `test rename kotlin class in dumb mode renames only parent file`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("TestClass.kt", "class TestClass {}")

        val ktFile = myFixture.file as KtFile
        val ktClass = readAction { ktFile.declarations.filterIsInstance<KtClass>().first() }

        interceptRenameDialogAndInvokeRename("RenamedClass.kt")

        val project = myFixture.project
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
                RenameElementAction().actionPerformed(createEvent(project, ktClass))
            }
        }

        readAction {
            assertEquals("TestClass", ktClass.name)
            assertEquals("RenamedClass.kt", ktFile.name)
        }
    }

    @Test
    fun `test rename file action works in dumb mode`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("TestClass.kt", "class TestClass {}")

        val ktFile = myFixture.file as KtFile
        val ktClass = readAction { ktFile.declarations.filterIsInstance<KtClass>().first() }
        interceptRenameDialogAndInvokeRename("RenamedFile.kt")
        val project = myFixture.project
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
                RenameFileAction().actionPerformed(createEvent(project, ktClass))
            }
        }

        readAction {
            assertEquals("TestClass", ktClass.name)
            assertEquals("RenamedFile.kt", ktFile.name)
        }
    }

    @Test
    fun `test rename kotlin class in dumb mode has no rename handlers`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("FileName.kt", "class DifferentClass {}")

        val ktFile = myFixture.file as KtFile
        val ktClass = readAction { ktFile.declarations.filterIsInstance<KtClass>().first() }

        val project = myFixture.project
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
                val dataContext = createEvent(project, ktClass).dataContext
                val handlers = RenameHandlerRegistry.getInstance().getRenameHandlers(dataContext)
                val usableHandlers = handlers.filter { DumbService.getInstance(project).isUsableInCurrentContext(it) }
                assertTrue(usableHandlers.isEmpty(), "Rename should be unavailable in dumb mode when class name differs from file")
            }
        }

        readAction {
            assertEquals("DifferentClass", ktClass.name)
            assertEquals("FileName.kt", ktFile.name)
        }
    }

    private fun interceptRenameDialogAndInvokeRename(newName: String) {
        UiInterceptors.register(object : UiInterceptors.UiInterceptor<RenameDialog>(RenameDialog::class.java) {
            override fun doIntercept(component: RenameDialog) {
                component.performRename(newName)
            }
        })
    }

    private fun createEvent(project: Project, psiElement: PsiElement): AnActionEvent {
        val context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.PSI_ELEMENT, psiElement)
            .build()
        return TestActionEvent.createTestEvent(context)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
