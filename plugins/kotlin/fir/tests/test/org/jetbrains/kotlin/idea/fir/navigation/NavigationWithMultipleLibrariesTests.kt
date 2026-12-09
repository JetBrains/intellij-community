// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.impl.libraries.ProjectLibraryTable
import com.intellij.openapi.roots.libraries.Library
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.addDependency
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.navigation.NavigationChecker
import org.jetbrains.kotlin.idea.test.navigation.doNavigationToSourceOrDecompiledTest
import org.jetbrains.kotlin.idea.test.navigation.findSourceFile
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.test.util.jarRoot
import org.jetbrains.kotlin.test.util.projectLibrary
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

@TestApplication
class NavigationWithMultipleCustomLibrariesTest {
    private val testDataDirectory = IDEA_TEST_DATA_DIR.resolve("decompiler/navigationMultipleLibs")
    // The test creates project libraries and modules with fixed names, so each test gets a new project.
    private val projectFixture = kotlinMultiModuleTestProjectFixture()
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, testDataDirectory.slashedPath)

    @Test
    fun testNavigationToDecompiled(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        doNavigationToSourceOrDecompiledTest(fixture, testDataDirectory, false, "expected.decompiled", ::createProjectLib)
    }

    @Test
    fun testNavigationToLibrarySources(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        doNavigationToSourceOrDecompiledTest(fixture, testDataDirectory, true, "expected.sources", ::createProjectLib)
    }

    private suspend fun createProjectLib(libraryName: String, withSources: Boolean): Library {
        val sources = listOf(File(testDataDirectory, "libSrc"))
        val libraryJar = KotlinCompilerStandalone(sources, jarWithSources = true).compile()

        val jarRoot = libraryJar.jarRoot
        return withContext(Dispatchers.EDT) {
            fixture.project.projectLibrary(libraryName, jarRoot, jarRoot.findChild("src").takeIf { withSources })
        }
    }
}

@TestApplication
class NavigationWithMultipleRuntimesTest {
    private val testDataDirectory: File = IDEA_TEST_DATA_DIR.resolve("decompiler/navigationMultipleRuntimes")
    // The test creates project libraries and modules with fixed names, so each test gets a new project.
    private val projectFixture = kotlinMultiModuleTestProjectFixture()
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, testDataDirectory.slashedPath)

    @Test
    fun testNavigationToDecompiled(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        doNavigationToSourceOrDecompiledTest(fixture, testDataDirectory, false, "expected.decompiled", ::createProjectLib)
    }

    @Test
    fun testNavigationToLibrarySources(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        doNavigationToSourceOrDecompiledTest(fixture, testDataDirectory, true, "expected.sources", ::createProjectLib)
    }

    private suspend fun createProjectLib(libraryName: String, withSources: Boolean): Library {
        val libraryJar = TestKotlinArtifacts.kotlinStdlib.toFile().copyTo(File(createTempDirectory(), "$libraryName.jar"))
        val jarUrl = libraryJar.jarRoot
        val sourceRoots = if (withSources) {
            val sourcesJar = TestKotlinArtifacts.kotlinStdlibSources.toFile().copyTo(File(createTempDirectory(), "$libraryName-sources.jar"))
            val commonSourcesJar =
                TestKotlinArtifacts.kotlinStdlibCommonSources.toFile().copyTo(File(createTempDirectory(), "$libraryName-sources.jar"))
            listOf(sourcesJar.jarRoot, commonSourcesJar.jarRoot)
        }
        else {
            emptyList()
        }
        return edtWriteAction {
            val library = ProjectLibraryTable.getInstance(fixture.project).createLibrary(libraryName)
            val modifiableModel = library.modifiableModel
            modifiableModel.addRoot(jarUrl, OrderRootType.CLASSES)
            for (sourceRoot in sourceRoots) {
                modifiableModel.addRoot(sourceRoot, OrderRootType.SOURCES)
            }
            modifiableModel.commit()
            library
        }
    }

    private fun createTempDirectory(): File = fixture.createTempVirtualDir().toNioPath().toFile()
}

@TestApplication
class NavigationToSingleJarInMultipleLibrariesTest {
    private val testDataDirectory = IDEA_TEST_DATA_DIR.resolve("multiModuleReferenceResolve/sameJarInDifferentLibraries")
    // The test creates project libraries and modules with fixed names, so each test gets a new project.
    private val projectFixture = kotlinMultiModuleTestProjectFixture()
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, testDataDirectory.slashedPath)

    @Test
    fun testNavigatingToLibrarySharingSameJarOnlyOneHasSourcesAttached(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        if (true) {
            // TODO KTIJ-38206 poor man's skip
            println("Skipped testNavigatingToLibrarySharingSameJarOnlyOneHasSourcesAttached")
            return@timeoutRunBlocking
        }
        val srcPath = testDataDirectory.resolve("src").absolutePath
        val moduleA = fixture.createModuleFromTestData(srcPath, "m1")
        val moduleB = fixture.createModuleFromTestData(srcPath, "m2")
        val moduleC = fixture.createModuleFromTestData(srcPath, "m3")

        val libSrc = File(testDataDirectory, "libSrc")
        val sharedJar = KotlinCompilerStandalone(listOf(libSrc), jarWithSources = true).compile()

        val jarRoot = sharedJar.jarRoot
        val project = fixture.project
        moduleA.addDependency(withContext(Dispatchers.EDT) { project.projectLibrary("libA", jarRoot) })
        moduleB.addDependency(withContext(Dispatchers.EDT) { project.projectLibrary("libB", jarRoot, jarRoot.findChild("src")) })
        moduleC.addDependency(withContext(Dispatchers.EDT) { project.projectLibrary("libC", jarRoot) })

        val expectedFile = File(testDataDirectory, "expected.sources")
        for (module in listOf(moduleA, moduleB, moduleC)) {
            val sourceFile = findSourceFile(module)
            readActionBlocking { NavigationChecker.checkAnnotatedCode(sourceFile, expectedFile) }
        }
    }
}
