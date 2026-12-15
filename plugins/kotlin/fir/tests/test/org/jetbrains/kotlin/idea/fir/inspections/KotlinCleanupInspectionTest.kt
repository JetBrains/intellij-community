// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.inspections

import com.intellij.analysis.AnalysisScope
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ex.GlobalInspectionContextBase
import com.intellij.openapi.application.EDT
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeInsight.inspections.ImplicitInlineValueClassMigrationInspection
import org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinCleanupInspection
import org.jetbrains.kotlin.idea.codeInsight.inspections.SortModifiersInspection
import org.jetbrains.kotlin.idea.codeInsight.inspections.diagnosticBased.RedundantModalityModifierInspection
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomLanguageAndApiVersion
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestRoot("idea/tests")
@TestMetadata("testData/inspections/cleanup")
@TestApplication
class KotlinCleanupInspectionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    private suspend fun doTest(dir: String, result: String, vararg files: String) {
        myFixture.enableInspections(KotlinCleanupInspection::class.java)
        myFixture.enableInspections(SortModifiersInspection::class.java)
        myFixture.enableInspections(RedundantModalityModifierInspection::class.java)
        myFixture.configureByFiles(*files.map { "$dir/$it" }.toTypedArray())

        withContext(Dispatchers.EDT) {
            val project = myFixture.project
            val managerEx = InspectionManager.getInstance(project)
            val globalContext = managerEx.createNewGlobalContext() as GlobalInspectionContextBase
            val analysisScope = AnalysisScope(myFixture.file)
            val profile = InspectionProjectProfileManager.getInstance(project).currentProfile
            globalContext.codeCleanup(analysisScope, profile, "Cleanup", null, true)
        }

        myFixture.checkResultByFile("$dir/$result")
    }

    @Test
    fun testBasic(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest("basic", "basic.kt.after.k2", "basic.kt", "JavaAnn.java", "deprecatedSymbols.kt")
    }

    @Test
    fun testExpressionWithMultipleDeprecatedCalls(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            "expressionWithMultipleDeprecatedCalls",
            "expressionWithMultipleDeprecatedCalls.kt.after",
            "expressionWithMultipleDeprecatedCalls.kt"
        )
    }

    @Test
    fun testFileWithAnnotationToSuppressDeprecation(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
            "fileWithAnnotationToSuppressDeprecation",
            "fileWithAnnotationToSuppressDeprecation.kt.after",
            "fileWithAnnotationToSuppressDeprecation.kt",
            "deprecatedSymbols.kt"
        )
    }

    @Test
    fun testRedundantJvmInline(): Unit =
        withCustomLanguageAndApiVersion(myFixture.project, myFixture.module, LanguageVersion.KOTLIN_2_5, apiVersion = null) {
            timeoutRunBlocking(timeout = 1.minutes) {
                doTest("redundantJvmInline", "redundantJvmInline.kt.after", "redundantJvmInline.kt")
            }
        }

    @Test
    fun testValueClassWithoutJvmInline(): Unit =
        withCustomLanguageAndApiVersion(myFixture.project, myFixture.module, LanguageVersion.KOTLIN_2_4, apiVersion = null) {
            timeoutRunBlocking(timeout = 1.minutes) {
                doTest("valueClassWithoutJvmInline", "valueClassWithoutJvmInline.kt.after", "valueClassWithoutJvmInline.kt")
            }
        }

    @Test
    fun testImplicitInlineValueClass(): Unit =
        withCustomLanguageAndApiVersion(myFixture.project, myFixture.module, LanguageVersion.KOTLIN_2_5, apiVersion = null) {
            myFixture.enableInspections(ImplicitInlineValueClassMigrationInspection::class.java)
            timeoutRunBlocking(timeout = 1.minutes) {
                doTest("implicitInlineValueClass", "implicitInlineValueClass.kt.after", "implicitInlineValueClass.kt")
            }
        }

    @Test
    fun testImplicitInlineValueClassReplaceJvmInline(): Unit =
        withCustomLanguageAndApiVersion(myFixture.project, myFixture.module, LanguageVersion.KOTLIN_2_5, apiVersion = null) {
            myFixture.enableInspections(ImplicitInlineValueClassMigrationInspection().apply { replaceJvmInline = true })
            timeoutRunBlocking(timeout = 1.minutes) {
                doTest(
                    "implicitInlineValueClassReplaceJvmInline",
                    "implicitInlineValueClassReplaceJvmInline.kt.after",
                    "implicitInlineValueClassReplaceJvmInline.kt",
                )
            }
        }

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
