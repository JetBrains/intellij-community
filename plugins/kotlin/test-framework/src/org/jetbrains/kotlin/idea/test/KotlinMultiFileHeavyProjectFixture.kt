// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.testFramework.HeavyTestHelper
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.io.createDirectories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.pathString

/**
 * The fixture of a multi-file heavy test, as [KotlinMultiFileHeavyProjectTestCase] gives it.
 * Each test gets a new project with a `.ipr` file, one Java module and the mock JDK 11.
 *
 * [setUpMultiFileTest] writes the files of a multi-file test file to the `src` directory of [rootPath].
 * The directory becomes the content root and the source root of the module.
 * Create the fixture with [kotlinMultiFileHeavyProjectFixture].
 */
@TestOnly
class KotlinMultiFileHeavyProjectFixture internal constructor(context: HeavyJavaCodeInsightFixture.Context) : HeavyJavaCodeInsightFixture(context, "") {
    private var mockLibraryFacility: MockLibraryFacility? = null

    /**
     * The directory that holds the `src` directory and the `lib` directory of the test. [setUpMultiFileTest] creates it.
     */
    lateinit var rootPath: Path
        private set

    override fun getTestProjectJdk(): Sdk = IdeaTestUtil.getMockJdk11()

    override fun tearDown() {
        runAll(
            { mockLibraryFacility?.let { runInEdtAndWait { it.tearDown(module) } } },
            { super.tearDown() },
        )
    }

    /**
     * Sets up the project for the multi-file test file [testDataPath], and returns the directives of its first file.
     *
     * The files of the test file go to `src`. A `<testDataPath>.lib` file gives the files of a mock library,
     * see [MockLibraryFacility]. The `WITH_STDLIB` directive adds the project library `kotlin-stdlib`,
     * and the `WITH_SOURCES` directive adds its sources.
     * With `WITH_SOURCES`, the stdlib sources load to the VFS before the common stdlib sources.
     * The library changes run on the EDT. The function waits for the indexes at the end.
     */
    suspend fun setUpMultiFileTest(testDataPath: String): Directives {
        val mainFile = Path(testDataPath)
        val subFiles: List<KotlinBaseTest.TestFile> = createMultiFileTestFiles(mainFile)
        rootPath = createTempVirtualDir().toNioPath()

        val srcPath = rootPath.resolve("src").createDirectories()
        writeMultiFileTestFiles(subFiles, srcPath)
        HeavyTestHelper.createTestProjectStructure(module, srcPath.pathString, srcPath, true)

        val libraryFile = Path("$testDataPath.lib")
        if (libraryFile.exists()) {
            val facility = createMultiFileTestLibrary(libraryFile, rootPath.resolve("lib"))
            mockLibraryFacility = facility
            withContext(Dispatchers.EDT) { facility.setUp(module) }
            VfsUtil.markDirtyAndRefresh(false, true, true, rootPath.toFile())
        }

        val globalDirectives = subFiles.firstOrNull()?.directives ?: Directives()
        if ("WITH_STDLIB" in globalDirectives) {
            if ("WITH_SOURCES" in globalDirectives) {
                loadJarsToVfs(TestKotlinArtifacts.kotlinStdlibSources, TestKotlinArtifacts.kotlinStdlibCommonSources)
            }
            edtWriteAction {
                addMultiFileTestStdlib(module, withSources = "WITH_SOURCES" in globalDirectives)
            }
        }

        IndexingTestUtil.waitUntilIndexesAreReady(project)
        return globalDirectives
    }
}

/**
 * Loads all files of [jars] to the VFS, in this order.
 * The stdlib sources and the common stdlib sources hold files with the same paths.
 * The navigation to the sources picks the file that the VFS loaded first, so the order makes the navigation target stable.
 */
private fun loadJarsToVfs(vararg jars: Path) {
    for (jar in jars) {
        val localFile = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(jar)) { jar.toString() }
        val jarRoot = checkNotNull(JarFileSystem.getInstance().getJarRootForLocalFile(localFile)) { jar.toString() }
        VfsUtilCore.visitChildrenRecursively(jarRoot, object : VirtualFileVisitor<Any>() {})
    }
}

/**
 * Creates a [KotlinMultiFileHeavyProjectFixture] with a new project for each test. Declare it as an instance field.
 * The JUnit 3 heavy test also got a new project for each test.
 */
@TestOnly
fun kotlinMultiFileHeavyProjectFixture(): TestFixture<KotlinMultiFileHeavyProjectFixture> =
    HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFileBasedSubFixture("kotlinMultiFileHeavyProjectFixture") { context ->
        KotlinMultiFileHeavyProjectFixture(context)
    }
