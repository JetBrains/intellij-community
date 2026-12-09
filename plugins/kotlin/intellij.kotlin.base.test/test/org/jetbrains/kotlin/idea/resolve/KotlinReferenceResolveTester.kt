// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.resolve

import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.util.PathUtil
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.util.toLowerCaseAsciiOnly
import org.jetbrains.kotlin.idea.completion.test.configureByFilesWithSuffixes
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.test.util.renderAsGotoImplementation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs a reference resolve test on [fixture].
 *
 * The main file has one or more carets. For each caret, the `// REF:` directive (`// REF<n>:` for the caret `n`) gives
 * the expected rendering of the resolved element. The `// REF_EMPTY` directive expects an unresolved reference.
 * With the `// MULTIRESOLVE` directive, the tester compares the sorted renderings of all the multi-resolve results.
 *
 * The hooks replace the open members of the JUnit 3 base:
 * - [expectedReferences] reads the expected renderings of the caret `index` from the text of the file.
 * - [render] renders a resolved element. With [replacePlaceholders], the tester replaces the test data path and a jar path.
 * - [wrapReference] wraps the reference at a caret of a single resolve test.
 * - [checkResolvedTo] checks the resolved element of a single resolve test.
 * - [performAdditionalResolveChecks] checks the resolved elements.
 *
 * The checks run off the EDT, each in a read action.
 */
@TestOnly
class KotlinReferenceResolveTester(
    private val fixture: CodeInsightTestFixture,
    private val expectedReferences: (text: String, index: Int) -> List<String> = ::getK2ExpectedReferences,
    private val render: (PsiElement) -> String = { it.renderAsGotoImplementation() },
    private val replacePlaceholders: Boolean = true,
    private val wrapReference: (PsiReference) -> PsiReference = { it },
    private val checkResolvedTo: (ExpectedResolveData, PsiReference, PsiElement) -> Unit = ::checkIsReferenceTo,
    private val performAdditionalResolveChecks: (List<PsiElement>) -> Unit = {},
) {
    /**
     * Runs the test of the Kotlin [mainFile]. [configure] opens the test files, by default with [configureReferenceResolveTest].
     * The checks run only when the `IGNORE_K2` directive of [IgnoreTests] does not disable the test.
     * [configure] and the checks run in coroutines with a timeout of 2 minutes.
     */
    fun doTest(mainFile: File, configure: suspend () -> Unit = { configureReferenceResolveTest(fixture, mainFile) }) {
        timeoutRunBlocking(timeout = 2.minutes) { configure() }
        IgnoreTests.runTestIfNotDisabledByFileDirective(mainFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            timeoutRunBlocking(timeout = 2.minutes) { performChecks() }
        }
    }

    /**
     * Checks the references at the carets of the file of [fixture].
     */
    suspend fun performChecks() {
        val fileText = readAction { fixture.file.text }
        if (InTextDirectivesUtils.isDirectiveDefined(fileText, MULTIRESOLVE)) {
            doMultiResolveTest(fileText)
        }
        else {
            doSingleResolveTest(fileText)
        }
    }

    private suspend fun doSingleResolveTest(fileText: String) {
        forEachCaret { index, offset ->
            val expectedResolveData = readResolveData(fileText, expectedReferences(fileText, index))
            readAction {
                val psiReference = fixture.file.findReferenceAt(offset)?.let(wrapReference)
                checkReferenceResolve(
                    expectedResolveData,
                    offset,
                    psiReference,
                    render = if (replacePlaceholders) ::renderWithoutTempDirPath else render,
                    replacePlaceholders = replacePlaceholders,
                ) { reference, resolveTo ->
                    checkResolvedTo(expectedResolveData, reference, resolveTo)
                    performAdditionalResolveChecks(listOf(resolveTo))
                }
            }
        }
    }

    /**
     * Renders [element] with [render] and replaces the temp directory path of [fixture] with `/src`.
     * The temp directory is the source root. The source root of the JUnit 3 light fixture was `temp:///src`,
     * so the expected rendering of a source file is `/src.<file name>`.
     */
    private fun renderWithoutTempDirPath(element: PsiElement): String {
        val tempDirPath = PathUtil.toSystemIndependentName(fixture.tempDirPath)
        return PathUtil.toSystemIndependentName(render(element)).replace(tempDirPath, "/src")
    }

    private suspend fun doMultiResolveTest(fileText: String) {
        forEachCaret { index, offset ->
            val expectedReferences = expectedReferences(fileText, index)

            val actualResolvedTo = readAction {
                val psiReference = fixture.file.findReferenceAt(offset)
                assertTrue(psiReference is PsiPolyVariantReference)
                psiReference as PsiPolyVariantReference

                val results = psiReference.multiResolve(true).map { result ->
                    result.element ?: fail("Reference $psiReference was resolved to $result without psi element")
                }

                performAdditionalResolveChecks(results)
                results.map(render)
            }

            assertEquals(expectedReferences.sorted(), actualResolvedTo.sorted(), "Not matching for reference #$index")
        }
    }

    private suspend fun forEachCaret(action: suspend (index: Int, offset: Int) -> Unit) {
        val offsets = readAction { fixture.editor.caretModel.allCarets.map { it.offset } }
        val singleCaret = offsets.size == 1
        for ((index, offset) in offsets.withIndex()) {
            action(if (singleCaret) -1 else index + 1, offset)
        }
    }
}

/**
 * The expected result of a single resolve test, see [readResolveData].
 */
@TestOnly
class ExpectedResolveData(
    private val shouldBeUnresolved: Boolean?,
    val referenceString: String,
    val skipIsReferenceToCheck: Boolean,
) {
    fun shouldBeUnresolved(): Boolean {
        return shouldBeUnresolved!!
    }
}

const val MULTIRESOLVE: String = "MULTIRESOLVE"
const val REF_EMPTY: String = "REF_EMPTY"
const val SKIP_IS_REFERENCE_TO_CHECK: String = "SKIP_IS_REFERENCE_TO_CHECK"

/**
 * Configures the Kotlin [mainFile] and its `.Data` files on [fixture], relative to the test data path of [fixture].
 */
@TestOnly
fun configureReferenceResolveTest(fixture: CodeInsightTestFixture, mainFile: File) {
    assert(mainFile.extension.toLowerCaseAsciiOnly() == "kt") { "Kotlin file expected: $mainFile" }
    fixture.configureByFilesWithSuffixes(mainFile, File(fixture.testDataPath), ".Data")
}

/**
 * Returns the `// REF_K2:` renderings of the caret [index], or the `// REF:` renderings when the file has no `REF_K2` directive.
 */
@TestOnly
fun getK2ExpectedReferences(text: String, index: Int): List<String> {
    return getExpectedReferences(text, index, "REF_K2").ifEmpty {
        getExpectedReferences(text, index, "REF")
    }
}

/**
 * Checks that [reference] is a reference to [element], unless the `SKIP_IS_REFERENCE_TO_CHECK` directive is set.
 */
@TestOnly
fun checkIsReferenceTo(resolveData: ExpectedResolveData, reference: PsiReference, element: PsiElement) {
    if (resolveData.skipIsReferenceToCheck) {
        return
    }

    assertTrue(
        reference.isReferenceTo(element),
        "${reference::class.simpleName} is supposed to reference ${element::class.simpleName}",
    )
}

@TestOnly
fun readResolveData(fileText: String, expectedReferences: List<String>): ExpectedResolveData {
    val shouldBeUnresolved = InTextDirectivesUtils.isDirectiveDefined(fileText, REF_EMPTY)
    val skipIsReferenceToCheck = InTextDirectivesUtils.isDirectiveDefined(fileText, SKIP_IS_REFERENCE_TO_CHECK)

    val referenceToString: String
    if (shouldBeUnresolved) {
        assertTrue(expectedReferences.isEmpty(), "REF: directives will be ignored for $REF_EMPTY test: $expectedReferences")
        referenceToString = "<empty>"
    }
    else {
        assertTrue(
            expectedReferences.size == 1,
            "Must be a single ref: $expectedReferences.\n" +
                    "Use $MULTIRESOLVE if you need multiple refs\nUse $REF_EMPTY for an unresolved reference"
        )
        referenceToString = expectedReferences[0]
        assertNotNull(referenceToString, "Test data wasn't found, use \"// REF: \" directive")
    }

    return ExpectedResolveData(
        shouldBeUnresolved = shouldBeUnresolved,
        referenceString = referenceToString,
        skipIsReferenceToCheck = skipIsReferenceToCheck,
    )
}

@TestOnly
fun getExpectedReferences(fileText: String, index: Int, refMarkerText: String): List<String> {
    // Navigation element might be a file (see ReferenceResolveInJavaTestGenerated.testPackageFacade())
    val prefix = if (index > 0) "// $refMarkerText$index:" else "// $refMarkerText:"
    return InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, prefix)
}

/**
 * Resolves [psiReference] and compares the rendering of the result with [expectedResolveData].
 * [checkResolvedTo] checks the resolved element. The resolve runs in a read action. Call the other code in a read action.
 */
@TestOnly
fun checkReferenceResolve(
    expectedResolveData: ExpectedResolveData,
    offset: Int,
    psiReference: PsiReference?,
    render: (PsiElement) -> String = { it.renderAsGotoImplementation() },
    replacePlaceholders: Boolean = true,
    checkResolvedTo: (PsiReference, PsiElement) -> Unit = { _, _ -> },
) {
    val expectedString = expectedResolveData.referenceString
    if (psiReference != null) {
        val resolvedTo = runReadAction { psiReference.resolve() }
        if (resolvedTo != null) {
            checkResolvedTo(psiReference, resolvedTo)
            val renderedResolvedTo = render(resolvedTo)
            val resolvedToElementStr = if (replacePlaceholders) replacePlaceholders(renderedResolvedTo) else renderedResolvedTo
            assertEquals(
                expectedString,
                resolvedToElementStr,
                "Found reference to '$resolvedToElementStr', but '$expectedString' was expected",
            )
        }
        else {
            if (!expectedResolveData.shouldBeUnresolved()) {
                assertNull(
                    expectedString,
                    "Element $psiReference (${psiReference.element.text}) wasn't resolved to anything, but $expectedString was expected",
                )
            }
        }
    }
    else {
        assertNull(expectedString, "No reference found at offset: $offset, but one resolved to $expectedString was expected")
    }
}

private fun replacePlaceholders(actualString: String): String {
    val replaced = PathUtil.toSystemIndependentName(actualString)
        .replace(IDEA_TEST_DATA_DIR.path, "/<test dir>")
        .replace("//", "/") // additional slashes to fix discrepancy between windows and unix
    if ("!/" in replaced) {
        return replaced.replace(replaced.substringBefore("!/"), "<jar>")
    }
    return replaced
}
