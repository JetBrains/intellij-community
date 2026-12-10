// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.names

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.idea.base.analysisApiPlatform.KotlinModulePackageNamesProvider
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.addModuleLibrary
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.time.Duration.Companion.minutes

/**
 * Most of the crucial functionality of [IdeKotlinModulePackageNamesProvider][org.jetbrains.kotlin.idea.base.analysisApiPlatform.IdeKotlinModulePackageNamesProvider]
 * is tested by [KotlinBinaryRootToPackageIndexTest][org.jetbrains.kotlin.idea.base.indices.names.KotlinBinaryRootToPackageIndexTest]. We
 * don't want to duplicate these tests here, so we only test functionality which isn't covered by the index.
 *
 * The test is located in the FIR module instead of the base module. It's better to run the tests with the K2 plugin because the test uses
 * `KaModule` project structure, which has a better implementation in K2.
 *
 * @see org.jetbrains.kotlin.idea.base.indices.names.KotlinBinaryRootToPackageIndexTest
 */
@TestApplication
class IdeKotlinModulePackageNamesProviderTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    private val project get() = fixture.project

    private fun getTestDataDirectory(): File =
        KotlinRoot.DIR.resolve("base/fir/analysis-api-platform/testData/kotlinModulePackageNames")

    private val fooBarClassFilesPath = Path.of("classFiles", "fooBar")

    /**
     * This test data contains the same classes as [fooBarClassFilesPath], but the directory structure doesn't correspond to the package
     * structure.
     */
    private val fooBarMismatchedClassFilesPath = Path.of("classFiles", "fooBarMismatched")

    private val fooBarExpectedPackages = setOf("foo.bar", "foo.bar.car")

    private val monthsClassFilesPath = Path.of("classFiles", "months")

    private val monthsExpectedPackages = setOf(
        "months.april",
        "months.may",
        "months.javune.ghostMonth",
        "months.june",
        "months.july",
    )

    private val months2ClassFilesPath = Path.of("classFiles", "months2")

    private val months2ExpectedPackages = setOf(
        "months.january",
        "months.february",
        "months.march",
    )

    private val onlyJavaClassFilesPath = Path.of("classFiles", "onlyJava")

    private val onlyJavaExpectedPackages = emptySet<String>()

    private val allClassFilesPaths = listOf(
      fooBarClassFilesPath,
      fooBarMismatchedClassFilesPath,
      monthsClassFilesPath,
      months2ClassFilesPath,
      onlyJavaClassFilesPath,
    )

    @Test
    fun testFooBarClassFiles(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        checkPackageNamesInDirectory(
            listOf(fooBarClassFilesPath),
            fooBarExpectedPackages,
        )
    }

    @Test
    fun testFooBarFlatClassFiles(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        checkPackageNamesInDirectory(
            listOf(fooBarMismatchedClassFilesPath),
            fooBarExpectedPackages,
        )
    }

    @Test
    fun testMonthsClassFiles(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        checkPackageNamesInDirectory(
            listOf(monthsClassFilesPath),
            monthsExpectedPackages,
        )
    }

    @Test
    fun testMonths2ClassFiles(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        checkPackageNamesInDirectory(
            listOf(months2ClassFilesPath),
            months2ExpectedPackages,
        )
    }

    @Test
    fun testOnlyJavaClassFiles(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        checkPackageNamesInDirectory(
            listOf(onlyJavaClassFilesPath),
            onlyJavaExpectedPackages,
        )
    }

    @Test
    fun testAllClassFiles(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        checkPackageNamesInDirectory(
            allClassFilesPaths,
            buildSet {
                addAll(fooBarExpectedPackages)
                addAll(monthsExpectedPackages)
                addAll(months2ExpectedPackages)
                addAll(onlyJavaExpectedPackages)
            },
        )
    }

    private suspend fun checkPackageNamesInDirectory(
      targetDirectories: List<Path>,
      expectedValues: Set<String>,
    ) {
        val libraryModules = setupLibraryModules(targetDirectories)

        val packageNamesProvider = KotlinModulePackageNamesProvider.getInstance(project)
        val values = readAction {
            buildSet {
                libraryModules.forEach { libraryModule ->
                    val packageSet = packageNamesProvider.computePackageNames(libraryModule)
                    assertNotNull(packageSet, "The package set must be computable.")
                    addAll(packageSet!!)
                }
            }
        }

        assertEquals(expectedValues, values)
    }

    private suspend fun setupLibraryModules(targetDirectories: List<Path>): List<KaLibraryModule> {
        val openapiModule = fixture.module

        val targetBinaryRoots = targetDirectories.map { resolveBinaryRoot(it) }
        withContext(Dispatchers.EDT) {
            targetBinaryRoots.forEach { openapiModule.addModuleLibrary(it, name = it.nameWithoutExtension) }
        }

        val targetLibraryNames = targetBinaryRoots.mapTo(mutableSetOf()) { it.nameWithoutExtension }

        val libraryModules = readAction {
            val sourceModule = openapiModule.toKaSourceModuleForProduction()
                ?: error("Cannot find source module for openapi module.")

            sourceModule
                .directRegularDependencies
                .filterIsInstance<KaLibraryModule>()
                .filter { it.libraryName in targetLibraryNames }
        }

        assertEquals(targetBinaryRoots.size, libraryModules.size, "There is a mismatch between binary roots and library modules.")
        return libraryModules
    }

    private fun resolveBinaryRoot(path: Path): File {
        val binaryRootFile = getTestDataDirectory().resolve(path.toString())

        require(binaryRootFile.exists()) { "The binary root '${path.name}' does not exist." }
        return binaryRootFile
    }
}
