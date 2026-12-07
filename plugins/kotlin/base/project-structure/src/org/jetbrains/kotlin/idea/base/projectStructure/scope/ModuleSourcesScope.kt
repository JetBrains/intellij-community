// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.projectStructure.scope

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.workspaceModel.core.fileIndex.FileSetSearchScope
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileKind
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSet
import com.intellij.workspaceModel.core.fileIndex.impl.ModuleOrLibrarySourceRootData
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import com.intellij.workspaceModel.ide.legacyBridge.SourceRootTypeRegistry
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import it.unimi.dsi.fastutil.objects.Object2IntMap
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.jps.model.module.JpsModuleSourceRootType
import org.jetbrains.kotlin.config.KotlinSourceRootType
import org.jetbrains.kotlin.idea.base.projectStructure.KotlinBaseProjectStructureBundle
import org.jetbrains.kotlin.idea.base.projectStructure.scope.ModuleSourcesScope.SourceRootKind

/**
 * A scope which covers the production *or* test source roots of a module. It may be combined with other scopes into a
 * [CombinedSourceAndClassRootsScope].
 */
@ApiStatus.Internal
@Suppress("EqualsOrHashCode")
class ModuleSourcesScope(
    private val module: Module,
    private val sourceRootKind: SourceRootKind,
) : AbstractVirtualFileRootsScope(module.project), CombinableSourceAndClassRootsScope, FileSetSearchScope {
    /**
     * The kind of source roots covered by the [ModuleSourcesScope].
     */
    enum class SourceRootKind {
        PRODUCTION,
        TESTS,
    }

    override val roots: Object2IntMap<VirtualFile> = calculateRootsSet(module, sourceRootKind).toObject2IndexMap()

    /**
     * Checks if this scope is empty (has no source roots).
     */
    fun isEmpty(): Boolean = roots.isEmpty()

    override val modules: Set<Module> get() = setOf(module)

    override val includesLibraryClassRoots: Boolean get() = false

    override val includesLibrarySourceRoots: Boolean get() = false

    override fun getFileRoot(file: VirtualFile): VirtualFile? = myProjectFileIndex.getModuleSourceOrLibraryClassesRoot(file)

    /**
     * The file sets of the source roots of the module entity that have the [sourceRootKind].
     * The condition on a file set is the one of the lookup in [getFileRoot].
     */
    private val fileSets: Collection<WorkspaceFileSet>? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        module.findModuleEntity()?.let { moduleEntity ->
            val fileIndex = WorkspaceFileIndexEx.getInstance(module.project)
            val sourceRootTypes = SourceRootTypeRegistry.getInstance()
            moduleEntity.contentRoots
                .flatMap { contentRoot -> contentRoot.sourceRoots }
                .filter { sourceRoot -> sourceRootTypes.findTypeById(sourceRoot.rootTypeId)?.hasKind(sourceRootKind) == true }
                .flatMap { sourceRoot -> fileIndex.getFileSetsOf(sourceRoot) }
                .filter { fileSet -> fileSet.kind.isContent && fileSet.data is ModuleOrLibrarySourceRootData }
        }
    }

    override fun fileSets(): Collection<WorkspaceFileSet>? = fileSets

    override fun isSearchInModuleContent(aModule: Module): Boolean = aModule == module

    override fun isSearchInLibraries(): Boolean = false

    override fun getDisplayName(): String = KotlinBaseProjectStructureBundle.message("module.sources.scope.0", module.name)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || other !is ModuleSourcesScope) return false

        return module == other.module && sourceRootKind == other.sourceRootKind
    }

    override fun calcHashCode(): Int = sourceRootKind.hashCode() + 31 * module.hashCode()

    override fun toString(): String = "$sourceRootKind sources of module:${module.name}"

    companion object {
        fun production(module: Module): ModuleSourcesScope =
            ModuleSourcesScope(module, SourceRootKind.PRODUCTION)

        fun tests(module: Module): ModuleSourcesScope =
            ModuleSourcesScope(module, SourceRootKind.TESTS)
    }
}

private fun calculateRootsSet(module: Module, sourceRootKind: SourceRootKind): LinkedHashSet<VirtualFile> {
    val roots = LinkedHashSet<VirtualFile>()
    val moduleRootManager = ModuleRootManager.getInstance(module)

    for (contentEntry in moduleRootManager.contentEntries) {
        contentEntry
            .sourceFolders
            .filter { sourceFolder -> sourceFolder.rootType.hasKind(sourceRootKind) }
            .mapNotNullTo(roots) { it.file }
    }

    return roots
}

/** Returns whether a source root of this type is a root of a [ModuleSourcesScope] of [sourceRootKind]. */
private fun JpsModuleSourceRootType<*>.hasKind(sourceRootKind: SourceRootKind): Boolean =
    when (this) {
        is JavaResourceRootType -> false
        is JavaSourceRootType, is KotlinSourceRootType -> {
            when (sourceRootKind) {
                SourceRootKind.PRODUCTION -> !isForTests
                SourceRootKind.TESTS -> isForTests
            }
        }
        else -> false
    }
