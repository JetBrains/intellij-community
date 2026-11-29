// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import com.google.gson.JsonObject
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRefactoringListener
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions
import com.intellij.refactoring.modplan.rename.impl.ModPlanRenameFlow
import com.intellij.refactoring.rename.ModPlanJavaRenameOptions
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.PlatformTestUtil
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.refactoring.loadTestConfiguration
import org.jetbrains.kotlin.idea.refactoring.rename.AutomaticOverloadsRenamer
import org.jetbrains.kotlin.idea.refactoring.rename.ModPlanKotlinRenameOptions
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * The tests of the legacy rename of Kotlin, run on the ModPlan engine. A test that fails here is a difference of the ModPlan rename from the
 * legacy one; the known ones are in [KNOWN_GAPS], by their reason, and such a test fails once the gap is gone.
 *
 * A test that starts at the caret goes through the rename handler and the rename dialog, as in the IDE, so it runs [ModPlanRenameFlow]. It
 * fails if the flow falls back to the legacy rename.
 */
abstract class AbstractFirRenameOnModPlanTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = ::firRenameProjectDescriptor)
    private lateinit var testName: String

    @BeforeEach
    fun enableModPlanRename(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
        Registry.get("refactoring.rename.modPlan").setValue(true, fixture.testRootDisposable)
        ModPlanRenameFlow.failOnLegacyInTests(fixture.testRootDisposable)
    }

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val writtenFiles = AtomicInteger()
        ExtensionTestUtil.addExtensions(
            ExtensionPointName("com.intellij.refactoring.modPlanListener"),
            listOf(object : ModPlanRefactoringListener {
                override fun onRefactoringDone(copy: PsiFile) {
                    writtenFiles.incrementAndGet()
                }
            }),
            fixture.testRootDisposable,
        )
        val name = testName.removePrefix("test")
        if (name in KNOWN_GAPS.values.flatten()) {
            val failure = runCatching { doFirRenameTest(fixture, path, ::runRenameOnModPlan) }.exceptionOrNull()
            assertNotNull(failure, "The known gap is gone: remove $testName from KNOWN_GAPS")
            return
        }
        doFirRenameTest(fixture, path, ::runRenameOnModPlan)
        // A test that starts at the caret can rename in a Kotlin rename handler, before the ModPlan flow.
        if (loadTestConfiguration(File(path)).getString("type") != "AUTO_DETECT") return
        val isListed = name in NOT_ON_MODPLAN.values.flatten()
        if (writtenFiles.get() == 0) {
            assertTrue(isListed, "The rename does not write on the ModPlan engine: add $name to NOT_ON_MODPLAN")
        } else {
            assertFalse(isListed, "The rename writes on the ModPlan engine: remove $name from NOT_ON_MODPLAN")
        }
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

/**
 * The tests that start at the caret and pass with no write of the ModPlan engine, by their reason. In the IDE a Kotlin rename handler
 * takes the element before the ModPlan flow. Such a test fails once the ModPlan engine writes in it.
 */
private val NOT_ON_MODPLAN: Map<String, List<String>> = mapOf(
    "The inline rename of a label or of an import alias at a usage runs in the editor, as for a local variable" to listOf(
        "LabeledLambdaByLabelRef_LabeledLambdaByLabelRef",
        "LabeledLambdaByLabelRefAfterLabel_LabeledLambdaByLabelRefAfterLabel",
        "LabeledLambdaByLabelRefBeforeLabel_LabeledLambdaByLabelRefBeforeLabel",
        "LabeledLoopByLabelRefInBreak2_LabeledLoopByLabelRefInBreak",
        "LabeledLoopByLabelRefInContinue2_LabeledLoopByLabelRefInContinue",
        "LabeledReturnInLambdaAfterLabel_LabeledReturnInLambdaAfterLabel",
        "LabeledReturnInLambdaBeforeLabel_LabeledReturnInLambdaBeforeLabel",
        "ImportAliasByRef_ImportAliasByRef",
        "JavaClassImportAliasByRef_JavaClassImportAliasByRef",
        "ObjectFunctionImportAliasByRef_ObjectFunctionImportAliasByRef",
        "ObjectPropertyImportAliasByRef_ObjectPropertyImportAliasByRef",
    ),
    "The inline rename of a destructuring variable runs in the editor, and it finds the conflict there" to listOf(
        "DestrVariable_DestrVar",
    ),
    "A Kotlin rename handler refuses the element: a synthetic declaration, or the backing field `field`" to listOf(
        "BackingField_BackingField",
        "DataClassComponentN_DataClassComponentN",
        "DataClassCopy_DataClassCopy",
        "DataClassCopyFromJava_DataClassCopy",
        "EnumGetEntriesFromJava_EnumValueOf",
        "EnumValueOf_EnumValueOf",
        "EnumValueOfFromJava_EnumValueOf",
        "JavaEnumValueOf_JavaEnumValueOf",
    ),
)
