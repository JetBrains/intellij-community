// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.structuralsearch.Matcher
import com.intellij.structuralsearch.PatternContext
import com.intellij.structuralsearch.StructuralSearchTestFixture
import com.intellij.structuralsearch.impl.matcher.compiler.PatternCompiler
import com.intellij.structuralsearch.inspection.SSBasedInspection
import com.intellij.structuralsearch.inspection.StructuralSearchProfileActionProvider
import com.intellij.structuralsearch.plugin.ui.SearchConfiguration
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.Assertions.assertNull

/**
 * Creates a [KotlinStructuralSearchFixture] on [codeInsightFixture], and enables a new [SSBasedInspection] for the test.
 * Declare it as an instance property. After the test, the fixture invalidates the Kotlin caches of the project.
 */
@TestOnly
fun kotlinStructuralSearchFixture(
    codeInsightFixture: TestFixture<LightJavaCodeInsightTestFixture>,
): TestFixture<KotlinStructuralSearchFixture> = testFixture("kotlinStructuralSearchFixture") {
    val fixture = codeInsightFixture.init()
    fixture.enableInspections(SSBasedInspection())
    initialized(KotlinStructuralSearchFixture(fixture)) {
        fixture.project.invalidateCaches()
    }
}

/**
 * Checks the structural search highlighting of a Kotlin file.
 */
@TestOnly
class KotlinStructuralSearchFixture internal constructor(private val fixture: LightJavaCodeInsightTestFixture) {
    private val configuration = SearchConfiguration().apply {
        name = "SSR"
        matchOptions.setFileType(KotlinFileType.INSTANCE)
    }

    /**
     * Configures the file `aaa.kt` with [highlighting], and checks that the SSR inspection of [pattern] gives the warnings of [highlighting].
     */
    fun doTest(pattern: String, highlighting: String, context: PatternContext = KotlinStructuralSearchProfile.DEFAULT_CONTEXT) {
        fixture.configureByText("aaa.kt", highlighting)
        val fileText = runReadActionBlocking { fixture.file.text }
        withCustomCompilerOptions(fileText, fixture.project, fixture.module) {
            testHighlighting(pattern, context)
        }
    }

    private fun testHighlighting(pattern: String, context: PatternContext) {
        val project = fixture.project
        val options = configuration.matchOptions.apply {
            fillSearchCriteria(pattern)
            patternContext = context
        }
        val message = runReadActionBlocking {
            Matcher.validate(project, options)
            StructuralSearchTestFixture.checkApplicableConstraints(options, PatternCompiler.compilePattern(project, options, true, false))
        }
        assertNull(message, "Constraint applicability error: $message\n")
        StructuralSearchProfileActionProvider.createNewInspection(configuration, project)
        fixture.testHighlighting(true, false, false)
    }
}
