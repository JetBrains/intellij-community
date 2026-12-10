// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.indices.names

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.impl.jrt.JrtFileSystemImpl
import com.intellij.openapi.vfs.jrt.JrtFileSystem
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.util.indexing.FileBasedIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Checks that [KotlinBinaryRootToPackageIndex] correctly indexes `.class` files contained in JRT file systems.
 *
 * The test sets up a custom JRT file system from a minimal JRT image which contains only the `kotlin.stdlib` module (plus its dependencies)
 * and a custom module `customRuntime`, which contains two Kotlin packages and a Java-only package. The JRT class root is added as a library
 * root, which is sufficient to get the platform to index the JRT image properly. We can thus avoid having to set up a custom JRT-based SDK.
 *
 * The source for the `customRuntime` module can be found in `binary-root-to-package-index-test-data-origin-project.zip`, together with a
 * guide on how to create the JRT image using `jlink`.
 */
@TestApplication
class KotlinBinaryRootToPackageIndexJrtTest {
    companion object {
        private val testDataPath = KotlinRoot.DIR.resolve("base/indices/tests/testData/kotlinBinaryRootToPackageIndex/jrt").toPath()
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, testDataPath.toFile().invariantSeparatorsPath)

    @TempDir
    lateinit var tempDir: Path

    lateinit var jrtPath: Path
    lateinit var jrtRoot: VirtualFile

    @BeforeEach
    fun setUp() {
        setupJrtFileSystem()
    }

    @AfterEach
    fun tearDown() {
        if (::jrtRoot.isInitialized) {
            releaseJrtFileSystem()
        }
    }

    @Test
    fun testCustomRuntime(): Unit = timeoutRunBlocking {
        val module = fixture.module
        withContext(Dispatchers.EDT) {
            ConfigLibraryUtil.addLibrary(module, "JRT-based library") {
                addRoot(jrtRoot, OrderRootType.CLASSES)
            }
        }

        // The custom Java module in the JRT image is called `customRuntime`.
        val values = readAction {
            FileBasedIndex.getInstance().getValues(
                KotlinBinaryRootToPackageIndex.NAME,
                "customRuntime",
                GlobalSearchScope.allScope(fixture.project),
            ).toSet()
        }

        assertEquals(
            setOf("foo.kotlinClass", "foo.kotlinCallable"),
            values,
        )
    }

    private fun setupJrtFileSystem() {
        jrtPath = tempDir.createDirectory("jrt")

        Files.createDirectories(jrtPath)
        Files.writeString(jrtPath.resolve("release"), "JAVA_VERSION=9\n")

        val libDir = Files.createDirectory(jrtPath.resolve("lib"))

        // `jrt-fs.jar` is required for the JRT file system to work.
        Files.copy(testDataPath.resolve("jrt-fs.jar"), libDir.resolve("jrt-fs.jar"))
        Files.copy(testDataPath.resolve("modules"), libDir.resolve("modules"))

        val jrtDir = StandardFileSystems.local().refreshAndFindFileByPath(jrtPath.toString())
        require(jrtDir != null) {
            "Could not find newly created JRT directory at `$jrtPath`."
        }

        val jrtRootUrl = VirtualFileManager.constructUrl(JrtFileSystem.PROTOCOL, jrtPath.toString() + JrtFileSystem.SEPARATOR)
        jrtRoot = VirtualFileManager.getInstance().findFileByUrl(jrtRootUrl)
            ?: error("Could not find JRT root with path `$jrtPath` using URL `$jrtRootUrl`.")

        require(JrtFileSystem.isRoot(jrtRoot)) {
            "The virtual file at `$jrtRootUrl` is not recognized as a JRT root."
        }
    }

    private fun releaseJrtFileSystem() {
        (jrtRoot.fileSystem as JrtFileSystemImpl).release(FileUtil.toSystemIndependentName(jrtPath.toString()))
    }
}
