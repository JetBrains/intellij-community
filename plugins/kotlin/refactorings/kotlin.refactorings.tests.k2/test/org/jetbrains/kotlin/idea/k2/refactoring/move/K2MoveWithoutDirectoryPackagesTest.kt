// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveModel
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveTargetModel
import org.jetbrains.kotlin.idea.test.KotlinWithoutDirectoryPackagesProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@TestApplication
class K2MoveWithoutDirectoryPackagesTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DESCRIPTOR)

    @AfterEach
    fun invalidateK2Caches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    @Test
    fun `test declaration moves into the existing target file`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n\nclass Baz\n")
        val target = addKotlinFile("org/jetbrains/target/Target.kt", "package org.jetbrains.target\n\nclass Target\n")
        val user = addKotlinFile("x/User.kt", "package x\n\nimport a.b.Foo\n\nfun use(foo: Foo) {}\n")

        runMoveProcessor(createModel(source.classNamed("Foo"), target))

        assertNoFile("org/jetbrains/target/org")
        assertEquals(listOf("Target", "Foo"), target.declarations.map { it.name })
        assertEquals("package x\n\nimport org.jetbrains.target.Foo\n\nfun use(foo: Foo) {}\n", user.text)
    }

    @Test
    fun `test declaration moved to an existing package goes into the selected directory`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n\nclass Baz\n")
        addKotlinFile("org/jetbrains/target/Target.kt", "package org.jetbrains.target\n\nclass Target\n")
        val model = createModel(source.classNamed("Foo"), targetContainer = null)
        model.declarationsTarget().apply {
            pkgName = FqName("org.jetbrains.target")
            fileName = "New.kt"
        }

        runMoveProcessor(model)

        assertNoFile("a/b/org")
        assertNoFile("org/jetbrains/target/New.kt")
        val newFile = findKotlinFile("a/b/New.kt")
        assertEquals(FqName("org.jetbrains.target"), newFile.packageFqName)
        assertEquals(listOf("Foo"), newFile.declarations.map { it.name })
    }

    @Test
    fun `test several files moved to another directory keep their package`() = runInEdtAndWait {
        val foo = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n")
        val bar = addKotlinFile("a/b/Bar.kt", "package a.b\n\nclass Bar\n")
        addKotlinFile("x/X.kt", "package x\n\nclass X\n")
        val model = K2MoveModel.create(arrayOf(foo, bar), targetContainer = null) ?: error("No move model")
        val target = model.target as K2MoveTargetModel.SourceDirectoryChooser
        target.directory = findDirectory("x")

        runMoveProcessor(model)

        assertNoFile("x/a")
        assertEquals(FqName("a.b"), findKotlinFile("x/Foo.kt").packageFqName)
        assertEquals(FqName("a.b"), findKotlinFile("x/Bar.kt").packageFqName)
    }

    @Test
    fun `test Kotlin and Java files moved to another directory keep their package`() = runInEdtAndWait {
        val kotlinFile = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n")
        val javaFile = fixture.addFileToProject("a/b/J.java", "package a.b;\n\npublic class J {}\n")
        addKotlinFile("x/X.kt", "package x\n\nclass X\n")
        val model = K2MoveModel.create(arrayOf(kotlinFile, javaFile), targetContainer = null) ?: error("No move model")
        val target = model.target as K2MoveTargetModel.SourceDirectoryChooser
        target.directory = findDirectory("x")

        runMoveProcessor(model)

        assertNoFile("x/a")
        assertEquals(FqName("a.b"), findKotlinFile("x/Foo.kt").packageFqName)
        val movedJavaFile = fixture.findFileInTempDir("x/J.java").toPsiFile(fixture.project)
        assertEquals("package a.b;\n\npublic class J {}\n", movedJavaFile?.text)
    }

    @Test
    fun `test declaration moved to a new package goes into the selected directory`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n\nclass Baz\n")
        val model = createModel(source.classNamed("Foo"), targetContainer = null)
        model.declarationsTarget().apply {
            pkgName = FqName("com.foo.bar")
            fileName = "Bar.kt"
        }

        runMoveProcessor(model)

        assertNoFile("a/b/com")
        val newFile = findKotlinFile("a/b/Bar.kt")
        assertEquals(FqName("com.foo.bar"), newFile.packageFqName)
        assertEquals(listOf("Foo"), newFile.declarations.map { it.name })
    }

    @Test
    fun `test declaration moved to the root package goes into the selected directory`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n\nclass Baz\n")
        val model = createModel(source.classNamed("Foo"), targetContainer = null)
        model.declarationsTarget().apply {
            pkgName = FqName.ROOT
            fileName = "Root.kt"
        }

        runMoveProcessor(model)

        val newFile = findKotlinFile("a/b/Root.kt")
        assertEquals(FqName.ROOT, newFile.packageFqName)
        assertEquals(listOf("Foo"), newFile.declarations.map { it.name })
    }

    @Test
    fun `test declaration moved to the root package goes into the existing file without a package`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n\nclass Baz\n")
        val target = addKotlinFile("a/b/NoPackage.kt", "class Existing\n")
        val model = createModel(source.classNamed("Foo"), targetContainer = null)
        model.declarationsTarget().apply {
            pkgName = FqName.ROOT
            fileName = "NoPackage.kt"
        }

        runMoveProcessor(model)

        assertEquals(FqName.ROOT, target.packageFqName)
        assertEquals(listOf("Existing", "Foo"), target.declarations.map { it.name })
    }

    @Test
    fun `test all declarations of a file moved to another directory get the selected package`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n")
        addKotlinFile("x/X.kt", "package x\n\nclass X\n")
        val model = createModel(source.classNamed("Foo"), targetContainer = null)
        setMoveModelSetting(model.mppDeclarations, false, fixture.testRootDisposable)
        model.declarationsTarget().apply {
            pkgName = FqName("com.foo.bar")
            fileName = "Bar.kt"
            directory = findDirectory("x")
        }

        runMoveProcessor(model)

        assertNoFile("x/com")
        assertNoFile("a/b/Foo.kt")
        assertNoFile("x/Foo.kt")
        val newFile = findKotlinFile("x/Bar.kt")
        assertEquals(FqName("com.foo.bar"), newFile.packageFqName)
        assertEquals(listOf("Foo"), newFile.declarations.map { it.name })
    }

    @Test
    fun `test all declarations of a file moved to another directory in the same package keep the file`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "@file:JvmName(\"Api\")\n\npackage a.b\n\nclass Foo\n")
        addKotlinFile("x/X.kt", "package x\n\nclass X\n")
        val model = createModel(source.classNamed("Foo"), targetContainer = null)
        setMoveModelSetting(model.mppDeclarations, false, fixture.testRootDisposable)
        model.declarationsTarget().directory = findDirectory("x")

        runMoveProcessor(model)

        assertNoFile("a/b/Foo.kt")
        assertEquals("@file:JvmName(\"Api\")\n\npackage a.b\n\nclass Foo\n", findKotlinFile("x/Foo.kt").text)
    }

    @Test
    fun `test declaration moved to a new package into a file with another package reports a conflict`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n\nclass Baz\n")
        val model = createModel(source.classNamed("Foo"), targetContainer = null)
        model.declarationsTarget().apply {
            pkgName = FqName("com.foo.bar")
            fileName = "Foo.kt"
        }

        assertEquals(
            listOf(
                "The destination already has the file 'Foo.kt' with the package 'a.b'. " +
                        "To move the declarations to the package 'com.foo.bar', use another file name."
            ),
            conflictsOf(model),
        )
    }

    @Test
    fun `test all declarations of a file moved to a subpackage report a conflict`() = runInEdtAndWait {
        val source = addKotlinFile("a/b/Foo.kt", "package a.b\n\nclass Foo\n")
        val model = createModel(source.classNamed("Foo"), targetContainer = null)
        model.declarationsTarget().apply {
            pkgName = FqName("a.b.c")
            fileName = "Foo.kt"
        }

        assertEquals(
            listOf(
                "The destination already has the file 'Foo.kt' with the package 'a.b'. " +
                        "To move the declarations to the package 'a.b.c', use another file name."
            ),
            conflictsOf(model),
        )
        assertNoFile("a/b/c")
    }

    @Test
    fun `test only declaration of a file moved to a target file in the same package keeps the package`() = runInEdtAndWait {
        val source = addKotlinFile("x/Foo.kt", "package a\n\nclass Foo\n")
        val target = addKotlinFile("Target.kt", "package a\n\nclass Target\n")
        val model = createModel(source.classNamed("Foo"), target)
        setMoveModelSetting(model.mppDeclarations, false, fixture.testRootDisposable)
        (model.target as K2MoveTargetModel.FileChooser).fileName = "Foo.kt"

        runMoveProcessor(model)

        assertNoFile("x/Foo.kt")
        assertEquals("package a\n\nclass Foo\n", findKotlinFile("Foo.kt").text)
    }

    private fun conflictsOf(model: K2MoveModel): List<String> =
        assertThrows<BaseRefactoringProcessor.ConflictsInTestsException> { runMoveProcessor(model) }.messages.toList()

    private fun assertNoFile(path: String) {
        assertNull(fixture.tempDirFixture.getFile(path), path)
    }

    private fun K2MoveModel.declarationsTarget(): K2MoveTargetModel.Declarations = target as K2MoveTargetModel.Declarations

    private fun addKotlinFile(path: String, text: String): KtFile = fixture.addFileToProject(path, text) as KtFile

    private fun findKotlinFile(path: String): KtFile = fixture.findFileInTempDir(path).toPsiFile(fixture.project) as KtFile

    private fun findDirectory(path: String): PsiDirectory =
        fixture.findFileInTempDir(path).toPsiDirectory(fixture.project) ?: error("No directory $path")

    private fun KtFile.classNamed(name: String): KtClass = declarations.filterIsInstance<KtClass>().single { it.name == name }

    private fun createModel(declaration: KtClass, targetContainer: PsiElement?): K2MoveModel =
        K2MoveModel.create(arrayOf(declaration), targetContainer) ?: error("No move model for ${declaration.name}")

    companion object {
        private val DESCRIPTOR = KotlinWithoutDirectoryPackagesProjectDescriptor
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
