package org.toml.ide.json

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class TomlJsonFindPositionTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    @Test
    fun `test empty`() {
        myFixture.configureByText("example.toml", "")
        assertElementPosition(myFixture.file, "/")
    }

    @Test
    fun `test single segment key`(): Unit = assertPosition("""
        foo<caret> = 1
    """, "/foo")

    @Test
    fun `test multiple segment key`(): Unit = assertPosition("""
        foo.bar<caret> = 1
    """, "/foo/bar")

    @Test
    fun `test key segment caret in the middle`(): Unit = assertPosition("""
        foo<caret>.bar = 1
    """, "/foo")

    @Test
    fun `test value`(): Unit = assertPosition("""
        foo = 1<caret>
    """, "/foo")

    @Test
    fun `test value with multiple key segments`(): Unit = assertPosition("""
        foo.bar = 1<caret>
    """, "/foo/bar")

    @Test
    fun `test table header`(): Unit = assertPosition("""
        [foo<caret>]
    """, "/foo")

    @Test
    fun `test inside table header`(): Unit = assertPosition("""
        [foo<caret>]
    """, "/foo")

    @Test
    fun `test multiple segments inside table header`(): Unit = assertPosition("""
        [foo.bar<caret>]
    """, "/foo/bar")

    @Test
    fun `test in middle multiple segments inside table header`(): Unit = assertPosition("""
        [foo<caret>.bar]
    """, "/foo")

    @Test
    fun `test value in table`(): Unit = assertPosition("""
        [foo]
        bar = 1<caret>
    """, "/foo/bar")

    @Test
    fun `test value in array table`(): Unit = assertPosition("""
        [[foo]]
        bar = 1<caret>
    """, "/foo/0/bar")

    @Test
    fun `test inline table value`(): Unit = assertPosition("""
        foo.bar = { baz = { qux = 1<caret>} }
    """, "/foo/bar/baz/qux")

    @Test
    fun `test inline array value`(): Unit = assertPosition("""
        foo.bar = [1, 2, 3<caret>, 4]
    """, "/foo/bar/2")

    @Test
    fun `test inline table and array value`(): Unit = assertPosition("""
        foo.bar = { baz = [ 1, 2, 3, 4, { qux = 1<caret>} } }
    """, "/foo/bar/baz/4/qux")

    @Test
    fun `test value with multiple array tables`(): Unit = assertPosition("""
        [[foo]]
        
        [[foo]]
        bar = 1<caret>
        
        [[foo]]
    """, "/foo/1/bar")

    @Test
    fun `test inline array`(): Unit = assertPosition("""
        [[foo]]
        
        [[foo]]
        bar = 1<caret>
        
        [[foo]]
    """, "/foo/1/bar")

    @Test
    fun `test nested tables in array`(): Unit = assertPosition("""
        [[fruits]]
        name = "apple"
        
        [fruits.physical]  # subtable
        color = "red"
        shape = "round"
        
        [[fruits.varieties]]  # nested array of tables
        name = "red delicious"<caret>
        
        [[fruits.varieties]]
        name = "granny smith"
    """, "/fruits/0/varieties/0/name")

    @Test
    fun `test nested tables in array multiple`(): Unit = assertPosition("""
        [[fruits]]
          
        [[fruits]]
        name = "banana"
          
        [[fruits.varieties]]
        name = "plantain"
          
        [[fruits]]
        name = "apple"
          
        [fruits.physical]  # subtable
        color = "red"
        shape = "round"
        
        [[fruits.varieties]]  # nested array of tables
        name = "red delicious"
        
        [[fruits.varieties]]
        name = "granny smith"<caret>
    """, "/fruits/2/varieties/1/name")

    @Test
    fun `test mixed at one level nested array tables`(): Unit = assertPosition("""
        [fruits]
        
        [[fruits.foo]]
        name = "foo_0"
        
        [[fruits.bar]]
        name = "bar_0"
        
        [[fruits.foo]]
        name = "foo_1"
        
        [[fruits.bar]]
        name = "bar_1"<caret>
    """, "/fruits/bar/1/name")

    @Test
    fun `test mixed nested array tables`(): Unit = assertPosition("""
        [foo]
        a = 0
        
        [[foo.bar]]
        c = 0
        
        [[foo.baz]]
        b = 0
        
        [[foo.bar.qux]]
        d = 0
        
        [[foo.baz]]
        b = 1
        
        [[foo.bar.qux]]
        d = 1<caret>
    """, "/foo/bar/0/qux/1/d")

    private fun assertPosition(@Language("TOML") code: String, expectedPosition: String) {
        myFixture.configureByText("example.toml", code.trimIndent())
        val element = runReadActionBlocking {
            val caretOffset = myFixture.caretOffset - 1
            myFixture.file.findElementAt(caretOffset)!!
        }
        assertElementPosition(element, expectedPosition)
    }

    private fun assertElementPosition(element: PsiElement, expectedPosition: String) {
        val position = runReadActionBlocking { TomlJsonPsiWalker.findPosition(element, true) }
        assertEquals(expectedPosition, position.toJsonPointer())
    }
}