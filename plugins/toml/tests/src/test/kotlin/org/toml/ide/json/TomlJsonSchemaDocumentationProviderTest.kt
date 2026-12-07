package org.toml.ide.json

import com.intellij.codeInsight.documentation.DocumentationManager
import com.intellij.lang.documentation.DocumentationProvider
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.toml.InlineFile

@TestApplication
class TomlSchemaDocumentationProviderTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture).withTomlJsonSchema()

    @Test
    fun `test doc from table header`(): Unit = doTest("""
        [package<caret>]
    """, """
        <div class='definition'><pre>package: object</pre></div><div class='content'>Package definition<br/>Defines a package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test quick doc from table header`(): Unit = doTest("""
        [package<caret>]
    """, """
        <b>package</b>: object<br/>Package definition
    """, TomlJsonSchemaDocumentationProvider::getQuickNavigateInfo)

    @Test
    fun `test doc from first segment in table header`(): Unit = doTest("""
        [<caret>package.authors]
    """, """
        <div class='definition'><pre>package: object</pre></div><div class='content'>Package definition<br/>Defines a package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc from last segment in table header`(): Unit = doTest("""
        [package.authors<caret>]
    """, """
        <div class='definition'><pre>authors: array</pre></div><div class='content'>Package<br/>Lists people or organizations that are considered the &quot;authors&quot; of the package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc from first segment in the middle of table header`(): Unit = doTest("""
        [package<caret>.authors]
    """, """
        <div class='definition'><pre>package: object</pre></div><div class='content'>Package definition<br/>Defines a package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc from last segment in the middle of table header`(): Unit = doTest("""
        [package.<caret>authors]
    """, """
        <div class='definition'><pre>authors: array</pre></div><div class='content'>Package<br/>Lists people or organizations that are considered the &quot;authors&quot; of the package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc from key`(): Unit = doTest("""
        [package]
        name<caret> = "foo"
    """, """
        <div class='definition'><pre>name: string</pre></div><div class='content'>Package name<br/>An identifier used to refer to the package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc for first key segment`(): Unit = doTest("""
        <caret>package.name = "foo"
    """, """
        <div class='definition'><pre>package: object</pre></div><div class='content'>Package definition<br/>Defines a package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc for last key segment`(): Unit = doTest("""
        package.name<caret> = "foo"
    """, """
        <div class='definition'><pre>name: string</pre></div><div class='content'>Package name<br/>An identifier used to refer to the package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc for first key segment in the middle`(): Unit = doTest("""
        package<caret>.name = "foo"
    """, """
        <div class='definition'><pre>package: object</pre></div><div class='content'>Package definition<br/>Defines a package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc for last key segment in the middle`(): Unit = doTest("""
        package.<caret>name = "foo"
    """, """
        <div class='definition'><pre>name: string</pre></div><div class='content'>Package name<br/>An identifier used to refer to the package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    @Test
    fun `test doc for inline table key`(): Unit = doTest("""
        package = { name<caret> = "foo" }
    """, """
        <div class='definition'><pre>name: string</pre></div><div class='content'>Package name<br/>An identifier used to refer to the package</div>
    """, TomlJsonSchemaDocumentationProvider::generateDoc)

    fun doTest(
        @Language("TOML") text: String,
        @Language("HTML") expected: String?,
        block: TomlJsonSchemaDocumentationProvider.(PsiElement, PsiElement?) -> String?
    ) {
        myFixture.InlineFile(text, "Cargo.toml")

        val actual = runReadActionBlocking {
            val element = DocumentationManager.getInstance(myFixture.project)
                .findTargetElement(myFixture.editor, myFixture.file, myFixture.elementAtCaret)!!
            val originalElement = myFixture.file.findElementAt(element.textOffset)!!

            val provider = DocumentationProvider.EP_NAME.findExtensionOrFail(TomlJsonSchemaDocumentationProvider::class.java)
            provider.block(originalElement, null)?.trim()
        }
        if (expected == null) {
            assertNull(actual) { "Expected null, got `$actual`" }
        } else {
            assertNotNull(actual) { "Expected not null result" }
            assertEquals(expected.trimIndent(), actual)
        }
    }
}