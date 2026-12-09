// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.test

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.LanguageLevelModuleExtension
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.ex.temp.TempFileSystem
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightPlatformTestCase
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.kotlin.test.TestJdkKind
import java.nio.file.Path

/**
 * Dependencies: 'main' -> 'm2', 'main' -> 'm4', 'main' -> 'm5', 'main' -> 'm6' => 'm7'
 */
object KotlinMultiModuleJava9ProjectDescriptor : DefaultLightProjectDescriptor() {
    enum class ModuleDescriptor(internal val moduleName: String, internal val rootName: String) {
        // Dependent for: none, Depends on: M2, M4, M5, M6
        MAIN(TEST_MODULE_NAME, "/not_used/"),

        // Dependent for: MAIN, Depends on: none
        M2("${TEST_MODULE_NAME}_m2", "src_m2"),

        // Dependent for: none, Depends on: none
        M3("${TEST_MODULE_NAME}_m3", "src_m3"),

        // Dependent for: MAIN, Depends on: none
        M4("${TEST_MODULE_NAME}_m4", "src_m4"),

        // Dependent for: MAIN, Depends on: none
        M5("${TEST_MODULE_NAME}_m5", "src_m5"),

        // Dependent for: MAIN, Depends on: M7
        M6("${TEST_MODULE_NAME}_m6", "src_m6"),

        // Dependent for: M6, Depends on: none
        M7("${TEST_MODULE_NAME}_m7", "src_m7");

        fun root(): VirtualFile =
            if (this == MAIN) LightPlatformTestCase.getSourceRoot() else TempFileSystem.getInstance().findFileByPath("/$rootName")!!

        fun testRoot(): VirtualFile? = if (this == MAIN) TempFileSystem.getInstance().findFileByPath("/test_src")!! else null
    }

    override fun getSdk(): Sdk = PluginTestCaseBase.jdk(TestJdkKind.FULL_JDK_11)

    override fun setUpProject(project: Project, handler: SetupHandler) {
        super.setUpProject(project, handler)

        runWriteAction {
            val main = ModuleManager.getInstance(project).findModuleByName(TEST_MODULE_NAME)!!

            val m2 = makeModule(project, ModuleDescriptor.M2)
            ModuleRootModificationUtil.addDependency(main, m2)

            makeModule(project, ModuleDescriptor.M3)

            val m4 = makeModule(project, ModuleDescriptor.M4)
            ModuleRootModificationUtil.addDependency(main, m4)

            val m5 = makeModule(project, ModuleDescriptor.M5)
            ModuleRootModificationUtil.addDependency(main, m5)

            val m6 = makeModule(project, ModuleDescriptor.M6)
            ModuleRootModificationUtil.addDependency(main, m6)

            val m7 = makeModule(project, ModuleDescriptor.M7)
            ModuleRootModificationUtil.addDependency(m6, m7, DependencyScope.COMPILE, true)
        }
    }

    private fun makeModule(project: Project, descriptor: ModuleDescriptor): Module {
        val path = FileUtil.join(FileUtil.getTempDirectory(), "${descriptor.moduleName}.iml")
        val module = createModule(project, path)
        val sourceRoot = createSourceRoot(descriptor.rootName)
        createContentEntry(module, sourceRoot)
        return module
    }

    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        model.getModuleExtension(LanguageLevelModuleExtension::class.java).languageLevel = LanguageLevel.JDK_1_9
        if (module.name == TEST_MODULE_NAME) {
            val testRoot = createSourceRoot("test_src")
            model.addContentEntry(testRoot).addSourceFolder(testRoot, JavaSourceRootType.TEST_SOURCE)
        }
    }

    /**
     * Applies this descriptor to the main module of a JUnit 6 test on a project of [kotlinProjectFixture].
     *
     * The roots of all modules are the directories next to [sourceRoot] on disk, with the root names of [ModuleDescriptor].
     * The fixture calls this method again when it creates the main module again. Then the other modules exist already.
     */
    @TestOnly
    override fun setUpExistingModule(module: Module, sourceRoot: VirtualFile) {
        checkCanSetUpExistingModule(KotlinMultiModuleJava9ProjectDescriptor::class.java)
        val project = module.project
        val baseDir = sourceRoot.parent
        val createRoot: (String) -> VirtualFile = { name -> baseDir.findChild(name) ?: baseDir.createChildDirectory(this, name) }
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.sdk = sdk
            model.addContentEntry(sourceRoot).addSourceFolder(sourceRoot, JavaSourceRootType.SOURCE)
            model.getModuleExtension(LanguageLevelModuleExtension::class.java).languageLevel = LanguageLevel.JDK_1_9
            val testRoot = createRoot("test_src")
            model.addContentEntry(testRoot).addSourceFolder(testRoot, JavaSourceRootType.TEST_SOURCE)
        }
        val moduleManager = ModuleManager.getInstance(project)
        fun module(descriptor: ModuleDescriptor): Module = moduleManager.findModuleByName(descriptor.moduleName) ?: run {
            val newModule = createModule(project, Path.of(baseDir.path, "${descriptor.moduleName}.iml"))
            ModuleRootModificationUtil.updateModel(newModule) { model ->
                model.sdk = sdk
                val root = createRoot(descriptor.rootName)
                model.addContentEntry(root).addSourceFolder(root, JavaSourceRootType.SOURCE)
                model.getModuleExtension(LanguageLevelModuleExtension::class.java).languageLevel = LanguageLevel.JDK_1_9
            }
            newModule
        }
        val existed = moduleManager.findModuleByName(ModuleDescriptor.M2.moduleName) != null
        val m2 = module(ModuleDescriptor.M2)
        module(ModuleDescriptor.M3)
        val m4 = module(ModuleDescriptor.M4)
        val m5 = module(ModuleDescriptor.M5)
        val m6 = module(ModuleDescriptor.M6)
        val m7 = module(ModuleDescriptor.M7)
        if (!existed) {
            ModuleRootModificationUtil.addDependency(m6, m7, DependencyScope.COMPILE, true)
        }
        for (dependency in listOf(m2, m4, m5, m6)) {
            ModuleRootModificationUtil.addDependency(module, dependency)
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    /**
     * Returns the source root of [module] in a project of [kotlinProjectFixture]. [mainSourceRoot] is the source root of the main module.
     */
    @TestOnly
    fun sourceRoot(module: ModuleDescriptor, mainSourceRoot: VirtualFile): VirtualFile =
        if (module == ModuleDescriptor.MAIN) mainSourceRoot else mainSourceRoot.parent.findChild(module.rootName)!!

    /**
     * Deletes the files of the roots that the fixture of [kotlinLightCodeInsightFixture] does not clean,
     * in a project of [kotlinProjectFixture]. It is the JUnit 6 form of [cleanupSourceRoots]. Call it in a write action.
     */
    @TestOnly
    fun deleteTestFiles(mainSourceRoot: VirtualFile) {
        val baseDir = mainSourceRoot.parent
        ModuleDescriptor.values().asSequence()
            .map { if (it == ModuleDescriptor.MAIN) "test_src" else it.rootName }
            .mapNotNull { baseDir.findChild(it) }
            .flatMap { it.children.asSequence() }
            .forEach { it.delete(this) }
    }

    fun cleanupSourceRoots() = runWriteAction {
        ModuleDescriptor.values().asSequence()
            .filter { it != ModuleDescriptor.MAIN }
            .flatMap { it.root().children.asSequence() }
            .plus(ModuleDescriptor.MAIN.testRoot()!!.children.asSequence())
            .forEach { it.delete(this) }
    }
}