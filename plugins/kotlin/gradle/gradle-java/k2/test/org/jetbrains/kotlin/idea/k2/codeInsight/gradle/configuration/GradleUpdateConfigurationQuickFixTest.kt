// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.configuration

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.gradleImportingCodeInsightFixture
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.io.File


@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
@TestRoot("idea/tests/testData/")
@TestDataPath("/")
@TestMetadata("../../../idea/tests/testData/gradle/languageFeature/")
class GradleUpdateConfigurationQuickFixTest(gradleVersion: String) {
    private val importingFixture = gradleImportingFixture(gradleVersion)
    private val importing by importingFixture
    private val codeInsightTestFixture by importingFixture.gradleImportingCodeInsightFixture()

    private fun getTestDataDirectory(): File {
        return IDEA_TEST_DATA_DIR.resolve("gradle/languageFeature").resolve(importing.getTestName(true).substringBefore('_'))
    }

    @Test
    @TargetVersions("7.6.3 <=> 8.14.4")
    fun testUpdateExistingLanguageVersion() {
        doTest("Increase language version to 2.2")
    }

    @Test
    @TargetVersions("7.6.3 <=> 8.14.4")
    fun testUpdateExistingLanguageVersionKts() {
        doTest("Increase language version to 2.2")
    }

    @Test
    @TargetVersions("7.6.3 <=> 8.14.4")
    fun testUpdateExistingLanguageVersionKMP() {
        doKMPTest("Increase language version to 2.2")
    }

    // Duplicated setting of languageVersion in the after file is expected and should be fixed in KTIJ-37967
    @Test
    @TargetVersions("7.6.3 <=> 8.14.4")
    fun testUpdateExistingLanguageVersionKMPKts() {
        doKMPTest("Increase language version to 2.2")
    }

    @Test
    @TargetVersions("7.6.3 <=> 8.14.4")
    fun testUpdateExistingLanguageVersionInTasksDslKts() {
        doTest("Increase language version to 2.2")
    }

    @Test
    @TargetVersions("7.6.3 <=> 8.14.4")
    fun testUpdateExistingLanguageVersionInTasksDslWithImportKts() {
        doTest("Increase language version to 2.2")
    }

    @Test
    @TargetVersions("7.6.3 <=> 8.14.4")
    fun testUpdateExistingLanguageVersionInTasksDslWithSeveralImportsKts() {
        doTest("Increase language version to 2.2")
    }

    private fun doKMPTest(intentionName: String) = doTest(intentionName, "src/jvmMain/kotlin/src.kt")

    private fun doTest(intentionName: String, srcFilePath: String = "src/main/kotlin/src.kt") {
        val gradleKtsFile = File(getTestDataDirectory(), "build.gradle.kts")
        val buildGradleVFile = if (gradleKtsFile.exists()) {
            importing.createProjectSubFile("build.gradle.kts", gradleKtsFile.readText())
        } else {
            importing.createProjectSubFile("build.gradle", File(getTestDataDirectory(), "build.gradle").readText())
        }
        val sourceVFile = importing.createProjectSubFile(srcFilePath, File(getTestDataDirectory(), "src.kt").readText())
        importing.importProject()
        runInEdtAndWait { codeInsightTestFixture.configureFromExistingVirtualFile(sourceVFile) }
        val intention = codeInsightTestFixture.findSingleIntention(intentionName)
        runInEdtAndWait {
            codeInsightTestFixture.launchAction(intention)
            FileDocumentManager.getInstance().saveAllDocuments()
            checkResult(buildGradleVFile)
        }
    }

    private fun checkResult(file: VirtualFile) {
        val expectedPath = File(getTestDataDirectory(), file.name + ".after")
        val expectedContent = StringUtil.convertLineSeparators(expectedPath.readText())
        val actualContent = StringUtil.convertLineSeparators(LoadTextUtil.loadText(file).toString())
        if (actualContent != expectedContent) {
            throw FileComparisonFailedError("${file.name} doesn't match", expectedContent, actualContent, expectedPath.path)
        }
    }
}