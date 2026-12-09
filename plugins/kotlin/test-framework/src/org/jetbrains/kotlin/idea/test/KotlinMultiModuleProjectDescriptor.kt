// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.test

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

class KotlinMultiModuleProjectDescriptor(
    val id: String,
    private val mainModuleDescriptor: KotlinLightProjectDescriptor,
    private val additionalModuleDescriptor: KotlinLightProjectDescriptor
) : KotlinLightProjectDescriptor() {
    lateinit var additionalModule: Module

    override fun setUpProject(project: Project, handler: SetupHandler) {
        super.setUpProject(project, handler)

        additionalModule = additionalModuleDescriptor.createMainModule(project)
    }

    /**
     * Applies this descriptor to the main module of a JUnit 6 test on a project of [kotlinProjectFixture],
     * and creates the additional module in the directory next to [sourceRoot].
     * The additional module has the name [additionalModuleName]. When it exists already, the descriptor uses it.
     * The test disposes it after the test, so that the other tests of the class do not see it.
     * The descriptor does not keep the module in [additionalModule], because the descriptor lives longer than the project.
     */
    @TestOnly
    override fun setUpExistingModule(module: Module, sourceRoot: VirtualFile) {
        checkCanSetUpExistingModule(KotlinMultiModuleProjectDescriptor::class.java)
        createContentEntry(module, sourceRoot)
        val project = module.project
        val baseDir = sourceRoot.parent
        val name = additionalModuleName
        if (ModuleManager.getInstance(project).findModuleByName(name) == null) {
            val newModule = createModule(project, Path.of(baseDir.path, "$name.iml"))
            val root = baseDir.findChild("${name}_src") ?: baseDir.createChildDirectory(this, "${name}_src")
            additionalModuleDescriptor.setUpExistingModule(newModule, root)
        }
    }

    /**
     * The name of the additional module that [setUpExistingModule] creates.
     */
    @get:TestOnly
    val additionalModuleName: String
        get() = "${id}_additional"

    override fun configureModule(module: Module, model: ModifiableRootModel) {
        mainModuleDescriptor.configureModule(module, model)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as KotlinMultiModuleProjectDescriptor

        if (id != other.id) return false

        return true
    }

    override fun hashCode(): Int {
        return id.hashCode()
    }
}