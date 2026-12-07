package org.toml.ide.resolve

import com.intellij.openapi.paths.WebReference
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.toml.InlineFile

@TestApplication
class TomlWebReferenceProviderTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    @Test
    fun `test reference in top level key`(): Unit = checkUrlReference("""
        key = "<caret>http://localhost:8080"
    """, "http://localhost:8080")

    @Test
    fun `test reference in table`(): Unit = checkUrlReference("""
        [package]
        homepage = '<caret>http://localhost:8080'
    """, "http://localhost:8080")

    @Test
    fun `test reference in inline table`(): Unit = checkUrlReference("""
        [dependencies]
        foo = { git = "<caret>https://github.com/foo/bar" }
    """, "https://github.com/foo/bar")

    @Test
    fun `test escaped value`(): Unit = checkUrlReference("""
        key = "<caret>https://github\u002Ecom/foo/bar"    
    """, "https://github.com/foo/bar")

    @Test
    fun `test not url 1`(): Unit = checkNoUrlReference("""
        not-url = "http : // local"        
    """)

    @Test
    fun `test not url 2`(): Unit = checkNoUrlReference("""
        regular-data = "some://not-url" 
    """)

    private fun checkUrlReference(@Language("TOML") code: String, url: String) {
        myFixture.InlineFile(code, "example.toml")
        val reference = myFixture.getReferenceAtCaretPosition()
        assertInstanceOf(WebReference::class.java, reference)
        assertEquals(url, (reference as WebReference).url)
    }

    private fun checkNoUrlReference(@Language("TOML") code: String) {
        myFixture.InlineFile(code, "example.toml")
        assertNull(myFixture.getReferenceAtCaretPosition())
    }
}
