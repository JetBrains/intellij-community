// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.search.refIndex

import com.intellij.compiler.CompilerReferenceService
import com.intellij.compiler.backwardRefs.CompilerReferenceServiceBase
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixture
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.compilerAwareCodeInsightFixture
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifactNames
import org.jetbrains.kotlin.name.FqName
import org.junit.jupiter.api.BeforeEach
import kotlin.io.path.pathString

/**
 * The base of the JUnit 6 compiler reference index tests. Each test gets a new heavy project from [compilerAwareCodeInsightFixture],
 * because the JPS build of a test writes the output and the index that the test checks.
 *
 * The module has the Kotlin stdlib library. A subclass changes the module in [tuneFixture].
 * Put `@TestApplication` on each concrete subclass.
 */
abstract class KotlinCompilerReferenceTestBase {
    private val compilerFixture = compilerAwareCodeInsightFixture(PathManager.getHomePath()) { tuneFixture(it) }

    protected val compiler: CompilerAwareCodeInsightFixture get() = compilerFixture.get()
    protected val myFixture: JavaCodeInsightTestFixture get() = compiler.fixture
    protected val project: Project get() = myFixture.project
    protected val module: Module get() = myFixture.module

    val isCompatibleVersions: Boolean = true

    protected open fun tuneFixture(moduleBuilder: JavaModuleFixtureBuilder<*>) {
        if (withK2Compiler) {
            moduleBuilder.addLibrary(KotlinArtifactNames.KOTLIN_STDLIB, TestKotlinArtifacts.kotlinStdlib.pathString)
        } else {
            // For the K1 tests we want to use a Kotlin 1.x library because Kotlin 2 libraries might not be able to
            // be consumed by the K1 compiler.
            moduleBuilder.addMavenLibrary(JavaModuleFixtureBuilder.MavenLib("org.jetbrains.kotlin:kotlin-stdlib:1.9.25"))
        }
    }

    protected open val withK2Compiler: Boolean = true

    @BeforeEach
    fun setUpKotlinCompilerReferenceTestBase() {
        CompilerReferenceService.getInstance(project)
        KotlinCompilerReferenceIndexService[project]
        if (withK2Compiler) {
            project.enableK2Compiler()
        } else {
            project.enableK1Compiler()
        }
    }

    protected fun installCompiler() {
        compiler.installCompiler()
    }

    protected open fun rebuildProject() {
        compiler.rebuildProject()
    }

    protected fun getReferentFilesForElementUnderCaret(): Set<String>? {
        return getReferentFiles(findDeclarationAtCaret(), true)
    }

    protected open fun findDeclarationAtCaret(): PsiElement = runReadActionBlocking {
        val elementAtCaret = myFixture.elementAtCaret
        elementAtCaret.parentOfType<PsiNamedElement>(withSelf = true) ?: error("declaration at caret not found")
    }

    protected fun getReferentFiles(element: PsiElement, withJavaIndex: Boolean): Set<String>? = runReadActionBlocking {
        val fromKotlinIndex = KotlinCompilerReferenceIndexService[project].findReferenceFilesInTests(element)
        val fromJavaIndex = (CompilerReferenceService.getInstance(project)
            .takeIf { withJavaIndex }
                as? CompilerReferenceServiceBase<*>)
            ?.getReferentFilesForTests(element)

        if (fromKotlinIndex == null && fromJavaIndex == null) return@runReadActionBlocking null
        mutableSetOf<String>().apply {
            fromKotlinIndex?.mapTo(this, VirtualFile::getName)
            fromJavaIndex?.mapTo(this, VirtualFile::getName)
        }
    }

    protected fun findSubOrSuperTypes(name: String, deep: Boolean, subtypes: Boolean): List<String>? {
        val service = KotlinCompilerReferenceIndexService[project]
        val fqName = FqName(name)
        if (!subtypes) throw NotImplementedError("supertypes not supported")

        return runReadActionBlocking { service.getSubtypesOfInTests(fqName, deep)?.map { it.asString() }?.sorted()?.toList() }
    }

    protected fun findHierarchy(hierarchyElement: PsiElement): List<String> = runReadActionBlocking {
        KotlinCompilerReferenceIndexService[project]
            .getSubtypesOfInTests(hierarchyElement)
            .map(FqName::asString)
            .sorted()
            .toList()
    }

    protected fun forEachBoolean(action: (Boolean) -> Unit) = listOf(true, false).forEach(action)
}
