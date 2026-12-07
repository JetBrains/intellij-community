package org.toml.ide.json

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test
import org.toml.ide.completion.TomlCompletionFixture

@TestApplication
class TomlJsonSchemaCompletionFileFilterTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture).withTomlJsonSchema()
    private val completion: TomlCompletionFixture get() = TomlCompletionFixture(myFixture, "Cargo.toml")

    @Test
    fun `test no completion for file when filtered out`() {
        ExtensionTestUtil.maskExtensions(
            TomlJsonSchemaCompletionFileFilter.EP_NAME, listOf(TestFileFilterExclude()), myFixture.testRootDisposable
        )

        completion.checkNotContainsCompletions("""
            <caret>
        """)
    }

    @Test
    fun `test complete if filter is not valid for this file`() {
        ExtensionTestUtil.maskExtensions(
            TomlJsonSchemaCompletionFileFilter.EP_NAME, listOf(TestFileFilterDoNotExclude()), myFixture.testRootDisposable
        )

        completion.checkContainsCompletion(setOf("dependencies"), """
            dep<caret>
        """)
    }
}

private class TestFileFilterExclude: TomlJsonSchemaCompletionFileFilter {
    override fun shouldCompleteInFile(file: PsiFile): Boolean {
        return file.name != "Cargo.toml"
    }
}

private class TestFileFilterDoNotExclude: TomlJsonSchemaCompletionFileFilter {
    override fun shouldCompleteInFile(file: PsiFile): Boolean {
        return file.name != "Foo.toml"
    }
}