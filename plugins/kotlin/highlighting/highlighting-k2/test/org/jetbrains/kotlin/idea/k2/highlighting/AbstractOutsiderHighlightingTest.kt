// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.diff.DiffContentFactory
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.testFramework.utils.editor.getVirtualFile
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.base.projectStructure.getKaModule
import org.jetbrains.kotlin.idea.base.projectStructure.modules.KaSourceModuleForOutsider
import org.jetbrains.kotlin.idea.base.util.KOTLIN_FILE_EXTENSIONS
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.relativeTo

/**
 * The base of the generated outsider highlighting tests.
 * The `@TestMetadata` directory of a test holds the `src` files of the module and the `diff` files of the outsiders.
 */
abstract class AbstractOutsiderHighlightingTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinJvmLightProjectDescriptor.DEFAULT)

    private lateinit var testMethodPath: Path

    @BeforeEach
    fun findTestMethodPath(testInfo: TestInfo) {
        val testMethod = testInfo.testMethod.get()
        val path = testMethod.getAnnotation(TestMetadata::class.java)?.value
            ?: error("@${TestMetadata::class.java} annotation not found on method '${testMethod.name}'")
        testMethodPath = Paths.get(path)
    }

    /**
     * Highlights the `src` files of the test, and then the `diff` files as outsiders of the matching `src` files.
     * The generated `@Test` methods call it.
     */
    protected fun performTest() {
        val testRootPath = Paths.get(fixture.testDataPath)
        val testPath = testRootPath.resolve(testMethodPath)

        val fileManager = VirtualFileManager.getInstance()

        val srcDirPath = testPath.resolve("src")
        fixture.copyDirectoryToProject(srcDirPath.relativeTo(testRootPath).toString(), "")

        // The source root of the fixture is on disk, so the outsider files get the path of their physical counterpart.
        val srcTempDirPath = Paths.get(fixture.tempDirFixture.tempDirPath)
        val diffDirPath = testPath.resolve("diff")

        for (srcPath in srcTempDirPath.listKotlinFiles()) {
            val srcVirtualFile = fileManager.findFileByNioPath(srcPath)!!
            srcVirtualFile.bindTestPath(srcPath)

            runInEdtAndWait {
                fixture.openFileInEditor(srcVirtualFile)
                fixture.checkHighlighting()
            }
        }

        val diffContentFactory = DiffContentFactory.getInstance()

        for (diffPath in diffDirPath.listKotlinFiles()) {
            val correspondingSrcPath = srcTempDirPath.resolve(diffPath.relativeTo(diffDirPath))
            val correspondingSrcVirtualFile = fileManager.findFileByNioPath(correspondingSrcPath)!!

            val diffDocument = diffContentFactory.create(fixture.project, diffPath.readText(), correspondingSrcVirtualFile).document
            diffDocument.setReadOnly(false) // For 'ExpectedHighlightingData'

            val diffVirtualFile = diffDocument.getVirtualFile()
            diffVirtualFile.bindTestPath(diffPath)

            runInEdtAndWait { fixture.openFileInEditor(diffVirtualFile) }

            val diffKaModule = runReadAction { fixture.file.getKaModule(fixture.project, useSiteModule = null) }
            assertInstanceOf(KaSourceModuleForOutsider::class.java, diffKaModule)

            // Note: errors from outsider files are explicitly disabled. Use warnings instead.
            // See OutsidersPsiFileSupport.HighlightFilter.
            runInEdtAndWait { fixture.checkHighlighting() }
        }
    }

    private fun Path.listKotlinFiles(): List<Path> {
        return listDirectoryEntries("*.{" + KOTLIN_FILE_EXTENSIONS.joinToString(",") + "}")
    }

    private fun VirtualFile.bindTestPath(path: Path) {
        putUserData(VfsTestUtil.TEST_DATA_FILE_PATH, path.toAbsolutePath().toString())
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }
}
