package org.toml.ide.json

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionContributorEP
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.registerExtension
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.toml.ide.completion.TomlCompletionFixture
import org.toml.ide.json.TomlJsonSchemaValueCompletionTest.TestCompletionContributor.Companion.TEST_COMPLETION_VARIANT
import org.toml.lang.TomlLanguage

@TestApplication
class TomlJsonSchemaValueCompletionTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture).withTomlJsonSchema()
    private val completion: TomlCompletionFixture get() = TomlCompletionFixture(myFixture, "Cargo.toml")

    @Test
    fun `test enum variants`(): Unit = completion.checkContainsCompletion(setOf("\"2015\"", "\"2018\"", "\"2021\""), """
        [package]
        edition = <caret>
    """)

    @Test
    fun `test variants inside array table`(): Unit = completion.checkContainsCompletion(setOf("\"\""), """
        [[bin]]
        name = <caret>
    """)

    @Test
    fun `test string literal inside literal variants 1`(): Unit = completion.checkNotContainsCompletion(setOf("\"\"", "{}", "[]"), """
        [package]
        name = "<caret>"
    """)

    @Test
    fun `test string literal inside literal variants 2`(): Unit = completion.checkNotContainsCompletion(setOf("\"\"", "{}", "[]"), """
        bar = '<caret>'
    """)

    @Test
    fun `test string literal inside literal variants 3`(): Unit = completion.checkNotContainsCompletion(setOf("\"\"", "{}", "[]"), """
        baz = "<caret>"
    """)

    @Test
    fun `test boolean value variants`(): Unit = completion.checkContainsCompletion(setOf("true", "false"), """
        [[bin]]
        test = <caret>
    """)

    // TODO: Support value completion in inline tables
    @Test
    fun `test variants inside inline table`() {
        assertThrows(IllegalStateException::class.java) {
            completion.checkContainsCompletion(setOf("\"\""), """
                package = { name = <caret> } 
            """)
        }
    }

    @Test
    fun `test inside inside inline array`() {
        assertThrows(IllegalStateException::class.java) {
            completion.checkContainsCompletion(setOf("{}"), """
            bin = [<caret>]
        """)
        }
    }

    @Test
    fun `test variants inside inline array and table`() {
        assertThrows(IllegalStateException::class.java) {
            completion.checkContainsCompletion(setOf("\"\""), """
                bin = [{ name = <caret> }]
            """)
        }
    }

    @Test
    fun `test enum string value completion in literal`(): Unit = completion.doSingleCompletion("""
        [package]
        edition = "21<caret>"
    """, """
        [package]
        edition = "2021<caret>"
    """)

    @Test
    fun `test enum string value completion`(): Unit = completion.doSingleCompletion("""
        [package]
        edition = 21<caret>
    """, """
        [package]
        edition = "2021"<caret>
    """)

    @Test
    fun `test array completion`(): Unit = completion.doSingleCompletion("""
        [package]
        authors = <caret>
    """, """
        [package]
        authors = [<caret>]
    """)

    @Test
    fun `test inline table completion`(): Unit = completion.doSingleCompletion("""
        [dependencies]
        foo = <caret>
    """, """
        [dependencies]
        foo = {<caret>}
    """)

    @Test
    fun `test string literal completion`(): Unit = completion.doSingleCompletion("""
        [package]
        name = <caret>
    """, """
        [package]
        name = "<caret>"
    """)

    @Test
    fun `test number enum variants`(): Unit = completion.checkContainsCompletion(setOf("1", "2"), """
        [foo]
        number-enum = <caret>
    """)

    @Test
    fun `test ordering`() {
        val completionContributorEP = CompletionContributorEP(
            TomlLanguage.id,
            TestCompletionContributor::class.java.name,
            DefaultPluginDescriptor("testTomlPluginDescriptor")
        )

        ApplicationManager.getApplication().registerExtension(
            CompletionContributor.EP, completionContributorEP, myFixture.testRootDisposable
        )
        completion.checkCompletionList(listOf(TEST_COMPLETION_VARIANT, "\"\""), """
            [package]
            name = <caret>    
        """)
    }

    private class TestCompletionContributor : CompletionContributor() {
        override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
            result.addElement(LookupElementBuilder.create(TEST_COMPLETION_VARIANT))
        }

        companion object {
            const val TEST_COMPLETION_VARIANT = "testCompletionVariant"
        }
    }
}