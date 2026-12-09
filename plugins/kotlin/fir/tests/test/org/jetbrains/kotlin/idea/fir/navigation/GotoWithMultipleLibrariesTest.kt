// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.ide.util.gotoByName.GotoSymbolModel2
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.navigation.GotoCheck
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinCompilerStandalone
import org.jetbrains.kotlin.idea.test.addDependency
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.test.util.jarRoot
import org.jetbrains.kotlin.test.util.projectLibrary
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

@TestApplication
class GotoWithMultipleLibrariesTest {
    // The tests create the project libraries `libA` and `libB`, so each test gets a new project.
    private val projectFixture = kotlinMultiModuleTestProjectFixture()
    private val fixture by kotlinMultiModuleTestFixture(
        projectFixture,
        IDEA_TEST_DATA_DIR.resolve("multiModuleReferenceResolve/sameJarInDifferentLibraries").slashedPath,
    )

    @Test
    fun testOneHasSourceAndOneDoesNot(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestSameJarSharedByLibrariesWithAndWithoutSourceAttached(withSource = 1, noSource = 1)
    }

    @Test
    fun testOneHasSourceAndManyDoNot(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestSameJarSharedByLibrariesWithAndWithoutSourceAttached(withSource = 1, noSource = 3)
    }

    @Test
    fun testSeveralWithSource(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestSameJarSharedByLibrariesWithAndWithoutSourceAttached(withSource = 2, noSource = 2)
    }

    private suspend fun doTestSameJarSharedByLibrariesWithAndWithoutSourceAttached(withSource: Int, noSource: Int) {
        val project = fixture.project
        val srcDir = File(fixture.testDataPath, "src")
        val libSrcDir = File(fixture.testDataPath, "libSrc")

        val sharedJar = KotlinCompilerStandalone(
            listOf(libSrcDir),
            target = fixture.createTempVirtualDir().toNioPath().toFile().resolve("shared.jar").apply { createNewFile() }
        ).compile()

        val jarRoot = sharedJar.jarRoot
        val libSrcRoot = StandardFileSystems.local().refreshAndFindFileByPath(libSrcDir.absolutePath)!!

        var i = 0
        val libraryA = withContext(Dispatchers.EDT) { project.projectLibrary("libA", jarRoot) }
        repeat(noSource) {
            fixture.createModuleFromTestData(srcDir.absolutePath, "m${++i}").addDependency(libraryA)
        }

        val libraryB = withContext(Dispatchers.EDT) { project.projectLibrary("libB", jarRoot, libSrcRoot) }
        repeat(withSource) {
            fixture.createModuleFromTestData(srcDir.absolutePath, "m${++i}").addDependency(libraryB)
        }

        val files = readAction { project.allKotlinFiles() }
        for (file in files) {
            fixture.configureByExistingFile(file.virtualFile!!)
            val editor = fixture.editor!!
            readAction {
                GotoCheck.checkGotoDirectives(
                    GotoSymbolModel2(project, fixture.testRootDisposable), editor, nonProjectSymbols = true, checkNavigation = true,
                )
            }
        }
        assertTrue(files.isNotEmpty())
    }
}
