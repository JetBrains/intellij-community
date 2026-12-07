// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.patternMatching.doPsiUnifierTest
import org.jetbrains.kotlin.psi.patternMatching.psiUnifierProjectDescriptor
import org.junit.jupiter.api.Assertions.assertTrue

abstract class AbstractK2PsiUnifierTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = ::psiUnifierProjectDescriptor)

    /**
     * Runs [doPsiUnifierTest] with [K2SemanticMatcher] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doPsiUnifierTest(fixture, it) { file -> getK2Matches(file) } }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE)
    }
}

/**
 * Returns the ranges of the [K2SemanticMatcher] matches of this pattern in [file].
 * Each match must also match the pattern in the reverse direction.
 */
private fun KtElement.getK2Matches(file: KtFile): List<TextRange> = analyze(file) {
    val matches = K2SemanticMatcher.findMatches(patternElement = this@getK2Matches, scopeElement = file)
    for (match in matches) {
        assertTrue(with(K2SemanticMatcher) { this@getK2Matches.isSemanticMatch(match) }) {
            "Unexpected asymmetry in matching of ${match.text} and ${this@getK2Matches.text}"
        }
    }

    matches.map { it.textRange }
}
