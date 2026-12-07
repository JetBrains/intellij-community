// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.refactoring.util.CommonRefactoringUtil.RefactoringErrorHintException
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.utils.editor.commitToPsi
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.caches.PerModulePackageCacheService
import org.jetbrains.kotlin.idea.core.util.toPsiDirectory
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveModel
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveTargetModel
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class K2MoveModelTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project
    private val file get() = myFixture.file

    @BeforeEach
    fun clearPackageCache() {
        PerModulePackageCacheService.getInstance(project).onTooComplexChange()
    }

    @Test
    fun `test empty file from source directory without target move`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            package foo
        """.trimIndent()) as KtFile
        val barFile = myFixture.addFileToProject("Bar.kt", """
            import foo.Bar
        """.trimIndent()) as KtFile
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barFile), null) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Files
            assertEquals(2, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtFile && sourceElement.name == "Foo.kt")
        }
    }

    @Test
    fun `test declaration move from source directory to directory outside source root as files`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            package foo
            class Foo
            class Bar
        """.trimIndent()) as KtFile
        val nonSourceDir = runInEdtAndGet { runWriteAction { fooFile.containingDirectory?.parent } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile.declarations.first()), targetContainer = nonSourceDir) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Files
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtFile && sourceElement.name == "Foo.kt")
        }
    }

    @Test
    fun `test file from source directory to file move`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            class Foo { }
        """.trimIndent()) as KtFile
        val barFile = myFixture.addFileToProject("Bar.kt", """
            class Bar { }
        """.trimIndent()) as KtFile
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile), barFile) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtClass && sourceElement.name == "Foo")
            assertInstanceOf(K2MoveTargetModel.File::class.java, moveDeclarationsModel.target)
            assert((moveDeclarationsModel.target as K2MoveTargetModel.File).fileName == "Bar.kt")
        }
    }

    @Test
    fun `test file from source directory to class move`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            class Foo { }
        """.trimIndent()) as KtFile
        val barClass = (myFixture.addFileToProject("Bar.kt", """
            class Bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.firstOrNull() } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile), barClass) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtClass && sourceElement.name == "Foo")
            assertInstanceOf(K2MoveTargetModel.File::class.java, moveDeclarationsModel.target)
            assert((moveDeclarationsModel.target as K2MoveTargetModel.File).fileName == "Bar.kt")
        }
    }

    @Test
    fun `test file from source directory to source directory move`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            class Foo { }
        """.trimIndent()) as KtFile
        val barDir = runInEdtAndGet { runWriteAction { fooFile.containingDirectory?.createSubdirectory("bar") } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile), barDir) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveFilesModel = moveModel as K2MoveModel.Files
            assertEquals(1, moveFilesModel.source.elements.size)
            val sourceElement = moveFilesModel.source.elements.firstOrNull()
            assert(sourceElement is KtFile && sourceElement.name == "Foo.kt")
            assert(moveFilesModel.target.pkgName.asString() == "bar")
        }
    }

    @Test
    fun `test single class and file from source directory without target move`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            class Foo { }
        """.trimIndent()) as KtFile
        val barClass = (myFixture.addFileToProject("Bar.kt", """
            class Bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barClass), null) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertFalse(moveModel.isValidRefactoring())
            val moveFilesModel = moveModel as K2MoveModel.Files
            assertEquals(2, moveFilesModel.source.elements.size)
            val firstElem = moveFilesModel.source.elements.first()
            assertEquals("Foo.kt", firstElem.name)
            val lastElem = moveFilesModel.source.elements.last()
            assertEquals("Bar.kt", lastElem.name)
        }
    }

    @Test
    fun `test single object and file from source directory without target move`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            class Foo { }
        """.trimIndent()) as KtFile
        val barClass = (myFixture.addFileToProject("Bar.kt", """
            object Bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barClass), null) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertFalse(moveModel.isValidRefactoring())
            val moveFilesModel = moveModel as K2MoveModel.Files
            assertEquals(2, moveFilesModel.source.elements.size)
            val firstElem = moveFilesModel.source.elements.first()
            assertEquals("Foo.kt", firstElem.name)
            val lastElem = moveFilesModel.source.elements.last()
            assertEquals("Bar.kt", lastElem.name)
        }
    }

    @Test
    fun `test java class and kotlin class from source directory without target move`() {
        val fooFile = myFixture.addFileToProject("Foo.java", """
            public class Foo { }
        """.trimIndent()) as PsiFile
        val barClass = (myFixture.addFileToProject("Bar.kt", """
            object Bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barClass), null) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertFalse(moveModel.isValidRefactoring())
            val moveFilesModel = moveModel as K2MoveModel.Files
            assertEquals(2, moveFilesModel.source.elements.size)
            val firstElem = moveFilesModel.source.elements.first()
            assertEquals("Foo.java", firstElem.name)
            val lastElem = moveFilesModel.source.elements.last()
            assertEquals("Bar.kt", lastElem.name)
        }
    }

    @Test
    fun `test directory and kotlin class from source directory without target move`() {
        myFixture.addFileToProject("a/JavaFoo.java", """
            package a;
            
            public class JavaFoo { }
        """.trimIndent()) as PsiFile
        val directory = (myFixture.addFileToProject("a/KotlinFoo.kt", """
            package a
            
            class KotlinFoo { }
        """.trimIndent()) as KtFile).let { runReadAction { it.containingDirectory } } as PsiDirectory
        val barClass = (myFixture.addFileToProject("Bar.kt", """
            object Bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(directory, barClass), null) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveFilesModel = moveModel as K2MoveModel.Files
            assertEquals(2, moveFilesModel.source.elements.size)
            val firstElem = moveFilesModel.source.elements.first()
            assertEquals("a", firstElem.name)
            val lastElem = moveFilesModel.source.elements.last()
            assertEquals("Bar.kt", lastElem.name)
        }
    }

    @Test
    fun `test multiple classes from source directory without target move`() {
        val fooClass = (myFixture.addFileToProject("Foo.kt", """
            package a
            
            class Foo { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        val barClass = (myFixture.addFileToProject("Bar.kt", """
            package a
            
            class Bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooClass, barClass), null) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertFalse(moveModel.isValidRefactoring())
            val moveFilesModel = moveModel as K2MoveModel.Files
            assertEquals(2, moveFilesModel.source.elements.size)
            val firstElem = moveFilesModel.source.elements.first()
            assertEquals("Foo.kt", firstElem.name)
            val lastElem = moveFilesModel.source.elements.last()
            assertEquals("Bar.kt", lastElem.name)
            assertEquals("a", moveFilesModel.target.pkgName.asString())
        }
    }

    @Test
    fun `test single class and file from source directory to source directory move`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            class Foo { }
        """.trimIndent()) as KtFile
        val barClass = (myFixture.addFileToProject("Bar.kt", """
            class Bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        val barDir = runInEdtAndGet { runWriteAction { fooFile.containingDirectory?.createSubdirectory("bar") } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barClass), barDir) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveFilesModel = moveModel as K2MoveModel.Files
            assertEquals(2, moveFilesModel.source.elements.size)
            val firstElem = moveFilesModel.source.elements.first()
            assertEquals("Foo.kt", firstElem.name)
            val lastElem = moveFilesModel.source.elements.last()
            assertEquals("Bar.kt", lastElem.name)
            assertEquals("bar", moveFilesModel.target.pkgName.asString())
        }
    }

    @Test
    fun `test file from non-source directory move`() {
        try {
            PsiTestUtil.removeSourceRoot(myFixture.module, myFixture.getTempDirFixture().getFile("")!!)
            val fooFile = myFixture.addFileToProject("Foo.kt", """
            package bar
            
            class Foo { }
        """.trimIndent()) as KtFile
            val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile), null) }!!
            runReadAction {
                assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
                assertFalse(moveModel.isValidRefactoring())
                val moveFilesModel = moveModel as K2MoveModel.Declarations
                assertEquals(1, moveFilesModel.source.elements.size)
                val sourceElement = moveFilesModel.source.elements.firstOrNull()
                assert(sourceElement is KtClass && sourceElement.name == "Foo")
                assertEquals("bar", moveFilesModel.target.pkgName.asString())
                assertInstanceOf(K2MoveTargetModel.Declarations::class.java, moveFilesModel.target)
                assert((moveFilesModel.target as K2MoveTargetModel.Declarations).fileName == "Foo.kt")
            }
        } finally {
            PsiTestUtil.addSourceRoot(myFixture.module, myFixture.getTempDirFixture().getFile("")!!)
        }
    }

    @Test
    fun `test multiple files with the same packages from non-source directory move`() {
        try {
            PsiTestUtil.removeSourceRoot(myFixture.module, myFixture.getTempDirFixture().getFile("")!!)
            val fooFile = myFixture.addFileToProject("Foo.kt", """
            package foo
            
            class Foo { }
        """.trimIndent()) as KtFile
            val barFile = myFixture.addFileToProject("Bar.kt", """
            package foo
            
            class Bar { }
        """.trimIndent()) as KtFile
            val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barFile), null) }!!
            runReadAction {
                assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
                assertFalse(moveModel.isValidRefactoring())
                val moveFilesModel = moveModel as K2MoveModel.Files
                assertEquals(2, moveFilesModel.source.elements.size)
                val sourceElement = moveFilesModel.source.elements.firstOrNull()
                assert(sourceElement is KtFile && sourceElement.name == "Foo.kt")
                assertEquals("foo", moveFilesModel.target.pkgName.asString())
            }
        } finally {
            PsiTestUtil.addSourceRoot(myFixture.module, myFixture.getTempDirFixture().getFile("")!!)
        }
    }

    @Test
    fun `test multiple files with different packages from non-source directory move`() {
        try {
            PsiTestUtil.removeSourceRoot(myFixture.module, myFixture.getTempDirFixture().getFile("")!!)
            val fooFile = myFixture.addFileToProject("Foo.kt", """
            package foo
            
            class Foo { }
        """.trimIndent()) as KtFile
            val barFile = myFixture.addFileToProject("Bar.kt", """
            package bar
            
            class Bar { }
        """.trimIndent()) as KtFile
            val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barFile), null) }!!
            runReadAction {
                assertInstanceOf(K2MoveModel.Files::class.java, moveModel)
                assertTrue(moveModel.isValidRefactoring())
                val moveFilesModel = moveModel as K2MoveModel.Files
                assertEquals(2, moveFilesModel.source.elements.size)
                val sourceElement = moveFilesModel.source.elements.firstOrNull()
                assert(sourceElement is KtFile && sourceElement.name == "Foo.kt")
                assertEquals("foo", moveFilesModel.target.pkgName.asString())
            }
        } finally {
            PsiTestUtil.addSourceRoot(myFixture.module, myFixture.getTempDirFixture().getFile("")!!)
        }
    }

    @Test
    fun `test move top level declaration`() {
        val barClass = (myFixture.addFileToProject("NotBar.kt", """
            package foo
            
            class Bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.first() } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(barClass), null) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtClass && sourceElement.name == "Bar")
            val targetElement = moveDeclarationsModel.target.pkgName
            assertEquals("foo", targetElement.asString())
        }
    }

    @Test
    fun `test move top level declaration into directory`() {
        val barClass = (myFixture.addFileToProject("a/FooBar.kt", """
            package a
            
            class Bar { }
            
            class Foo { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.first() } }
        val bDirectory = (myFixture.addFileToProject("b/Other.kt", """
            package b
            
            class Other { }
        """.trimIndent()) as KtFile).let { runReadAction { it.parent } }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(barClass), bDirectory) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtClass && sourceElement.name == "Bar")
            val targetElement = moveDeclarationsModel.target.pkgName
            assertEquals("b", targetElement.asString())
        }
    }


    @Test
    fun `test move enum entry should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            enum Foo {
                B<caret>AR, FOOBAR
            }
        """.trimIndent())
        val barEnumEntry = runReadAction { myFixture.elementAtCaret as KtNamedDeclaration }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(barEnumEntry), null) }
        }
    }

    @Test
    fun `test move multiple nested class should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class Outer<caret> {
                class Foo { }
                class Bar { }
            }
        """.trimIndent())
        val outerClass = runReadAction { myFixture.elementAtCaret as KtClass }
        val nestedClasses = runReadAction { outerClass.declarations.filterIsInstance<KtClass>() }
        assertEquals(2, nestedClasses.size)
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(nestedClasses.toTypedArray(), null) }
        }
    }

    @Test
    fun `test move nested class`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class OuterFoo {
                class Ba<caret>r { }
            }
        """.trimIndent())
        val nestedClass = runReadAction { myFixture.elementAtCaret as KtNamedDeclaration }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(nestedClass), null) }
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel!!.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtClass && sourceElement.name == "Bar")
            val targetElement = moveDeclarationsModel.target.pkgName
            assertEquals("foo", targetElement.asString())
        }
    }

    @Test
    fun `test move nested inner class`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class OuterFoo {
                inner class Ba<caret>r { }
            }
        """.trimIndent())
        val nestedClass = runReadAction { myFixture.elementAtCaret as KtNamedDeclaration }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(nestedClass), null) }
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel!!.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtClass && sourceElement.name == "Bar")
            val targetElement = moveDeclarationsModel.target.pkgName
            assertEquals("foo", targetElement.asString())
        }
    }

    @Test
    fun `test move instance method`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class OuterFoo {
                fun fo<caret>o() { }
            }
        """.trimIndent())
        val instanceMethod = runReadAction { myFixture.elementAtCaret as KtNamedDeclaration }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(instanceMethod), null) }
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel!!.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtFunction && sourceElement.name == "foo")
            val targetElement = moveDeclarationsModel.target.pkgName
            assertEquals("foo", targetElement.asString())
        }
    }

    @Test
    fun `test move multiple instance methods should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class Outer<caret> {
                fun foo() {}
                fun bar() {}
            }
        """.trimIndent())
        val outerClass = runReadAction { myFixture.elementAtCaret as KtClass }
        val nestedFunctions = runReadAction { outerClass.declarations.filterIsInstance<KtFunction>() }
        assertEquals(2, nestedFunctions.size)
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(nestedFunctions.toTypedArray(), null) }
        }
    }

    @Test
    fun `test move object method`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            object OuterFoo {
                fun fo<caret>o() { }
            }
        """.trimIndent())
        val instanceMethod = runReadAction { myFixture.elementAtCaret as KtNamedDeclaration }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(instanceMethod), null) }
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel!!.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtFunction && sourceElement.name == "foo")
            val targetElement = moveDeclarationsModel.target.pkgName
            assertEquals("foo", targetElement.asString())
        }
    }

    @Test
    fun `test move companion object method`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class Foo {
                companion object {
                    fun fo<caret>o() { }
                } 
            }
        """.trimIndent())
        val instanceMethod = runReadAction { myFixture.elementAtCaret as KtNamedDeclaration }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(instanceMethod), null) }
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel!!.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtFunction && sourceElement.name == "foo")
            val targetElement = moveDeclarationsModel.target.pkgName
            assertEquals("foo", targetElement.asString())
        }
    }

    @Test
    fun `test move member property`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class Foo {
                val foo<caret> = 5
            }
        """.trimIndent())
        val instanceProperty = runReadAction { myFixture.elementAtCaret as KtNamedDeclaration }
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(instanceProperty), null) }
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertTrue(moveModel!!.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtProperty && sourceElement.name == "foo")
            val targetElement = moveDeclarationsModel.target.pkgName
            assertEquals("foo", targetElement.asString())
        }
    }

    @Test
    fun `test move multiple member properties should fal`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class Outer<caret> {
                val foo = 5
                val bar = 5
            }
        """.trimIndent())
        val outerClass = runReadAction { myFixture.elementAtCaret as KtClass }
        val nestedProperties = runReadAction { outerClass.declarations.filterIsInstance<KtProperty>() }
        assertEquals(2, nestedProperties.size)
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(nestedProperties.toTypedArray(), null) }
        }
    }

    @Test
    fun `test move multiple files to non directory should fail`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            class Foo { }
        """.trimIndent()) as KtFile
        val barFile = myFixture.addFileToProject("Bar.kt", """
            class Bar { }
        """.trimIndent()) as KtFile
        val fooBarFile = myFixture.addFileToProject("FooBar.kt", """
            class FooBar { }
        """.trimIndent()) as KtFile
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barFile), fooBarFile) }
        }
    }

    @Test
    fun `test moving declarations from multiple files should fail`() {
        val fooFun = (myFixture.addFileToProject("Foo.kt", """
            fun foo { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        val barFun = (myFixture.addFileToProject("Bar.kt", """
            fun bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(fooFun, barFun), null) }
        }
    }

    @Test
    fun `test moving file with declaration from different file should fail`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            fun foo { }
        """.trimIndent()) as KtFile
        val barFun = (myFixture.addFileToProject("Bar.kt", """
            fun bar { }
        """.trimIndent()) as KtFile).let { runReadAction { it.declarations.single() } }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, barFun), null) }
        }
    }

    @Test
    fun `test move declaration and containing file`() {
        val fooFile = myFixture.addFileToProject("Foo.kt", """
            class Foo { }
        """.trimIndent()) as KtFile
        val moveModel = runInEdtAndGet { K2MoveModel.create(arrayOf(fooFile, fooFile.declarations.first()), null) }!!
        runReadAction {
            assertInstanceOf(K2MoveModel.Declarations::class.java, moveModel)
            assertFalse(moveModel.isValidRefactoring())
            val moveDeclarationsModel = moveModel as K2MoveModel.Declarations
            assertEquals(1, moveDeclarationsModel.source.elements.size)
            val sourceElement = moveDeclarationsModel.source.elements.firstOrNull()
            assert(sourceElement is KtClass && sourceElement.name == "Foo")
        }
    }

    @Test
    fun `test moving override function should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            open class Base {
                open fun fn() {}
            }
            
            open class Derived : Base() {
                override fun fn<caret>() {
                    super.fn()
                }
            }
        """.trimIndent()) as KtFile
        val overrideFunction = runReadAction { myFixture.elementAtCaret as KtNamedFunction }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(overrideFunction), null) }
        }
    }

    @Test
    fun `test moving open function should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            open class Base {
                open fun fn<caret>() {}
            }
            
            open class Derived : Base() {
                override fun fn() {
                    super.fn()
                }
            }
        """.trimIndent()) as KtFile
        val openFunction = runReadAction { myFixture.elementAtCaret as KtNamedFunction }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(openFunction), null) }
        }
    }

    @Test
    fun `test moving abstract class function should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            open class Base {
                abstract fun fn<caret>()
            }
        """.trimIndent()) as KtFile
        val abstractFunction = runReadAction { myFixture.elementAtCaret as KtNamedFunction }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(abstractFunction), null) }
        }
    }

    @Test
    fun `test moving abstract interface function should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            interface Foo {
                fun fn<caret>()
            }
        """.trimIndent()) as KtFile
        val abstractFunction = runReadAction { myFixture.elementAtCaret as KtNamedFunction }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(abstractFunction), null) }
        }
    }

    @Test
    fun `test moving open interface function should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            interface Foo {
                fun fn<caret>() {}
            }
        """.trimIndent()) as KtFile
        val openFunction = runReadAction { myFixture.elementAtCaret as KtNamedFunction }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(openFunction), null) }
        }
    }

    @Test
    fun `test moving companion object should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            class Foo {
                companion object<caret> { }
            }
        """.trimIndent()) as KtFile
        val element = runReadAction { myFixture.elementAtCaret }
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(element), null) }
        }
    }

    @Test
    fun `test moving override property should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            open class Base {
                open val v = 1
            }
            
            open class Derived : Base() {
                override val v<caret> = super.v
            }
        """.trimIndent())
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(myFixture.elementAtCaret), null) }
        }
    }

    @Test
    fun `test moving open property should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            open class Base {
                open val v<caret> = 1
            }
        """.trimIndent())
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(myFixture.elementAtCaret), null) }
        }
    }

    @Test
    fun `test moving abstract property should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            open class Base {
                abstract val v<caret> : Int
            }
        """.trimIndent())
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(myFixture.elementAtCaret), null) }
        }
    }

    @Test
    fun `test moving abstract interface property should fail`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            interface IFace {
                val v<caret> : Int
            }
        """.trimIndent())
        assertThrows(RefactoringErrorHintException::class.java) {
            runInEdtAndGet { K2MoveModel.create(arrayOf(myFixture.elementAtCaret), null) }
        }
    }

    @Test
    fun `test explicit package request for file exists`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class MyClass
        """.trimIndent())

        val targetDir = runInEdtAndGet {
            runWriteAction {
                file.containingDirectory.virtualFile.createChildDirectory(this, "foo").toPsiDirectory(project)
            }
        }
        val model = runInEdtAndGet { K2MoveModel.create(arrayOf(file), targetDir) }
        runReadAction {
            val requestedExplicitPackage = model?.target?.explicitPkgMoveFqName
            assert(requestedExplicitPackage == FqName("foo")) {
                "Expected explicit package in the move target model to be 'foo', found '$requestedExplicitPackage'"
            }
        }
    }

    // target can change after model creation
    @Test
    fun `test explicit package request for initially mismatched package exists`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            interface <caret>IFace
        """.trimIndent())

        val targetDir = runInEdtAndGet {
            runWriteAction {
                file.containingDirectory.virtualFile.createChildDirectory(this, "bar").toPsiDirectory(project)
            }
        }
        val model = runInEdtAndGet { K2MoveModel.create(arrayOf(file), targetDir) }
        runReadAction {
            val requestedExplicitPackage = model?.target?.explicitPkgMoveFqName
            assert(requestedExplicitPackage == FqName("foo")) {
                "Expected explicit package in the move target model to be 'foo', found '$requestedExplicitPackage'"
            }
        }
    }

    @Test
    fun `test explicit package request for moving function to directory is empty`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            fun bar<caret>() {
            }
        """.trimIndent())

        val targetDir = runInEdtAndGet {
            runWriteAction {
                file.containingDirectory.virtualFile.createChildDirectory(this, "foo").toPsiDirectory(project)
            }
        }
        val model = runInEdtAndGet { K2MoveModel.create(arrayOf(myFixture.elementAtCaret), targetDir) }
        runReadAction {
            val requestedExplicitPackage = model?.target?.explicitPkgMoveFqName
            assert(requestedExplicitPackage == null) {
                "Expected explicit package in the move target model to be null, found '$requestedExplicitPackage'"
            }
        }
    }

    @Test
    fun `test explicit package request for moving function to file is empty`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            fun bar<caret>() {
            }
        """.trimIndent())

        val targetFile = runInEdtAndGet {
            runWriteAction {
                val dir = file.containingDirectory.virtualFile.createChildDirectory(this, "foo").toPsiDirectory(project)
                dir?.createFile("Bar.kt")?.also {
                    val document = it.fileDocument
                    document.setText("package foo.foo")
                    document.commitToPsi(project)
                }
            }
        } ?: error("Failed to create test file")
        val model = runInEdtAndGet { K2MoveModel.create(arrayOf(myFixture.elementAtCaret), targetFile) }
        runReadAction {
            val requestedExplicitPackage = model?.target?.explicitPkgMoveFqName
            assert(requestedExplicitPackage == null) {
                "Expected explicit package in the move target model to be null, found '$requestedExplicitPackage'"
            }
        }
    }

    @Test
    fun `test explicit package request for no default target is empty`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo
            
            class MyClass
        """.trimIndent())

        val model = runInEdtAndGet { K2MoveModel.create(arrayOf(file), null) }
        runReadAction {
            val requestedExplicitPackage = model?.target?.explicitPkgMoveFqName
            assert(requestedExplicitPackage == null) {
                "Expected explicit package in the move target model to be null, found '$requestedExplicitPackage'"
            }
        }
    }

    @Test
    fun `test explicit package request for nested file is empty`() {
        myFixture.configureByText(KotlinFileType.INSTANCE, """
            package foo

            class MyClass
        """.trimIndent())

        val (fileToMove, dstDir) = runInEdtAndGet {
            runWriteAction {
                val srcDir = file.containingDirectory.virtualFile.createChildDirectory(this, "bar").toPsiDirectory(project)
                    ?: error("Can't create test source dir")
                val dstDir = file.containingDirectory.virtualFile
                    .createChildDirectory(this, "foo")
                    .createChildDirectory(this, "bar")
                    .toPsiDirectory(project)
                    ?: error("Can't create test target dir")

                val fileToMove = srcDir.createFile("Bar.kt").also {
                    val document = it.fileDocument
                    document.setText(
                        """
                        package foo.bar
                    
                        class Bar
                    """.trimIndent())
                    document.commitToPsi(project)
                }

                fileToMove to dstDir
            }
        }
        val model = runInEdtAndGet { K2MoveModel.create(arrayOf(fileToMove), dstDir) }
        runReadAction {
            val requestedExplicitPackage = model?.target?.explicitPkgMoveFqName
            assert(requestedExplicitPackage == null) {
                "Expected explicit package in the move target model to be null, found '$requestedExplicitPackage'"
            }
        }
    }

    @Test
    fun `test explicit package request for two files exists`() {
        val fooKt = myFixture.createFile("Foo.kt", """
            package foo
            
            class Foo
        """.trimIndent()).let { runReadAction { it.toPsiFile(project) } } as? KtFile ?: error("Failed to create test file")
        val barKt = myFixture.createFile("Bar.kt", """
            package foo
            
            class Bar
        """.trimIndent()).let { runReadAction { it.toPsiFile(project) } } as? KtFile ?: error("Failed to create test file")

        val targetDir = runInEdtAndGet {
            runWriteAction {
                fooKt.containingDirectory?.virtualFile?.createChildDirectory(this, "foo")?.toPsiDirectory(project)
            }
        }

        val model = runInEdtAndGet { K2MoveModel.create(arrayOf(fooKt, barKt), targetDir) }
        runReadAction {
            val requestedExplicitPackage = model?.target?.explicitPkgMoveFqName
            assert(requestedExplicitPackage == FqName("foo")) {
                "Expected explicit package in the move target model to be 'foo', found '$requestedExplicitPackage'"
            }
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
