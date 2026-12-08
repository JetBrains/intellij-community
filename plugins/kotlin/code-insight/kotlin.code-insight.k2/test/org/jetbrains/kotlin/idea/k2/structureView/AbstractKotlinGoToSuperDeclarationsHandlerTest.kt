// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.structureView

import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiNamedElement
import org.jetbrains.kotlin.idea.base.psi.callableIdIfNotLocal
import org.jetbrains.kotlin.idea.base.psi.classIdIfNonLocal
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.codeInsight.SuperDeclaration
import org.jetbrains.kotlin.idea.k2.codeinsight.KotlinGoToSuperDeclarationsHandler
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/**
 * Runs the tests of [KotlinGoToSuperDeclarationsHandler] on one file.
 * The `.expected` file next to the test file gives the expected super declarations.
 * A test file with `withJava` in its path also opens the Java file with the same name.
 */
abstract class AbstractKotlinGoToSuperDeclarationsHandlerTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ performTest(File(it)) }, javaClass, testDataFilePath)
    }

    private fun performTest(testFile: File) {
        fixture.testDataPath = testFile.parent
        val testFilePath = testFile.name
        if (testFilePath.contains("withJava")) {
            fixture.configureByFile(testFilePath.replace("kt", "java"))
        }
        val file = fixture.configureByFile(testFilePath) as KtFile
        val actualText = ReadAction.computeBlocking<String, RuntimeException> {
            val declaration = KotlinGoToSuperDeclarationsHandler.findTargetDeclaration(file, fixture.editor)
            val superDeclarations = declaration?.let { KotlinGoToSuperDeclarationsHandler.findSuperDeclarations(it) }
            render(superDeclarations?.items ?: emptyList())
        }
        val expectedFile = File(testFile.parentFile, testFile.nameWithoutExtension + ".expected." + testFile.extension)
        KotlinTestHelpers.assertEqualsToPath(expectedFile.toPath(), actualText)
    }

    private fun render(superDeclarations: List<SuperDeclaration>): String {
        return buildString {
            for (superDeclaration in superDeclarations) {
                val description = when (val declaration = superDeclaration.declaration.element) {
                    is KtClassOrObject -> declaration.classIdIfNonLocal?.toString()
                    is KtCallableDeclaration -> declaration.callableIdIfNotLocal?.toString()
                    is PsiNamedElement -> declaration.toString()
                    else -> declaration?.javaClass?.simpleName
                }
                appendLine(superDeclaration::class.simpleName + ": " + (description ?: "null"))
            }
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}