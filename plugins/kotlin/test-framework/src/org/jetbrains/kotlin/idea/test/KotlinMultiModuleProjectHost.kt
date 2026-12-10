// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test

import com.intellij.codeInsight.multiverse.CodeInsightContext
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.PersistentLibraryKind
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.PsiTestUtil
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.config.CompilerSettings
import org.jetbrains.kotlin.config.KotlinFacetSettingsProvider
import org.jetbrains.kotlin.idea.util.sourceRoots
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/**
 * The project and the module operations of a multi-module test. The project setup functions of
 * [org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure] run on it.
 *
 * [AbstractMultiModuleTest] implements it for a JUnit 3 test, and [KotlinMultiModuleTestFixture] for a JUnit 6 test.
 */
@TestOnly
interface KotlinMultiModuleProjectHost {
    /** The project of the test. */
    val hostProject: Project

    /** The disposable of the test. */
    val hostDisposable: Disposable

    /** Creates a module of [moduleType] with the module file [path]. The test disposes the module. */
    fun createHostModule(path: String, moduleType: ModuleType<*>): Module

    /**
     * Copies the test data directory [sourceDirInTestData] to a new temporary directory, and adds the copy to [module]
     * as a source root, or as a test source root when [isTestRoot] is `true`.
     * [transformContainedFiles] gets each top-level file of the copy.
     */
    fun addHostRoot(module: Module, sourceDirInTestData: File, isTestRoot: Boolean, transformContainedFiles: ((File) -> Unit)?)
}

private val sourceIOFile: Key<File> = Key("sourceIOFile")

/**
 * Copies [sourceDirInTestData] to a new directory `<name>` in [tmpDir], and adds the copy to [module] as a source root.
 * The copy keeps the name of [sourceDirInTestData], so that a test can match a copied file to its test data file with [toIOFile].
 */
@TestOnly
fun addSourceRootFromTestData(
    module: Module,
    sourceDirInTestData: File,
    isTestRoot: Boolean,
    tmpDir: File,
    transformContainedFiles: ((File) -> Unit)? = null,
) {
    // Preserve original root name. This might be useful for later matching of copied files to original ones
    val tmpRootDir = File(tmpDir, sourceDirInTestData.name).also { it.mkdir() }

    FileUtil.copyDir(sourceDirInTestData, tmpRootDir)

    if (transformContainedFiles != null) {
        tmpRootDir.listFiles().forEach(transformContainedFiles)
    }

    val virtualTempDir = StandardFileSystems.local().refreshAndFindFileByPath(tmpRootDir.absolutePath)!!
    virtualTempDir.putUserData(sourceIOFile, sourceDirInTestData)
    virtualTempDir.refresh(false, isTestRoot)
    PsiTestUtil.addSourceRoot(module, virtualTempDir, isTestRoot)
}

/**
 * Returns the test data file of this copied file, when a root of [addSourceRootFromTestData] holds it, or else `null`.
 */
@TestOnly
fun VirtualFile.toTestDataIOFile(): File? {
    val paths = mutableListOf<String>()
    var vFile: VirtualFile? = this
    while (vFile != null) {
        vFile.getUserData(sourceIOFile)?.let {
            return File(it, paths.reversed().joinToString("/"))
        }
        paths.add(vFile.name)
        vFile = vFile.parent
    }
    return null
}

/** Returns the test data directory of this root of [addSourceRootFromTestData], or else `null`. */
@TestOnly
fun VirtualFile.sourceTestDataIOFile(): File? = getUserData(sourceIOFile)

/** Adds a dependency on [other] to this module. */
@TestOnly
fun Module.addModuleDependency(
    other: Module,
    dependencyScope: DependencyScope = DependencyScope.COMPILE,
    exported: Boolean = false,
    productionOnTest: Boolean = false,
): Module = this.apply { ModuleRootModificationUtil.addDependency(this, other, dependencyScope, exported, productionOnTest) }

/** Adds a module library [name] with the class roots [jars] and the source roots [sourceJars] to this module. */
@TestOnly
fun Module.addMultiJarModuleLibrary(
    jars: Collection<File>,
    name: String = KotlinJdkAndLibraryProjectDescriptor.LIBRARY_NAME,
    kind: PersistentLibraryKind<*>? = null,
    sourceJars: Collection<File> = emptyList(),
) {
    assert(jars.isNotEmpty()) { "No JARs passed for a library" }
    ConfigLibraryUtil.addLibrary(this, name, kind) {
        for (jar in jars) {
            addRoot(jar, OrderRootType.CLASSES)
        }
        for (sourceJar in sourceJars) {
            addRoot(sourceJar, OrderRootType.SOURCES)
        }
    }
}

/** Adds a module library [name] with the class root [jar] and the source root [sourceJar] to this module. */
@TestOnly
fun Module.addModuleLibrary(
    jar: File,
    name: String = KotlinJdkAndLibraryProjectDescriptor.LIBRARY_NAME,
    kind: PersistentLibraryKind<*>? = null,
    sourceJar: File? = null,
): Unit = addMultiJarModuleLibrary(listOf(jar), name, kind, listOfNotNull(sourceJar))

/** Creates a Kotlin facet with the multiplatform compiler arguments and [additionalCompilerArguments]. */
@TestOnly
fun Module.enableMultiPlatformInTest(additionalCompilerArguments: String = "") {
    createFacet()
    val facetSettings = KotlinFacetSettingsProvider.getInstance(project)?.getInitializedSettings(this)
        ?: error("Facet settings are not found")

    facetSettings.useProjectSettings = false
    facetSettings.compilerSettings = CompilerSettings().apply {
        additionalArguments += " -Xmulti-platform -Xexpect-actual-classes $additionalCompilerArguments"
    }
}

/** Creates a Kotlin facet that does not use the project settings. */
@TestOnly
fun Module.enableCoroutinesInTest() {
    createFacet()
    val facetSettings = KotlinFacetSettingsProvider.getInstance(project)?.getInitializedSettings(this)
        ?: error("Facet settings are not found")

    facetSettings.useProjectSettings = false
}

/** Returns the file [fileName] in the first source root of this module. It is `findSourceVirtualFile` of [AbstractMultiModuleTest]. */
@TestOnly
fun Module.findSourceVirtualFile(fileName: String): VirtualFile {
    val file = "${sourceRoots.first().url}/$fileName"
    return VirtualFileManager.getInstance().findFileByUrl(file)!!
}

/**
 * Returns the Kotlin file [fileName] in the first source root of this module, in a read action.
 * It is `findSourceKtFile` of [AbstractMultiModuleTest].
 */
@TestOnly
fun Module.findSourceKtFile(fileName: String): KtFile {
    val virtualFile = findSourceVirtualFile(fileName)
    return ReadAction.computeBlocking<KtFile, RuntimeException> { PsiManager.getInstance(project).findFile(virtualFile) as KtFile }
}

/** Returns the Kotlin file [fileName] of [context] in the first source root of this module, in a read action. */
@TestOnly
fun Module.findSourceKtFile(fileName: String, context: CodeInsightContext): KtFile {
    val virtualFile = findSourceVirtualFile(fileName)
    return ReadAction.computeBlocking<KtFile, RuntimeException> { PsiManager.getInstance(project).findFile(virtualFile, context) as KtFile }
}
