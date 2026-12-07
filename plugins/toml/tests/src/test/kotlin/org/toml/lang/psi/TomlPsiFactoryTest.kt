/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.lang.psi

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class TomlPsiFactoryTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    private val factory: TomlPsiFactory get() = TomlPsiFactory(myFixture.project)

    @Test
    fun `test create literal`(): Unit = runReadActionBlocking {
        val literal = factory.createLiteral("\"value\"")
        assertEquals("\"value\"", literal.text)
    }

    @Test
    fun `test create key segment`(): Unit = runReadActionBlocking {
        val keySegment = factory.createKeySegment("segment")
        assertEquals("segment", keySegment.name)
    }

    @Test
    fun `test create key`(): Unit = runReadActionBlocking {
        val key = factory.createKey("key")
        assertEquals("key", key.text)
    }

    @Test
    fun `test create key value 1`(): Unit = runReadActionBlocking {
        val keyValue = factory.createKeyValue("key")
        assertEquals("key", keyValue.key.text)
    }

    @Test
    fun `test create key value 2`(): Unit = runReadActionBlocking {
        val keyValue = factory.createKeyValue("key", "\"value\"")
        assertEquals("key", keyValue.key.text)
        assertEquals("\"value\"", keyValue.value!!.text)
    }

    @Test
    fun `test create table`(): Unit = runReadActionBlocking {
        val table = factory.createTable("key1.key2")
        assertEquals("[key1.key2]", table.text)
    }

    @Test
    fun `test create table header`(): Unit = runReadActionBlocking {
        val tableHeader = factory.createTableHeader("key1.key2")
        assertEquals("[key1.key2]", tableHeader.text)
        assertEquals(listOf("key1", "key2"), tableHeader.key?.segments.orEmpty().map { it.text })
    }

    @Test
    fun `test create array`(): Unit = runReadActionBlocking {
        val array = factory.createArray("1, [2], [[3]]")
        assertEquals("[1, [2], [[3]]]", array.text)
        assertEquals(listOf("1", "[2]", "[[3]]"), array.elements.map { it.text })
    }

    @Test
    fun `test create inline table`(): Unit = runReadActionBlocking {
        val inlineTable = factory.createInlineTable("key = \"value\"")
        assertEquals("{key = \"value\"}", inlineTable.text)
    }
}
