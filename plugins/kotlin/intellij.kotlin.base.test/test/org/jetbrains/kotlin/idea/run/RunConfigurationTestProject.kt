// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.run

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.base.util.sdk
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase.addJdk
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.psi.KtNamedFunction
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * The project of a run configuration test on a heavy [fixture].
 *
 * [configureProject] copies the test data directory `<test name>` of [testDataDirectory] to the project directory.
 * The directory `module` holds the sources of the main module. Each other directory becomes a new Java module.
 * A module gets the source root `src`, the test source root `test`, the output directories in `out`, and the libraries of a [Platform].
 * [tearDown] clears the main module and disposes the other modules. Call it after each test.
 *
 * It is the JUnit 6 form of the JUnit 3 run configuration base, which extended `KotlinCodeInsightTestCase`.
 */
@TestOnly
class RunConfigurationTestProject(private val fixture: HeavyJavaCodeInsightFixture, private val testDataDirectory: File) {
    private val project: Project
        get() = fixture.project

    private val module: Module
        get() = fixture.module

    init {
        VfsRootAccess.allowRootAccess(fixture.testRootDisposable, KotlinRoot.REPO.absolutePath)
    }

    /**
     * The JDK and the Kotlin libraries of a configured module.
     */
    sealed class Platform {
        abstract fun configure(module: Module)
        abstract fun addJdk(testRootDisposable: Disposable)

        class Jvm(private val sdk: Sdk = IdeaTestUtil.getMockJdk18()) : Platform() {
            override fun configure(module: Module) {
                ConfigLibraryUtil.configureSdk(module, sdk)
                ConfigLibraryUtil.configureKotlinRuntime(module)
            }

            override fun addJdk(testRootDisposable: Disposable) {
                addJdk(testRootDisposable) { sdk }
            }
        }

        object JavaScript : Platform() {
            override fun configure(module: Module) {
                ConfigLibraryUtil.configureSdk(module, IdeaTestUtil.getMockJdk18())
                ConfigLibraryUtil.configureKotlinStdlibJs(module)
            }

            override fun addJdk(testRootDisposable: Disposable) {
                addJdk(testRootDisposable, IdeaTestUtil::getMockJdk18)
            }
        }
    }

    /**
     * A module of [configureProject] with its source roots and output directories.
     */
    class ConfiguredModule(
        val module: Module,
        val srcDir: VirtualFile?,
        val testDir: VirtualFile?,
        val srcOutputDir: VirtualFile,
        val testOutputDir: VirtualFile
    )

    var configuredModules: List<ConfiguredModule> = emptyList()
        private set

    val defaultConfiguredModule: ConfiguredModule
        get() = getConfiguredModule(DEFAULT_MODULE_NAME)

    fun getConfiguredModule(name: String): ConfiguredModule {
        for (configuredModule in configuredModules) {
            val matches =
                (configuredModule.module == module && name == DEFAULT_MODULE_NAME)
                        || configuredModule.module.name == name

            if (matches) {
                return configuredModule
            }
        }

        error("Configured module with name $name not found")
    }

    /**
     * Configures the modules of the test data directory [testDirectory] with [platform]. The setup runs in a write action on the EDT.
     * Then the function waits for the indexes.
     */
    fun configureProject(platform: Platform = Platform.Jvm(), testDirectory: String = fixture.getTestName(false)) {
        timeoutRunBlocking(timeout = 1.minutes) {
            edtWriteAction {
                val projectBaseDir = testDataDirectory.resolve(testDirectory)
                val projectDir = PlatformTestUtil.getOrCreateProjectBaseDir(project)

                val projectBaseVirtualFile = StandardFileSystems.local().refreshAndFindFileByPath(projectBaseDir.absolutePath)
                    ?: error("Can't find VirtualFile for $projectBaseDir")

                projectBaseVirtualFile.refresh(false, true)

                VfsUtil.copyDirectory(this, projectBaseVirtualFile, projectDir, null)

                platform.addJdk(fixture.testRootDisposable)
                configuredModules = configureModules(projectDir, projectBaseDir, platform)
            }
            IndexingTestUtil.suspendUntilIndexesAreReady(project)
        }
    }

    /**
     * Clears the main module and disposes the other modules of [configureProject].
     */
    fun tearDown() {
        runAll(
            { unconfigureDefaultModule() },
            { timeoutRunBlocking { edtWriteAction { unconfigureOtherModules() } } },
            { configuredModules = emptyList() },
        )
    }

    private fun unconfigureOtherModules() {
        val moduleManager = ModuleManager.getInstance(project)

        val otherConfiguredModules = configuredModules.filter { it.module != module }
        for (configuredModule in otherConfiguredModules) {
            moduleManager.disposeModule(configuredModule.module)
        }
    }

    private fun unconfigureDefaultModule() {
        val module = module
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.clear()
            model.sdk = module.sdk

            val compilerModuleExtension = model.getModuleExtension(CompilerModuleExtension::class.java)
            compilerModuleExtension.inheritCompilerOutputPath(true)
            compilerModuleExtension.setCompilerOutputPath(null as String?)
            compilerModuleExtension.setCompilerOutputPathForTests(null as String?)
        }
    }

    private fun configureModules(projectDir: VirtualFile, projectBaseDir: File, platform: Platform): List<ConfiguredModule> {
        val outDir = projectDir.createChildDirectory(this, "out")
        val srcOutDir = outDir.createChildDirectory(this, "production")
        val testOutDir = outDir.createChildDirectory(this, "test")

        val configuredModules = mutableListOf<ConfiguredModule>()

        val mainModuleBaseDir = projectBaseDir.resolve("module")
        if (mainModuleBaseDir.exists()) {
            configuredModules += configureModule(module, platform, mainModuleBaseDir, projectDir, srcOutDir, testOutDir)
        }

        val otherModuleNames = projectBaseDir.listFiles { f -> f.name != "module" }.orEmpty()
        for (moduleBaseDir in otherModuleNames) {
            val module = createModule(projectDir, moduleBaseDir.name)
            configuredModules += configureModule(module, platform, moduleBaseDir, projectDir, srcOutDir, testOutDir)
        }

        return configuredModules
    }

    private fun createModule(projectDir: VirtualFile, name: String): Module {
        val moduleDir = projectDir.findFileByRelativePath(name) ?: error("Directory for module $name not found")
        val moduleImlPath = moduleDir.toNioPath().resolve("$name.iml")
        return ModuleManager.getInstance(project).newModule(moduleImlPath, JavaModuleType.getModuleType().id)
    }

    private fun configureModule(
        module: Module,
        platform: Platform,
        moduleBaseDir: File,
        projectDir: VirtualFile,
        srcOutDir: VirtualFile,
        testOutDir: VirtualFile
    ): ConfiguredModule {
        val moduleDir = projectDir.findFileByRelativePath(moduleBaseDir.name) ?: error("Directory for module ${module.name} not found")

        fun addSourceRoot(name: String, isTestSource: Boolean): VirtualFile? {
            val sourceRootDir = moduleDir.findFileByRelativePath(name) ?: return null
            PsiTestUtil.addSourceRoot(module, sourceRootDir, isTestSource)
            return sourceRootDir
        }

        val srcDir = addSourceRoot("src", isTestSource = false)
        val testDir = addSourceRoot("test", isTestSource = true)

        val srcOutputDir = srcOutDir.createChildDirectory(this, moduleBaseDir.name)
        val testOutputDir = testOutDir.createChildDirectory(this, moduleBaseDir.name)

        PsiTestUtil.setCompilerOutputPath(module, srcOutputDir.url, false)
        PsiTestUtil.setCompilerOutputPath(module, testOutputDir.url, true)

        platform.configure(module)
        return ConfiguredModule(module, srcDir, testDir, srcOutputDir, testOutputDir)
    }

    /**
     * Creates the run configuration of the main function [mainFqn] from its context, and saves it as a temporary one when [save] is `true`.
     * It runs in a read action.
     */
    fun createConfigurationFromMain(mainFqn: String, save: Boolean = false): KotlinRunConfiguration = runReadAction {
        val mainFunction = findMainFunction(mainFqn)
        createConfigurationFromElement(mainFunction, save) as KotlinRunConfiguration
    }

    /**
     * Finds the top-level function [mainFqn], or the function with the short name of [mainFqn] in the class of its package part.
     * Call it in a read action.
     */
    fun findMainFunction(mainFqn: String): KtNamedFunction {
        val scope = project.allScope()
        val mainFunction =
            KotlinTopLevelFunctionFqnNameIndex[mainFqn, project, scope].firstOrNull()
                ?: run {
                    val className = StringUtil.getPackageName(mainFqn)
                    val shortName = StringUtil.getShortName(mainFqn)
                    KotlinFullClassNameIndex[className, project, scope]
                        .flatMap { it.declarations }
                        .filterIsInstance<KtNamedFunction>()
                        .firstOrNull { it.name == shortName }
                } ?: error("unable to look up main function by fqName: $mainFqn")
        return mainFunction
    }

    private companion object {
        const val DEFAULT_MODULE_NAME = "module"
    }
}
