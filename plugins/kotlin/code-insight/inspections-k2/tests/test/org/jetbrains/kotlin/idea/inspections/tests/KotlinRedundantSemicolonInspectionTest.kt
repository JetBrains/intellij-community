// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.openapi.application.PathManager
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.junit5.AnalysisHostTest
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.inspections.KotlinHostFixtures
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.nio.file.Path

@AnalysisHostTest
@Execution(ExecutionMode.SAME_THREAD)
@TestRoot("code-insight/inspections-k2/tests")
@TestDataPath("\$PROJECT_ROOT/community/plugins/kotlin/code-insight/inspections-k2/tests")
@TestMetadata("testData/inspectionsLocal/redundantSemicolon")
class KotlinRedundantSemicolonInspectionTest {
    companion object {
        private val project = KotlinHostFixtures.current().projectFixture()
    }

    private val inspection by KotlinHostFixtures.current().inspectionFixture(project)

    @Test
    @TestMetadata("beforeAnnotationAndLambda.kt")
    fun testBeforeAnnotationAndLambda() {
        checkWarnings("beforeAnnotationAndLambda.kt")
    }

    @Test
    @TestMetadata("beforeCommentAndLambda.kt")
    fun testBeforeCommentAndLambda() {
        checkWarnings("beforeCommentAndLambda.kt")
    }

    @Test
    @TestMetadata("beforeKDocAndLambda.kt")
    fun testBeforeKDocAndLambda() {
        checkWarnings("beforeKDocAndLambda.kt")
    }

    @Test
    @TestMetadata("betweenNullableTypeAndNotOperator.kt")
    fun testBetweenNullableTypeAndNotOperator() {
        checkWarnings("betweenNullableTypeAndNotOperator.kt")
    }

    @Test
    @TestMetadata("betweenSoftKeywordAndDeclaration.kt")
    fun testBetweenSoftKeywordAndDeclaration() {
        checkWarnings("betweenSoftKeywordAndDeclaration.kt")
    }

    @Test
    @TestMetadata("betweenSoftModifierKeywordAndDeclaration.kt")
    fun testBetweenSoftModifierKeywordAndDeclaration() {
        checkWarnings("betweenSoftModifierKeywordAndDeclaration.kt")
    }

    @Test
    @TestMetadata("betweenSoftModifierKeywordAndDeclaration2.kt")
    fun testBetweenSoftModifierKeywordAndDeclaration2() {
        checkWarnings("betweenSoftModifierKeywordAndDeclaration2.kt")
    }

    @Test
    @TestMetadata("betweenSoftModifierKeywordAndDeclaration3.kt")
    fun testBetweenSoftModifierKeywordAndDeclaration3() {
        checkWarnings("betweenSoftModifierKeywordAndDeclaration3.kt")
    }

    @Test
    @TestMetadata("betweenTypeAndNotOperator.kt")
    fun testBetweenTypeAndNotOperator() {
        checkWarnings("betweenTypeAndNotOperator.kt")
    }

    @Test
    @TestMetadata("companionBeforeFun.kt")
    fun testCompanionBeforeFun() {
        checkWarnings("companionBeforeFun.kt")
    }

    @Test
    @TestMetadata("companionBeforeInit.kt")
    fun testCompanionBeforeInit() {
        checkWarnings("companionBeforeInit.kt")
    }

    @Test
    @TestMetadata("companionBeforePrivateFun.kt")
    fun testCompanionBeforePrivateFun() {
        checkWarnings("companionBeforePrivateFun.kt")
    }

    @Test
    @TestMetadata("companionBeforeVal.kt")
    fun testCompanionBeforeVal() {
        checkWarnings("companionBeforeVal.kt")
    }

    @Test
    @TestMetadata("companionInLast.kt")
    fun testCompanionInLast() {
        checkWarnings("companionInLast.kt")
    }

    @Test
    @TestMetadata("companionWithBody.kt")
    fun testCompanionWithBody() {
        checkWarnings("companionWithBody.kt")
    }

    @Test
    @TestMetadata("companionWithName.kt")
    fun testCompanionWithName() {
        checkWarnings("companionWithName.kt")
    }

    @Test
    @TestMetadata("escapedStringInjection.kt")
    fun testEscapedStringInjection() {
        checkWarnings("escapedStringInjection.kt")
    }

    @Test
    @TestMetadata("ifElse.kt")
    fun testIfElse() {
        checkWarnings("ifElse.kt")
    }

    @Test
    @TestMetadata("injection.kt")
    fun testInjection() {
        checkWarnings("injection.kt")
    }

    @Test
    @TestMetadata("localClass.kt")
    fun testLocalClass() {
        checkWarnings("localClass.kt")
    }

    @Test
    @TestMetadata("localClass2.kt")
    fun testLocalClass2() {
        checkWarnings("localClass2.kt")
    }

    @Test
    @TestMetadata("localClass3.kt")
    fun testLocalClass3() {
        checkWarnings("localClass3.kt")
    }

    @Test
    @TestMetadata("localClass4.kt")
    fun testLocalClass4() {
        checkWarnings("localClass4.kt")
    }

    @Test
    @TestMetadata("localClass5.kt")
    fun testLocalClass5() {
        checkWarnings("localClass5.kt")
    }

    @Test
    @TestMetadata("startOfLine.kt")
    fun testStartOfLine() {
        checkWarnings("startOfLine.kt")
    }

    @Test
    @TestMetadata("startOfLine2.kt")
    fun testStartOfLine2() {
        checkWarnings("startOfLine2.kt")
    }

    @Test
    @TestMetadata("startOfLineBeforeFunctionReference.kt")
    fun testStartOfLineBeforeFunctionReference() {
        checkWarnings("startOfLineBeforeFunctionReference.kt")
    }

    @Test
    @TestMetadata("startOfLineBeforeLambda.kt")
    fun testStartOfLineBeforeLambda() {
        checkWarnings("startOfLineBeforeLambda.kt")
    }

    private fun checkWarnings(fileName: String) {
        val path = "plugins/kotlin/code-insight/inspections-k2/tests/testData/inspectionsLocal/redundantSemicolon"
        val directory = if (BazelTestUtil.isUnderBazelTest) {
            BazelTestUtil.findRunfilesDirectoryUnderCommunityOrUltimate(path)
        } else {
            Path.of(PathManager.getCommunityHomePath(), path)
        }
        inspection.checkWarnings(directory.resolve(fileName).toFile())
    }
}
