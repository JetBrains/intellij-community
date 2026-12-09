// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.search

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.search.PsiBasedClassResolver
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class PsiBasedClassResolverTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun testSimple() {
        assertFalse(doTest("@Test fun foo()")!!)
    }

    @Test
    fun testImported() {
        assertTrue(doTest("import org.junit.Test\n\n@Test fun foo()")!!)
    }

    @Test
    fun testCallReference() {
        assertNull(doTest("import org.junit.Test\n\nval c = Test()", "Test()"))
    }

    @Test
    fun testImportStar() {
        assertTrue(doTest("import org.junit.*\n\n@Test fun foo()")!!)
    }

    @Test
    fun testImportConflict() {
        assertFalse(doTest("import org.testng.Test\n\n@Test fun foo()")!!)
    }

    @Test
    fun testImportConflictOtherName() {
        assertTrue(doTest("import org.junit.Test\nimport org.testng.NotTest\n\n@Test fun foo()")!!)
    }

    @Test
    fun testImportStarConflict() {
        assertFalse(doTest("import org.testng.*\n\n@Test fun foo()")!!)
    }

    @Test
    fun testImportBoth() {
        assertNull(doTest("import org.testng.*\nimport org.junit.Test\n@Test fun foo()"))
    }

    @Test
    fun testImportBoth2() {
        assertNull(doTest("import org.testng.Test\nimport org.junit.*\n@Test fun foo()"))
    }

    @Test
    fun testImportAs() {
        assertNull(doTest("import org.junit.*\nimport java.lang.String as Test\n@Test fun foo()"))
    }

    @Test
    fun testImportAsSameName() {
        assertTrue(doTest("import org.junit.Test as Test\n@Test fun foo()")!!)
    }

    @Test
    fun testThisPackage() {
        assertTrue(doTest("package org.junit\n\n@Test fun foo()")!!)
    }

    @Test
    fun testConflictPackageAmbiguity() {
        assertNull(doTest("package org.testng\n\nimport org.junit.Test\n\n@Test fun foo()"))
    }

    @Test
    fun testFqName() {
        assertNull(doTest("val c = org.junit.Test()", "Test"))
    }

    @Test
    fun testFqNameAnn() {
        assertNull(doTest("@org.junit.Test fun foo() { }", "@org.junit.Test"))
    }

    @Test
    fun testOtherFqNameAnn() {
        assertFalse(doTest("import org.junit.Test\n@foo.bar.Test fun foo() { }", "@foo.bar.Test")!!)
    }

    @Test
    fun testFqNameWithConflictingImport() {
        assertNull(doTest("import org.testng.Test\n\nval c = org.junit.Test()", "org.junit.Test"))
    }

    @Test
    fun testUserType() {
        assertTrue(doTest("import org.junit.Test\nclass MyTest : Test()", "Test()")!!)
    }

    @Test
    fun testUserTypeQualified() {
        assertNull(doTest("class MyTest : org.junit.Test()", "Test()"))
    }

    private fun doTest(fileText: String, marker: String = "@Test"): Boolean? {
        val resolver = PsiBasedClassResolver("org.junit.Test")
        resolver.addConflict("org.testng.Test")
        val canBeTargetReference = runReadAction {
            val file = PsiFileFactory.getInstance(myFixture.project).createFileFromText("foo.kt", KotlinFileType.INSTANCE, fileText) as KtFile
            val index = fileText.indexOf(marker)
            val ref = file.findElementAt(index + marker.indexOf("Test"))!!.getParentOfType<KtSimpleNameExpression>(false)!!
            resolver.canBeTargetReference(ref)
        }
        canBeTargetReference.ifSure { return it }
        return null
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture()
    }
}
