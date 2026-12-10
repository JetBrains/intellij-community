// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.indices.names

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.indexing.FileBasedIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.addModuleLibrary
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Checks that [KotlinBinaryRootToPackageIndex] returns the correct package sets contained in JAR files and KLIBs (packed and unpacked).
 *
 * Because the index contains data from JARs/KLIBs, we needed some simple test JARs/KLIBs to feed to the tests. The JARs/KLIBs in the test
 * data are created from the zipped JPS project `binary-root-to-package-index-test-data-origin-project.zip`, also found in the test data.
 *
 * Unpacked KLIBs should have a different directory name than their packed counterpart, as otherwise the packed and unpacked versions might
 * be put under the same key in the index. (The current index includes file extensions, so this won't happen, but the test shouldn't rely
 * on this behavior.)
 */
@TestApplication
class KotlinBinaryRootToPackageIndexTest {
    companion object {
        private val testDataDirectory: File = KotlinRoot.DIR.resolve("base/indices/tests/testData/kotlinBinaryRootToPackageIndex")
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, testDataDirectory.invariantSeparatorsPath)

    private val project get() = fixture.project

    private val fooBarJarPath = Path.of("jars", "fooBar.jar")
    private val fooBarKlibPath = Path.of("klibs", "fooBar.klib")
    private val fooBarUnpackedKlibPath = Path.of("klibsUnpacked", "fooBarUnpacked")

    private val fooBarExpectedPackages = setOf("foo.bar", "foo.bar.car")

    private val monthsJarPath = Path.of("jars", "months.jar")
    private val monthsKlibPath = Path.of("klibs", "months.klib")
    private val monthsUnpackedKlibPath = Path.of("klibsUnpacked", "monthsUnpacked")

    private val monthsExpectedPackages = setOf(
        "months.april",
        "months.may",
        "months.javune.ghostMonth",
        "months.june",
        "months.july",
    )

    private val months2JarPath = Path.of("jars", "months2.jar")
    private val months2KlibPath = Path.of("klibs", "months2.klib")
    private val months2UnpackedKlibPath = Path.of("klibsUnpacked", "months2Unpacked")

    private val months2ExpectedPackages = setOf(
        "months.january",
        "months.february",
        "months.march",
    )

    private val onlyJavaJarPath = Path.of("jars", "onlyJava.jar")

    private val onlyJavaExpectedPackages = emptySet<String>()

    private val allJarPaths = listOf(fooBarJarPath, monthsJarPath, months2JarPath, onlyJavaJarPath)
    private val allKlibPaths = listOf(fooBarKlibPath, monthsKlibPath, months2KlibPath)
    private val allUnpackedKlibPaths = listOf(fooBarUnpackedKlibPath, monthsUnpackedKlibPath, months2UnpackedKlibPath)

    @Test
    fun testFooBarJar(): Unit = timeoutRunBlocking {
        checkPackageNamesInJar(
            listOf(fooBarJarPath),
            fooBarExpectedPackages,
        )
    }

    @Test
    fun testFooBarJarWithUnrelatedJars(): Unit = timeoutRunBlocking {
        checkPackageNamesInJarWithUnrelatedLibraries(
            listOf(fooBarJarPath),
            fooBarExpectedPackages,
        )
    }

    @Test
    fun testFooBarKlib(): Unit = timeoutRunBlocking {
        checkPackageNamesInKlib(
            listOf(fooBarKlibPath),
            fooBarExpectedPackages,
        )
    }

    @Test
    fun testFooBarKlibWithUnrelatedKlibs(): Unit = timeoutRunBlocking {
        checkPackageNamesInKlibWithUnrelatedLibraries(
            listOf(fooBarKlibPath),
            fooBarExpectedPackages,
        )
    }

    @Test
    fun testFooBarUnpackedKlib(): Unit = timeoutRunBlocking {
        checkPackageNamesInUnpackedKlib(
            listOf(fooBarUnpackedKlibPath),
            fooBarExpectedPackages,
        )
    }

    @Test
    fun testFooBarUnpackedKlibWithUnrelatedUnpackedKlibs(): Unit = timeoutRunBlocking {
        checkPackageNamesInUnpackedKlibWithUnrelatedLibraries(
            listOf(fooBarUnpackedKlibPath),
            fooBarExpectedPackages,
        )
    }

    @Test
    fun testMonthsJar(): Unit = timeoutRunBlocking {
        checkPackageNamesInJar(
            listOf(monthsJarPath),
            monthsExpectedPackages,
        )
    }

    @Test
    fun testMonthsJarWithUnrelatedJars(): Unit = timeoutRunBlocking {
        checkPackageNamesInJarWithUnrelatedLibraries(
            listOf(monthsJarPath),
            monthsExpectedPackages,
        )
    }

    @Test
    fun testMonthsKlib(): Unit = timeoutRunBlocking {
        checkPackageNamesInKlib(
            listOf(monthsKlibPath),
            monthsExpectedPackages,
        )
    }

    @Test
    fun testMonthsKlibWithUnrelatedKlibs(): Unit = timeoutRunBlocking {
        checkPackageNamesInKlibWithUnrelatedLibraries(
            listOf(monthsKlibPath),
            monthsExpectedPackages,
        )
    }

    @Test
    fun testMonthsUnpackedKlib(): Unit = timeoutRunBlocking {
        checkPackageNamesInUnpackedKlib(
            listOf(monthsUnpackedKlibPath),
            monthsExpectedPackages,
        )
    }

    @Test
    fun testMonthsUnpackedKlibWithUnrelatedUnpackedKlibs(): Unit = timeoutRunBlocking {
        checkPackageNamesInUnpackedKlibWithUnrelatedLibraries(
            listOf(monthsUnpackedKlibPath),
            monthsExpectedPackages,
        )
    }

    @Test
    fun testMonths2Jar(): Unit = timeoutRunBlocking {
        checkPackageNamesInJar(
            listOf(months2JarPath),
            months2ExpectedPackages,
        )
    }

    @Test
    fun testMonths2JarWithUnrelatedJars(): Unit = timeoutRunBlocking {
        checkPackageNamesInJarWithUnrelatedLibraries(
            listOf(months2JarPath),
            months2ExpectedPackages,
        )
    }

    @Test
    fun testMonths2Klib(): Unit = timeoutRunBlocking {
        checkPackageNamesInKlib(
            listOf(months2KlibPath),
            months2ExpectedPackages,
        )
    }

    @Test
    fun testMonths2KlibWithUnrelatedKlibs(): Unit = timeoutRunBlocking {
        checkPackageNamesInKlibWithUnrelatedLibraries(
            listOf(months2KlibPath),
            months2ExpectedPackages,
        )
    }

    @Test
    fun testMonths2UnpackedKlib(): Unit = timeoutRunBlocking {
        checkPackageNamesInUnpackedKlib(
            listOf(months2UnpackedKlibPath),
            months2ExpectedPackages,
        )
    }

    @Test
    fun testMonths2UnpackedKlibWithUnrelatedUnpackedKlibs(): Unit = timeoutRunBlocking {
        checkPackageNamesInUnpackedKlibWithUnrelatedLibraries(
            listOf(months2UnpackedKlibPath),
            months2ExpectedPackages,
        )
    }

    @Test
    fun testOnlyJavaJar(): Unit = timeoutRunBlocking {
        checkPackageNamesInJar(
            listOf(onlyJavaJarPath),
            onlyJavaExpectedPackages,
        )
    }

    @Test
    fun testOnlyJavaJarWithUnrelatedJars(): Unit = timeoutRunBlocking {
        checkPackageNamesInJarWithUnrelatedLibraries(
            listOf(onlyJavaJarPath),
            onlyJavaExpectedPackages,
        )
    }

    @Test
    fun testAllJars(): Unit = timeoutRunBlocking {
        checkPackageNamesInJar(
            allJarPaths,
            buildSet {
                addAll(fooBarExpectedPackages)
                addAll(monthsExpectedPackages)
                addAll(months2ExpectedPackages)
                addAll(onlyJavaExpectedPackages)
            },
        )
    }

    @Test
    fun testAllKlibs(): Unit = timeoutRunBlocking {
        checkPackageNamesInKlib(
            allKlibPaths,
            buildSet {
                addAll(fooBarExpectedPackages)
                addAll(monthsExpectedPackages)
                addAll(months2ExpectedPackages)
            },
        )
    }

    @Test
    fun testAllUnpackedKlibs(): Unit = timeoutRunBlocking {
        checkPackageNamesInUnpackedKlib(
            allUnpackedKlibPaths,
            buildSet {
                addAll(fooBarExpectedPackages)
                addAll(monthsExpectedPackages)
                addAll(months2ExpectedPackages)
            }
        )
    }

    /**
     * If JARs share the same file name, their package names will be indexed under the same key.
     */
    @Test
    fun testDuplicateJarNames(): Unit = timeoutRunBlocking {
        val module = fixture.module

        module.addLibraryFromPath(Path.of("duplicateJarNames", "months", "months.jar"))
        module.addLibraryFromPath(Path.of("duplicateJarNames", "months2", "months.jar"))

        val expectedValues = setOf(
            "months.april",
            "months.may",
            "months.javune.ghostMonth",
            "months.june",
            "months.july",
            "months.january",
            "months.february",
            "months.march",
        )

        val values = accessIndex("months.jar")

        assertEquals(expectedValues, values)
    }

    private suspend fun checkPackageNamesInJar(targetLibraryPaths: List<Path>, expectedValues: Set<String>) {
        checkPackageNamesInLibrary(targetLibraryPaths, emptyList(), expectedValues)
    }

    private suspend fun checkPackageNamesInJarWithUnrelatedLibraries(targetLibraryPaths: List<Path>, expectedValues: Set<String>) {
        checkPackageNamesInLibrary(targetLibraryPaths, allJarPaths - targetLibraryPaths, expectedValues)
    }

    private suspend fun checkPackageNamesInKlib(targetLibraryPaths: List<Path>, expectedValues: Set<String>) {
        // Metadata in KLIBs contains parent packages, even if they don't contain any Kotlin code, so we have to allow false positives.
        checkPackageNamesInLibrary(targetLibraryPaths, emptyList(), expectedValues, allowFalsePositives = true)
    }

    private suspend fun checkPackageNamesInKlibWithUnrelatedLibraries(targetLibraryPaths: List<Path>, expectedValues: Set<String>) {
        checkPackageNamesInLibrary(targetLibraryPaths, allKlibPaths - targetLibraryPaths, expectedValues, allowFalsePositives = true)
    }

    private suspend fun checkPackageNamesInUnpackedKlib(targetLibraryPaths: List<Path>, expectedValues: Set<String>) {
        checkPackageNamesInLibrary(targetLibraryPaths, emptyList(), expectedValues, allowFalsePositives = true)
    }

    private suspend fun checkPackageNamesInUnpackedKlibWithUnrelatedLibraries(targetLibraryPaths: List<Path>, expectedValues: Set<String>) {
        checkPackageNamesInLibrary(
            targetLibraryPaths,
            allUnpackedKlibPaths - targetLibraryPaths,
            expectedValues,
            allowFalsePositives = true,
        )
    }

    private suspend fun checkPackageNamesInLibrary(
        targetLibraryPaths: List<Path>,
        unrelatedLibraryPaths: List<Path>,
        expectedValues: Set<String>,
        allowFalsePositives: Boolean = false,
    ) {
        val module = fixture.module

        val targetLibraryFiles = targetLibraryPaths.map { resolveLibraryFile(it) }
        val unrelatedLibraryFiles = unrelatedLibraryPaths.map { resolveLibraryFile(it) }

        targetLibraryFiles.forEach { module.addLibraryWithFileName(it) }
        unrelatedLibraryFiles.forEach { module.addLibraryWithFileName(it) }

        // Ensure that the index supports all target libraries.
        targetLibraryFiles.forEach { file ->
            val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)!!
            assertTrue(
                virtualFile.isSupportedByBinaryRootToPackageIndex,
                "The target library file '${file.name}' must be a supported library file.",
            )
        }

        val values = buildSet {
            targetLibraryPaths.forEach { libraryPath ->
                addAll(accessIndex(libraryPath.name))
            }
        }

        if (allowFalsePositives) {
            assertTrue(values.containsAll(expectedValues), "$values")
        } else {
            assertEquals(expectedValues, values)
        }
    }

    private fun resolveLibraryFile(libraryPath: Path): File {
        val libraryFile = testDataDirectory.resolve(libraryPath.toString())

        require(libraryFile.exists()) { "The library file '${libraryPath.name}' does not exist." }
        return libraryFile
    }

    private suspend fun Module.addLibraryWithFileName(libraryFile: File) {
        withContext(Dispatchers.EDT) {
            addModuleLibrary(libraryFile, libraryFile.nameWithoutExtension)
        }
    }

    private suspend fun Module.addLibraryFromPath(path: Path) {
        addLibraryWithFileName(resolveLibraryFile(path))
    }

    private suspend fun accessIndex(rootName: String): Set<String> = readAction {
        FileBasedIndex.getInstance().getValues(KotlinBinaryRootToPackageIndex.NAME, rootName, GlobalSearchScope.allScope(project)).toSet()
    }
}
