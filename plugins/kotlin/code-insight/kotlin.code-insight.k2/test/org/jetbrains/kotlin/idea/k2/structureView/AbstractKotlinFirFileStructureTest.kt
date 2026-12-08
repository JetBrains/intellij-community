// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.structureView

import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.completion.test.configureByFilesWithSuffixes
import org.jetbrains.kotlin.idea.k2.codeinsight.structureView.KotlinFirInheritedMembersNodeProvider
import org.jetbrains.kotlin.idea.structureView.KotlinFileStructureTester
import org.jetbrains.kotlin.idea.structureView.kotlinFileStructureFixture
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Runs the "File Structure" popup tests of [KotlinFileStructureTester] with [KotlinFirInheritedMembersNodeProvider].
 *
 * The test opens the test file and its `.Data` files. The `WITH_INHERITED` directive shows the inherited members.
 * The expected tree is in the `.k2.after` file, or in the `.after` file when the `.k2.after` file does not exist.
 */
abstract class AbstractKotlinFirFileStructureTest {
    private val fixtureDelegate = kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val fixture by fixtureDelegate
    private val fileStructure by kotlinFileStructureFixture(fixtureDelegate)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(File(it)) }, javaClass, testDataFilePath)
    }

    private fun doTest(dataFile: File) {
        val testDataDirectory = dataFile.parentFile
        val testName = dataFile.nameWithoutExtension
        val fileExtension = dataFile.name.substringAfter(".")
        fixture.testDataPath = testDataDirectory.path
        fixture.configureByFilesWithSuffixes(dataFile, testDataDirectory, ".Data")

        val withInherited = InTextDirectivesUtils.isDirectiveDefined(FileUtil.loadFile(dataFile, true), "WITH_INHERITED")
        runInEdtAndWait {
            val nodeProviderName = KotlinFirInheritedMembersNodeProvider().name
            PlatformTestUtil.waitForPromise(fileStructure.popupFixture.popup.setTreeActionState(nodeProviderName, withInherited))
            fixture.configureByFile(getFileName(testDataDirectory, testName, fileExtension))
            fileStructure.checkTree(File(testDataDirectory, getFileName(testDataDirectory, testName, "after")))
        }
    }

    private fun getFileName(testDataDirectory: File, testName: String, ext: String): String {
        val k2SpecificName = "$testName.k2.$ext"
        return if (File(testDataDirectory, k2SpecificName).exists()) k2SpecificName else "$testName.$ext"
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}