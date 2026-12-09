// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.actions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.statistics.StatisticsInfo
import com.intellij.psi.statistics.StatisticsManager
import com.intellij.psi.statistics.impl.StatisticsManagerImpl
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.codeinsight.api.classic.quickfixes.KotlinAutoImportCallableWeigher
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.quickfix.AutoImportVariant
import org.jetbrains.kotlin.idea.util.ClassImportFilter
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the add import action test of [testPath] on [fixture].
 *
 * The test configures the `.dependency.kt`, `.dependency1.kt` and `.dependency2.kt` files next to the test file, and then the test file.
 * It invokes each available "Import" fix, and compares the file with the `.after` file.
 * The `// EXPECT_VARIANT_IN_ORDER` and `// EXPECT_VARIANT_NOT_PRESENT` directives check the import variants.
 * The `// INCREASE_USE_COUNT`, `// ENABLE_CALL_EXTENSIONS`, `// IMPORT_NESTED_CLASSES:` and `// CLASS_IMPORT_FILTER_VETO_REGEX:` directives
 * set up the test. A test file with `IGNORE_K2` must fail.
 */
@TestOnly
fun doAddImportActionTest(fixture: JavaCodeInsightTestFixture, testPath: String) {
    val mainFile = File(testPath)
    IgnoreTests.runTestIfNotDisabledByFileDirective(mainFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
        val fileName = mainFile.name
        val testRootDisposable = fixture.testRootDisposable

        val dependencySuffixes = listOf(".dependency.kt", ".dependency1.kt", ".dependency2.kt")
        for (suffix in dependencySuffixes) {
            val depFilePath = fileName.replace(".kt", suffix)
            if (File(fixture.testDataPath, depFilePath).exists()) {
                fixture.configureByFile(depFilePath)
            }
        }

        val fileText = FileUtil.loadFile(mainFile, true)
        assertTrue(fileText.contains("<caret>"), "\"<caret>\" is missing in file \"$mainFile\"")

        // enable extensions if there is a corresponding directive in the test.
        if (InTextDirectivesUtils.isDirectiveDefined(fileText, ENABLE_CALL_EXTENSIONS_DIRECTIVE)) {
            KotlinAutoImportCallableWeigher.EP_NAME.point.registerExtension(
                MockAutoImportCallableWeigher(),
                testRootDisposable
            )
        }

        val file = fixture.configureByFile(fileName)
        runReadAction { (file as? KtFile)?.kotlinCustomSettings }?.let { settings ->
            InTextDirectivesUtils.getPrefixedBoolean(fileText, "// IMPORT_NESTED_CLASSES:")?.let { settings.IMPORT_NESTED_CLASSES = it }
        }

        InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// CLASS_IMPORT_FILTER_VETO_REGEX:").forEach {
            val regex = Regex(".*${it.trim()}.*")
            val filterExtension = ClassImportFilter { classInfo, _ -> !classInfo.fqName.asString().matches(regex) }
            ClassImportFilter.EP_NAME.point.registerExtension(filterExtension, testRootDisposable)
        }

        var actualVariants: List<AutoImportVariant>? = null
        val executeListener = object : KotlinAddImportActionInfo.ExecuteListener {
            override fun onExecute(variants: List<AutoImportVariant>) {
                actualVariants = actualVariants.orEmpty() + variants
            }
        }
        KotlinAddImportActionInfo.setExecuteListener(file, testRootDisposable, executeListener)

        val currentFileText = runReadAction { file.text }
        (StatisticsManager.getInstance() as StatisticsManagerImpl).enableStatistics(testRootDisposable)
        increaseUseCountOf(InTextDirectivesUtils.findListWithPrefixes(currentFileText, INCREASE_USE_COUNT_DIRECTIVE))

        val importFixes = fixture.availableIntentions
            .filter { it.familyName == "Import" }
            .ifEmpty { error("No import fix available") }
        timeoutRunBlocking(timeout = 1.minutes) {
            withContext(Dispatchers.EDT) {
                importFixes.forEach { importFix -> importFix.invoke(fixture.project, fixture.editor, fixture.file) }
            }
        }

        assertNotNull(actualVariants)

        val resultText = runReadAction { fixture.file.text }
        val expectedVariantNames = InTextDirectivesUtils.findListWithPrefixes(resultText, EXPECT_VARIANT_IN_ORDER_DIRECTIVE)
        val expectedAbsentVariantNames = InTextDirectivesUtils.findListWithPrefixes(resultText, EXPECT_VARIANT_NOT_PRESENT_DIRECTIVE)

        if (expectedVariantNames.isNotEmpty() || expectedAbsentVariantNames.isNotEmpty()) {
            val actualVariantNames = actualVariants.orEmpty().map { it.debugRepresentation }

            for (i in expectedVariantNames.indices) {
                assertTrue(
                    actualVariantNames[i].contains(expectedVariantNames[i]),
                    "mismatch at #$i: '${actualVariantNames[i]}' should start with '${expectedVariantNames[i]}'\nactual:\n${
                        actualVariantNames.joinToString("\n") { "// ${EXPECT_VARIANT_IN_ORDER_DIRECTIVE} \"$it\"" }
                    }",
                )
            }

            for (expectedAbsentVariant in expectedAbsentVariantNames) {
                assertTrue(actualVariantNames.none { it.contains(expectedAbsentVariant) }, "$expectedAbsentVariant should not be present")
            }
        }

        fixture.checkResultByFile("$fileName.after")
    }
}

private fun increaseUseCountOf(statisticsInfoValues: List<String>) {
    statisticsInfoValues.forEach { value ->
        StatisticsManager.getInstance().incUseCount(StatisticsInfo("", value))
    }
}

private const val EXPECT_VARIANT_IN_ORDER_DIRECTIVE: String = "EXPECT_VARIANT_IN_ORDER"
private const val EXPECT_VARIANT_NOT_PRESENT_DIRECTIVE: String = "EXPECT_VARIANT_NOT_PRESENT"
private const val INCREASE_USE_COUNT_DIRECTIVE: String = "INCREASE_USE_COUNT"
private const val ENABLE_CALL_EXTENSIONS_DIRECTIVE: String = "ENABLE_CALL_EXTENSIONS"

/**
 * This class mocks the [KotlinAutoImportCallableWeigher] in tests.
 * To illustrate the extension work, it gives more priority to functions with the specific annotation,
 * when they are called from the functions, annotated the same way.
 */
private class MockAutoImportCallableWeigher : KotlinAutoImportCallableWeigher {
    context(session: KaSession)
    override fun weigh(
        symbolToBeImported: KaCallableSymbol,
        unresolvedReferenceExpression: KtNameReferenceExpression
    ): Int {
        val symbolAnnotated = TEST_ANNOTATION_CLASS_ID in symbolToBeImported.annotations
        val receiverAnnotated =
            unresolvedReferenceExpression.parentOfType<KtFunction>()?.symbol?.annotations?.contains(TEST_ANNOTATION_CLASS_ID)
        return if (symbolAnnotated && receiverAnnotated == true) 1 else 0
    }

    companion object {
        private val TEST_ANNOTATION_CLASS_ID: ClassId = ClassId.fromString("my/test/MyAnnotation")
    }
}
