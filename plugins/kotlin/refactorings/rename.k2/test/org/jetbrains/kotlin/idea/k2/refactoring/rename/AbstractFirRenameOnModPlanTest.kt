// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import com.google.gson.JsonObject
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions
import com.intellij.refactoring.rename.ModPlanJavaRenameOptions
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.PlatformTestUtil
import org.jetbrains.kotlin.idea.refactoring.rename.AutomaticOverloadsRenamer
import org.jetbrains.kotlin.idea.refactoring.rename.ModPlanKotlinRenameOptions
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo

/**
 * The tests of the legacy rename of Kotlin, run on the ModPlan engine. A test that fails here is a difference of the ModPlan rename from the
 * legacy one; the known ones are in [KNOWN_GAPS], by their reason, and such a test fails once the gap is gone.
 */
abstract class AbstractFirRenameOnModPlanTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = ::firRenameProjectDescriptor)
    private lateinit var testName: String

    @BeforeEach
    fun rememberTestName(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
    }

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        if (testName.removePrefix("test") !in KNOWN_GAPS.values.flatten()) {
            doFirRenameTest(fixture, path, ::runRenameOnModPlan)
            return
        }
        val failure = runCatching { doFirRenameTest(fixture, path, ::runRenameOnModPlan) }.exceptionOrNull()
        assertNotNull(failure, "The known gap is gone: remove $testName from KNOWN_GAPS")
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(FIR_RENAME_DESCRIPTOR)
    }
}

/** Renames [substitution] on the ModPlan engine as `runRenameProcessor` of the legacy tests renames it, with every automatic renamer. */
internal fun runRenameOnModPlan(
    project: Project,
    newName: String,
    substitution: PsiElement?,
    renameParamsObject: JsonObject,
    isSearchInComments: Boolean,
    isSearchTextOccurrences: Boolean
) {
    if (substitution == null) return
    if (renameParamsObject["overloadRenamer.onlyPrimaryElement"]?.asBoolean == true) {
        with(AutomaticOverloadsRenamer) { substitution.elementFilter = { false } }
    }
    // As the legacy test, which gives the substituted element to RenameProcessor: no substitution, no question about the base method.
    val options = ModPlanOptionValues.EMPTY.with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, isSearchInComments)
        .with(ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES, isSearchTextOccurrences)
        .with(ModPlanJavaRenameOptions.RENAME_BASE_METHOD, false)
        .with(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR, renameParamsObject["renameOtherAccessor"]?.asBoolean ?: true)
    ModPlanRenameTestSupport.renameOnModPlan(
        project, substitution, newName, substitute = false, ModPlanRenameTestSupport.withEveryRenamer(options)
    )
}

private val KNOWN_GAPS: Map<String, List<String>> = mapOf(
    "The unused imports of a file of a related rename: the legacy rename keeps them, as it optimizes only the files of the usages. The gap goes with the legacy rename" to listOf(
        "AutomaticRenamerKotlinTestClassForFacade_AutomaticRenamerKotlinTestClassForFacade",
    ),
    "Not analyzed yet: the text differs, or an edit fails" to listOf(
    ),
)
