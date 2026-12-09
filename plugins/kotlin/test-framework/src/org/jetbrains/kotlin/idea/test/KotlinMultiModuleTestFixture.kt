// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture
import com.intellij.codeInsight.daemon.DaemonAnalyzerFixture
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.konan.target.TargetSupportException
import java.io.File
import java.nio.file.Path

/**
 * The fixture of a multi-module highlighting test, as [AbstractMultiModuleTest] gives it.
 * It is a [DaemonAnalyzerFixture] with the Kotlin official code style and the root access to the Kotlin repository.
 * The project setup functions of [org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure] run on it.
 *
 * The fixture differs from [AbstractMultiModuleTest] in these points:
 * - The tests of a class share one project. A project service keeps its state from an earlier test of the class.
 * - The main module has a new name and a module file in the temporary directory of the test.
 * - A member runs on the test thread. Run a project setup function on the EDT.
 *
 * Create it with [kotlinMultiModuleTestFixture].
 */
@TestOnly
class KotlinMultiModuleTestFixture internal constructor(
    context: Context,
    testDataPath: String,
    private val testProjectJdk: () -> Sdk,
) : DaemonAnalyzerFixture(context, testDataPath, LocalInspectionTool.EMPTY_ARRAY), KotlinMultiModuleProjectHost {
    override val hostProject: Project
        get() = project

    override val hostDisposable: Disposable
        get() = testRootDisposable

    override fun getTestProjectJdk(): Sdk = testProjectJdk()

    override fun setUp() {
        super.setUp()
        enableKotlinOfficialCodeStyle(project)
        VfsRootAccess.allowRootAccess(testRootDisposable, KotlinRoot.REPO.absolutePath)
    }

    override fun tearDown() {
        runAll(
            { disableKotlinOfficialCodeStyle(project) },
            { super.tearDown() },
        )
    }

    /** Opens [file] in a real editor and restarts the daemon. Call it on the EDT. */
    public override fun createEditor(file: VirtualFile): Editor = super.createEditor(file)

    /** Creates a Java module with the module file [path]. The fixture disposes the module after the test. */
    override fun createHostModule(path: String, moduleType: ModuleType<*>): Module {
        require(moduleType.id == JavaModuleType.getModuleType().id) { "Only a Java module is supported, not ${moduleType.id}" }
        return createModule(Path.of(path))
    }

    override fun addHostRoot(module: Module, sourceDirInTestData: File, isTestRoot: Boolean, transformContainedFiles: ((File) -> Unit)?) {
        val tmpDir = createTempVirtualDir().toNioPath().toFile()
        addSourceRootFromTestData(module, sourceDirInTestData, isTestRoot, tmpDir, transformContainedFiles)
    }

    /**
     * Copies the directory [dirInTestData] to a new temporary directory, and creates the Java module [moduleName] with its module file there.
     * The copy is the content root of the module. When [addSourceRoot] is `true`, it is also the source root.
     * It is `createModuleFromTestData` of [com.intellij.testFramework.JavaModuleTestCase]. The fixture disposes the module after the test.
     */
    fun createModuleFromTestData(dirInTestData: String, moduleName: String, addSourceRoot: Boolean = true): Module {
        val moduleDir = createTempVirtualDir()
        FileUtil.copyDir(File(dirInTestData), moduleDir.toNioPath().toFile())
        moduleDir.refresh(false, true)
        val module = createModule(moduleDir.toNioPath().resolve(moduleName))
        if (addSourceRoot) {
            PsiTestUtil.addSourceContentToRoots(module, moduleDir)
        }
        else {
            PsiTestUtil.addContentRoot(module, moduleDir)
        }
        return module
    }

    /**
     * Creates the module [name] from the test data directory `<test name>/<name>`, as `module` of [AbstractMultiModuleTest] does.
     * The JDK of the module is the JDK of [sdkFactory]. When [hasTestRoot] is `true`, a copy of `<test name>/<name>Test`
     * is a test source root of the module.
     */
    fun module(name: String, hasTestRoot: Boolean = false, sdkFactory: () -> Sdk = { IdeaTestUtil.getMockJdk18() }): Module {
        val module = createModuleFromTestData(testDataPath + "${getTestName(true)}/$name", name)
        if (hasTestRoot) {
            addHostRoot(module, File(testDataPath + "${getTestName(true)}/${name}Test"), true, null)
        }
        runInEdtAndWait {
            ConfigLibraryUtil.configureSdk(module, PluginTestCaseBase.addJdk(testRootDisposable, sdkFactory))
        }
        return module
    }
}

/**
 * Creates the project that the tests of one class share, for [kotlinMultiModuleTestFixture]. Declare it in a companion object.
 */
@TestOnly
fun kotlinMultiModuleTestProjectFixture(): TestFixture<Project> = projectFixture(openAfterCreation = true)

/**
 * Creates a [KotlinMultiModuleTestFixture] for one test on the project of [projectFixture]. Declare it as an instance field.
 * [testDataPath] is the prefix of each test data path of the helpers. [testProjectJdk] is the JDK of each module.
 */
@TestOnly
fun kotlinMultiModuleTestFixture(
    projectFixture: TestFixture<Project>,
    testDataPath: String,
    testProjectJdk: () -> Sdk = { IdeaTestUtil.getMockJdk17() },
): TestFixture<KotlinMultiModuleTestFixture> =
    HeavyJavaCodeInsightFixture.heavyJavaCodeInsightSubFixture(projectFixture, "kotlinMultiModuleTestFixture") { context ->
        KotlinMultiModuleTestFixture(context, testDataPath, testProjectJdk)
    }

/**
 * Runs [test], and passes it when the multiplatform test setup throws [TargetSupportException], as [AbstractMultiModuleTest] does.
 * The setup throws it when a test artifact doesn't exist for the host platform.
 */
@TestOnly
fun runSkippingUnsupportedTarget(test: () -> Unit) {
    try {
        test()
    } catch (e: TargetSupportException) {
        logger<KotlinMultiModuleTestFixture>().warn(e)
    }
}
