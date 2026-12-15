// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.inline

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.containers.MultiMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinInlinePropertyConflictsTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun noInitializer() {
        assertConflicts("fun usage() { val x: Int; println(x) }", NO_INITIALIZER)
    }

    @Test
    fun multipleAssignments() {
        assertConflicts("fun usage() { var x: Int; x = 1; x = 2; println(x) }", NO_SINGLE_DEFINITION)
    }

    @Test
    fun reassignedInitializer() {
        assertConflicts("fun usage() { var x = 1; x = 2; println(x) }", NO_SINGLE_DEFINITION)
    }

    @Test
    fun compoundAssignment() {
        assertConflicts("fun usage() { var x = 1; x++; println(x) }", NO_SINGLE_DEFINITION)
    }

    @Test
    fun initializer() {
        assertConflicts("fun usage() { val x = 1; println(x) }")
    }

    @Test
    fun separateInitializer() {
        assertConflicts("fun usage() { val x: Int; x = 1; println(x) }")
    }

    @Test
    fun customGetter() {
        assertConflicts("val x: Int get() = 1\nfun usage() { println(x) }")
    }

    @Test
    fun unusedPropertyWithoutInitializer() {
        assertConflicts("fun usage() { val x: Int }", NO_INITIALIZER)
    }

    private fun assertConflicts(code: String, vararg expected: String) = timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
            fixture.configureByText("test.kt", code)
        }
        val messages = readAction {
            val property = fixture.file.collectDescendantsOfType<KtProperty>().single()
            val processor = KotlinInlinePropertyProcessor(
                declaration = property,
                reference = null,
                inlineThisOnly = false,
                deleteAfter = true,
                isWhenSubjectVariable = false,
                statementToDelete = null,
                project = fixture.project
            )
            val conflicts = MultiMap<PsiElement, String>()
            processor.collectConflicts(processor.findUsages(), conflicts)
            conflicts.values().toList()
        }
        assertEquals(expected.toList(), messages)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
        private const val NO_INITIALIZER = "Cannot perform refactoring.\nVariable x has no initializer"
        private const val NO_SINGLE_DEFINITION = "Cannot perform refactoring.\nCannot find a single definition to inline"
    }
}
