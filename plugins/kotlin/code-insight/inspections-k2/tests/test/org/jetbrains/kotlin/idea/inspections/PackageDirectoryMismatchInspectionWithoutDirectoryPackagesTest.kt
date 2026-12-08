// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.roots.PackageIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeInsight.inspections.PackageDirectoryMismatchInspection
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinSingleFileSourceRootProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Checks [PackageDirectoryMismatchInspection] for a file whose directory has no package.
 * This is the case under a source root whose `packageMatchesDirectory` is `false` (`// NO_DIRECTORY_PACKAGES`),
 * and for a single-file source root (`// SINGLE_FILE_SOURCE_ROOT`). The inspection must not report a mismatch there.
 */
@TestApplication
@TestRoot("code-insight/inspections-k2/tests")
@TestMetadata("testData/inspections/packageDirectoryMismatchWithoutDirectoryPackages")
class PackageDirectoryMismatchInspectionWithoutDirectoryPackagesTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testNonEmptyPackage(): Unit = doTest("NonEmptyPackage.kt")

    @Test
    fun testNonEmptyPackageWithImplicitPackagePrefix(): Unit = doTest("NonEmptyPackageWithImplicitPackagePrefix.kt", reportImplicitPackagePrefix = true)

    @Test
    fun testEmptyPackage(): Unit = doTest("EmptyPackage.kt")

    @Test
    fun testSingleFileSourceRoot(): Unit = doTest("SingleFileSourceRoot.kt")

    @AfterEach
    fun invalidateK2Caches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    private fun doTest(fileName: String, reportImplicitPackagePrefix: Boolean = false) {
        val inspection = PackageDirectoryMismatchInspection()
        inspection.reportImplicitPackagePrefix = reportImplicitPackagePrefix
        fixture.enableInspections(inspection)
        val dataFile = File(fixture.testDataPath, fileName)
        val file = addTestFile(dataFile, dataFile.readText())
        assertNull(
            runReadAction { PackageIndex.getInstance(fixture.project).getPackageNameByDirectory(file.parent) },
            "The directory of $file has a package, so the project descriptor does not give the expected layout",
        )
        fixture.configureFromExistingVirtualFile(file)
        fixture.checkHighlighting(true, false, true)
    }

    /** Puts [text] into the single-file source root of the descriptor, or into `a/b/Foo.kt` under the light source root. */
    private fun addTestFile(dataFile: File, text: String): VirtualFile =
        if (kotlinProjectDescriptorFromFileDirective(dataFile, KotlinLightProjectDescriptor.INSTANCE) === KotlinSingleFileSourceRootProjectDescriptor) {
            KotlinSingleFileSourceRootProjectDescriptor.sourceRootFile(fixture.module).also { fixture.saveText(it, text) }
        }
        else {
            fixture.addFileToProject("a/b/Foo.kt", text).virtualFile
        }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
