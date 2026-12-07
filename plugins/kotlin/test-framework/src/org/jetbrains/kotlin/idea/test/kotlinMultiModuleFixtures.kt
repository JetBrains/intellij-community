// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture.Companion.heavyJavaCodeInsightFixture
import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.isFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.impl.source.PostprocessReformattingAspect
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.registryKeyFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import java.io.File
import java.nio.file.Path

/**
 * Creates the project that the tests of one class share, for [kotlinMultiModuleFixture]. Declare it in a companion object.
 *
 * The fixture sets each of [registryKeys] before the project opens, and resets it after the project closes.
 * When [projectSdk] is set, its JDK becomes the project SDK, as in [KotlinMultiFileTestCase]. The module files of the test data
 * inherit the project SDK.
 */
@TestOnly
fun kotlinMultiModuleProjectFixture(
    registryKeys: Map<String, String> = emptyMap(),
    projectSdk: (() -> Sdk)? = { IdeaTestUtil.getMockJdk16() },
): TestFixture<Project> = testFixture("kotlinMultiModuleProjectFixture") {
    for ((key, value) in registryKeys) {
        registryKeyFixture(key) { setValue(value) }.init()
    }
    val project = projectFixture(openAfterCreation = true).init()
    val classDisposable = Disposer.newDisposable("kotlinMultiModuleProjectFixture")
    if (projectSdk != null) {
        val sdk = projectSdk()
        edtWriteAction {
            PluginTestCaseBase.addJdk(classDisposable) { sdk }
            ProjectRootManager.getInstance(project).projectSdk = sdk
        }
    }
    initialized(project) {
        runInEdtAndWait { Disposer.dispose(classDisposable) }
    }
}

/**
 * Creates a [KotlinMultiModuleFixture] for one test on the project of [projectFixture]. Declare it as an instance field.
 * Create the project with [kotlinMultiModuleProjectFixture].
 */
@TestOnly
fun kotlinMultiModuleFixture(projectFixture: TestFixture<Project>): TestFixture<KotlinMultiModuleFixture> =
    testFixture("kotlinMultiModuleFixture") {
        val heavyFixture = heavyJavaCodeInsightFixture(projectFixture, "").init()
        VfsRootAccess.allowRootAccess(heavyFixture.testRootDisposable, KotlinRoot.REPO.absolutePath)
        initialized(KotlinMultiModuleFixture(heavyFixture)) {}
    }

/**
 * The fixture of the tests that copy a directory of the test data, change it, and compare the result, as [KotlinMultiFileTestCase] does.
 * Create it with [kotlinMultiModuleFixture].
 *
 * Each test gets a new main module and its own copy of the test data. The modules of the copy are loaded from its module files.
 * After the test, the fixture disposes the modules of the test.
 *
 * The fixture differs from [KotlinMultiFileTestCase] in these points:
 * - The tests of a class share one project. A project service keeps its state from an earlier test of the class.
 * - The main module has a new name and a module file in the temporary directory of the test.
 * - The action of [doTest] runs on the test thread, not on the EDT.
 */
@TestOnly
class KotlinMultiModuleFixture internal constructor(
    /**
     * The heavy Java fixture of the test. It gives the main module, the temporary directory and [HeavyJavaCodeInsightFixture.testRootDisposable].
     */
    val heavyFixture: HeavyJavaCodeInsightFixture,
) {
    val project: Project
        get() = heavyFixture.project

    /**
     * Copies the test data directory [sourceDirectory] to a new temporary directory, adds the copy to the project, and returns the copy.
     *
     * When [isMultiModule] is `true`, the fixture loads each module file of the copy in one change of the module model.
     * Otherwise, the copy becomes a content root and a source root of the main module.
     * Then the fixture commits all documents.
     */
    fun prepareTestDirectory(sourceDirectory: String, isMultiModule: Boolean = true): VirtualFile {
        val rootDir = heavyFixture.createTestProjectStructure(sourceDirectory, false)
        if (isMultiModule) {
            heavyFixture.loadModules(moduleFiles(rootDir))
        }
        else {
            heavyFixture.addSourceContentToRoots(heavyFixture.module, rootDir)
        }
        runInEdtAndWait { PsiDocumentManager.getInstance(project).commitAllDocuments() }
        return rootDir
    }

    /**
     * Runs a test of [KotlinMultiFileTestCase] on the test data directory [testDirectory], as `doTestCommittingDocuments` does.
     *
     * The fixture prepares the copy of `before` with [prepareTestDirectory] and waits for the indexes.
     * Then it runs [action] on the test thread with the copy and the `after` directory. The action moves to the EDT itself where it must.
     * Then, in one block on the EDT, the fixture commits and saves all documents, runs the postponed formatting, and saves all documents again.
     * When [compareResults] is `true`, it compares the copy with the `after` directory in the same block,
     * with [fileFilter] and [fileNameMapper] for the expected files.
     */
    fun doTest(
        testDirectory: String,
        isMultiModule: Boolean = true,
        compareResults: Boolean = true,
        fileFilter: (VirtualFile) -> Boolean = ::isK2ExpectedFileOfMultiFileTest,
        fileNameMapper: (VirtualFile) -> String = ::k2ProjectFileNameOfMultiFileTest,
        action: (rootDir: VirtualFile, rootAfter: VirtualFile?) -> Unit,
    ) {
        val rootDir = prepareTestDirectory("$testDirectory/before", isMultiModule)
        val rootAfter = LocalFileSystem.getInstance().findFileByPath("$testDirectory/after".replace(File.separatorChar, '/'))
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        action(rootDir, rootAfter)
        runInEdtAndWait {
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            FileDocumentManager.getInstance().saveAllDocuments()
            WriteCommandAction.runWriteCommandAction(project) { PostprocessReformattingAspect.getInstance(project).doPostponedFormatting() }
            FileDocumentManager.getInstance().saveAllDocuments()
            if (compareResults) {
                PlatformTestUtil.assertDirectoriesEqual(rootAfter!!, rootDir, fileFilter, fileNameMapper)
            }
        }
    }

    private fun moduleFiles(rootDir: VirtualFile): List<Path> {
        val result = ArrayList<Path>()
        VfsUtilCore.visitChildrenRecursively(rootDir, object : VirtualFileVisitor<Any>() {
            override fun visitFile(file: VirtualFile): Boolean {
                if (!file.isDirectory && file.name.endsWith(ModuleFileType.DOT_DEFAULT_EXTENSION)) {
                    result.add(file.toNioPath())
                    return false
                }
                return true
            }
        })
        return result
    }
}

/**
 * The default file filter of [KotlinMultiModuleFixture.doTest], as `fileFilter` of [KotlinMultiFileTestCase].
 * An expected file `<name>.k2.kt` replaces the expected file `<name>.<extension>`, and other files with several extensions are left out.
 */
@TestOnly
fun isK2ExpectedFileOfMultiFileTest(file: VirtualFile): Boolean {
    if (file.name.endsWith(".k2.kt")) return true
    val k2CounterPart = file.parent.findChild("${file.nameWithoutExtension}.k2.kt")
    if (k2CounterPart?.isFile == true) return false
    return !KotlinTestUtils.isMultiExtensionName(file.name)
}

/**
 * The default file name mapper of [KotlinMultiModuleFixture.doTest], as `fileNameMapper` of [KotlinMultiFileTestCase].
 */
@TestOnly
fun k2ProjectFileNameOfMultiFileTest(file: VirtualFile): String = file.name.replace(".k2.kt", ".kt")
