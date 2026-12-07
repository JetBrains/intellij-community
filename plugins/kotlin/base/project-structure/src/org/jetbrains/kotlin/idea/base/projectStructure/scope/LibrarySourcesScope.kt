// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.projectStructure.scope

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.impl.scopes.LibraryScopeBase
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.workspaceModel.core.fileIndex.FileSetSearchScope
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileKind
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSet
import com.intellij.workspaceModel.core.fileIndex.fileSetsOfEntity
import com.intellij.workspaceModel.core.fileIndex.impl.ModuleOrLibrarySourceRootData
import com.intellij.workspaceModel.ide.impl.legacyBridge.library.LibraryBridge
import it.unimi.dsi.fastutil.objects.Object2IntMap


// SearchScope may cache hashcode, see JavaDoc of com.intellij.psi.search.SearchScope.calcHashCode
@Suppress("EqualsOrHashCode")
class LibrarySourcesScope(
    project: Project,
    private val library: Library
) : LibraryScopeBase(project, VirtualFile.EMPTY_ARRAY, library.getFiles(OrderRootType.SOURCES)), CombinableSourceAndClassRootsScope, FileSetSearchScope {
    override fun getFileRoot(file: VirtualFile): VirtualFile? = myIndex.getSourceRootForFile(file)

    /**
     * The source roots of the entity of the library. The condition is the one of `ProjectFileIndex.getSourceRootForFile`.
     * A library that is not in the workspace model tells no file sets.
     */
    private val fileSets: Collection<WorkspaceFileSet>? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        (library as? LibraryBridge)?.let { library ->
            fileSetsOfEntity(requireNotNull(project), library.libraryId) { fileSet ->
                (fileSet.kind.isContent || fileSet.kind == WorkspaceFileKind.EXTERNAL_SOURCE) && fileSet.data is ModuleOrLibrarySourceRootData
            }
        }
    }

    override fun fileSets(): Collection<WorkspaceFileSet>? = fileSets

    override val roots: Object2IntMap<VirtualFile> get() = entries
    override val modules: Set<Module> get() = emptySet()
    override val includesLibraryClassRoots: Boolean get() = false
    override val includesLibrarySourceRoots: Boolean get() = true


    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LibrarySourcesScope) return false
        return library == other.library
    }

    override fun calcHashCode(): Int {
        return 31 * super.calcHashCode() + library.hashCode()
    }

    override fun toString(): String = "LibrarySourcesScope($library)"
}
