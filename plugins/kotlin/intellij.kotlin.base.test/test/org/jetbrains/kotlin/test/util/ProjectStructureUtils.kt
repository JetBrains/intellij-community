// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.test.util

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.impl.libraries.ProjectLibraryTable
import com.intellij.openapi.roots.libraries.PersistentLibraryKind
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.IndexingTestUtil
import java.io.File
import java.nio.file.Path

fun HeavyPlatformTestCase.projectLibrary(
    libraryName: String = "TestLibrary",
    classesRoot: VirtualFile? = null,
    sourcesRoot: VirtualFile? = null,
    kind: PersistentLibraryKind<*>? = null
): LibraryEx = project.projectLibrary(libraryName, classesRoot, sourcesRoot, kind)

/**
 * Creates the project library [libraryName] with the class root [classesRoot] and the source root [sourcesRoot],
 * and waits for the indexes.
 */
fun Project.projectLibrary(
    libraryName: String = "TestLibrary",
    classesRoot: VirtualFile? = null,
    sourcesRoot: VirtualFile? = null,
    kind: PersistentLibraryKind<*>? = null
): LibraryEx = multiRootProjectLibrary(
    libraryName = libraryName,
    classRoots = classesRoot?.let { listOf(it) } ?: emptyList(),
    sourceRoots = sourcesRoot?.let { listOf(it) } ?: emptyList(),
    kind = kind
)

fun HeavyPlatformTestCase.multiRootProjectLibrary(
    libraryName: String = "TestLibrary",
    classRoots: List<VirtualFile> = emptyList(),
    sourceRoots: List<VirtualFile> = emptyList(),
    kind: PersistentLibraryKind<*>? = null
): LibraryEx = project.multiRootProjectLibrary(libraryName, classRoots, sourceRoots, kind)

/**
 * Creates the project library [libraryName] with the class roots [classRoots] and the source roots [sourceRoots],
 * and waits for the indexes.
 */
fun Project.multiRootProjectLibrary(
    libraryName: String = "TestLibrary",
    classRoots: List<VirtualFile> = emptyList(),
    sourceRoots: List<VirtualFile> = emptyList(),
    kind: PersistentLibraryKind<*>? = null
): LibraryEx {
    val project = this
    return runWriteAction {
        val modifiableModel = ProjectLibraryTable.getInstance(project).modifiableModel
        val library = try {
            modifiableModel.createLibrary(libraryName, kind) as LibraryEx
        } finally {
            modifiableModel.commit()
        }
        with(library.modifiableModel) {
            classRoots.forEach { addRoot(it, OrderRootType.CLASSES) }
            sourceRoots.forEach { addRoot(it, OrderRootType.SOURCES) }
            commit()
        }
        library
    }.also {
        IndexingTestUtil.Companion.waitUntilIndexesAreReady(project)
    }
}

fun moduleLibrary(
    module: Module,
    libraryName: String? = "TestLibrary",
    classesRoot: VirtualFile? = null,
    sourcesRoot: VirtualFile? = null,
): LibraryEx {
    return runWriteAction {
        val modifiableModel = ModuleRootManager.getInstance(module).modifiableModel
        val moduleLibraryTable = modifiableModel.moduleLibraryTable
        val library = try {
            moduleLibraryTable.createLibrary(libraryName) as LibraryEx
        } finally {
            modifiableModel.commit()
        }

        with(library.modifiableModel) {
            classesRoot?.let { addRoot(it, OrderRootType.CLASSES) }
            sourcesRoot?.let { addRoot(it, OrderRootType.SOURCES) }
            commit()
        }

        library
    }.also {
        IndexingTestUtil.Companion.waitUntilIndexesAreReady(module.project)
    }
}

val File.jarRoot: VirtualFile
    get() {
        val virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(this.absolutePath) ?: error("Cannot find file $this")
        return JarFileSystem.getInstance().getRootByLocal(virtualFile) ?: error("Can't find root by file $virtualFile")
    }

val Path.jarRoot: VirtualFile
    get() {
        val virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(this) ?: error("Cannot find file $this")
        return JarFileSystem.getInstance().getRootByLocal(virtualFile) ?: error("Can't find root by file $virtualFile")
    }