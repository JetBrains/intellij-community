/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.ide.json

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test
import org.toml.ide.completion.TomlCompletionFixture

@TestApplication
class TomlJsonSchemaKeyCompletionTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture).withTomlJsonSchema()
    private val completion: TomlCompletionFixture get() = TomlCompletionFixture(myFixture, "Cargo.toml")

    @Test
    fun `test top level completion`(): Unit = completion.checkContainsCompletion(setOf("package", "dependencies"), """
        <caret>
    """)

    @Test
    fun `test completion inside table`(): Unit = completion.checkContainsCompletion(setOf("name", "version", "authors", "edition"), """
        [package]
        <caret>
    """)

    @Test
    fun `test single completion`(): Unit = completion.checkContainsCompletion(setOf("package"), """
        [packa<caret>]
        <caret>
    """)

    @Test
    fun `test completion inside array table`(): Unit = completion.checkContainsCompletion(setOf("name", "path"), """
        [[bin]]
        <caret>
    """)

    @Test
    fun `test completion in key segments`(): Unit = completion.checkContainsCompletion(setOf("name", "version", "authors", "edition"), """
        package.<caret>
    """)

    @Test
    fun `test completion in table header`(): Unit = completion.checkContainsCompletion(setOf("authors"), """
        [package.<caret>]
    """)

    @Test
    fun `test no completion of literals in table key`(): Unit = completion.checkNotContainsCompletion(setOf("name", "version", "edition"), """
        [package.<caret>]
    """)

    @Test
    fun `test completion in table key`(): Unit = completion.checkContainsCompletion(setOf("dependencies", "package"), """
        [<caret>]
    """)

    @Test
    fun `test completion in array key`(): Unit = completion.checkContainsCompletion(setOf("bin"), """
        [[<caret>]]
    """)

    @Test
    fun `test completion inside inline tables`(): Unit = completion.checkContainsCompletion(setOf("name", "version", "authors", "edition"), """
        package = { <caret> }
    """)

    @Test
    fun `test completion inside inline array`(): Unit =  completion.checkContainsCompletion(setOf("name", "path"), """
        bin = [{<caret>}]
    """)

    @Test
    fun `test completion in variable path`(): Unit = completion.checkContainsCompletion(setOf("version", "features"), """
        [dependencies]
        foo = { <caret> }
    """)

    @Test
    fun `test key segment completion`(): Unit = completion.checkContainsCompletion(setOf("version", "features"), """
        target.'cfg(unix)'.dependencies.rocket.<caret>
    """)

    @Test
    fun `test mixed nested tables completion`(): Unit = completion.checkContainsCompletion(setOf("d"), """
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
        <caret>
    """)
}