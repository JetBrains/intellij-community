/*
 * Copyright 2010-2022 JetBrains s.r.o. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.service
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinAnnotationsResolver
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinAnnotationsResolverFactory
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.psiUtil.getElementTextWithContext
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

abstract class AbstractIdeKotlinAnnotationsResolverTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    private val expectedAnnotationsDirective: String = "// ANNOTATION:"

    private val annotationsResolver: KotlinAnnotationsResolver
        get() = myFixture.project.service<KotlinAnnotationsResolverFactory>()
            .createAnnotationResolver(GlobalSearchScope.projectScope(myFixture.project))

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val mainTestFile = File(path)
        val allTestFiles = listOf(mainTestFile) + resolveDependencyFiles(mainTestFile)

        val testDataDirectory = File(myFixture.testDataPath)
        myFixture.configureByFiles(*allTestFiles.map { it.toRelativeString(testDataDirectory) }.toTypedArray())

        val (expectedAnnotations, actualAnnotations) = runReadActionBlocking {
            val annotatedElement = myFixture.elementAtCaret.parentOfType<KtAnnotated>(withSelf = true)
                ?: error("Expected KtAnnotation element at the caret: ${myFixture.elementAtCaret.getElementTextWithContext()}")

            val actualAnnotations = annotationsResolver.annotationsOnDeclaration(annotatedElement).sortedBy { it.toString() }
            val expectedAnnotations = InTextDirectivesUtils.findListWithPrefixes(
                myFixture.editor.document.text,
                expectedAnnotationsDirective
            ).filter { it.isNotEmpty() }
            expectedAnnotations to actualAnnotations.map { it.toString() }
        }

        assertEquals(
            expectedAnnotations,
            actualAnnotations,
            "Expected annotations not found on the element under the caret:",
        )
    }

    private fun resolveDependencyFiles(mainFile: File): List<File> {
        val dependencySuffixes = listOf(".dependency.kt", ".dependency1.kt", ".dependency2.kt")

        return dependencySuffixes
            .map { suffix -> mainFile.resolveSiblingWithDifferentExtension(suffix) }
            .filter { it.exists() }
    }

    private fun File.resolveSiblingWithDifferentExtension(newExtension: String): File =
        resolveSibling("$nameWithoutExtension$newExtension")

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
