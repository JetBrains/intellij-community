/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.lang.psi

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.toml.InlineFile
import kotlin.reflect.KClass

@TestApplication
class TomlVisitorTest {
    private val projectFixture = codeInsightProjectFixture()
    private val myFixture by codeInsightFixture(projectFixture)

    @Test
    fun `test visit key segment`(): Unit = doTest<TomlKeySegment>("""
        <caret>a = 5
    """)

    @Test
    fun `test visit key`(): Unit = doTest<TomlKey>("""
        <caret>a = 5
    """)

    @Test
    fun `test visit literal`(): Unit = doTest<TomlLiteral>("""
        a = <caret>5
    """, TomlValue::class)

    @Test
    fun `test visit key value`(): Unit = doTest<TomlKeyValue>("""
        <caret>a = 5
    """)

    @Test
    fun `test visit array`(): Unit = doTest<TomlArray>("""
        a = <caret>[5]
    """, TomlValue::class)

    @Test
    fun `test visit table`(): Unit = doTest<TomlTable>("""
        <caret>[foo]
    """, TomlKeyValueOwner::class)

    @Test
    fun `test visit table header`(): Unit = doTest<TomlTableHeader>("""
        [<caret>foo]
    """)

    @Test
    fun `test visit inline table`(): Unit = doTest<TomlInlineTable>("""
        a = { b = <caret>5 }
    """, TomlKeyValueOwner::class)

    @Test
    fun `test visit array table`(): Unit = doTest<TomlArrayTable>("""
        [[<caret>foo]]
    """, TomlKeyValueOwner::class)

    private inline fun <reified T: TomlElement> doTest(
        @Language("TOML") code: String,
        vararg additionalVisits: KClass<out TomlElement>
    ) {
        myFixture.InlineFile(code)
        val element = runReadActionBlocking { myFixture.file.findElementAt(myFixture.caretOffset)!!.parentOfType<T>(true)!! }

        val visits = mutableListOf<KClass<out TomlElement>>()
        val visitor = object : TomlVisitor() {
            override fun visitElement(element: TomlElement) {
                visits.add(TomlElement::class)
                super.visitElement(element)
            }

            override fun visitValue(element: TomlValue) {
                visits.add(TomlValue::class)
                super.visitValue(element)
            }

            override fun visitKeyValue(element: TomlKeyValue) {
                visits.add(TomlKeyValue::class)
                super.visitKeyValue(element)
            }

            override fun visitKeySegment(element: TomlKeySegment) {
                visits.add(TomlKeySegment::class)
                super.visitKeySegment(element)
            }

            override fun visitKey(element: TomlKey) {
                visits.add(TomlKey::class)
                super.visitKey(element)
            }

            override fun visitLiteral(element: TomlLiteral) {
                visits.add(TomlLiteral::class)
                super.visitLiteral(element)
            }

            override fun visitKeyValueOwner(element: TomlKeyValueOwner) {
                visits.add(TomlKeyValueOwner::class)
                super.visitKeyValueOwner(element)
            }

            override fun visitArray(element: TomlArray) {
                visits.add(TomlArray::class)
                super.visitArray(element)
            }

            override fun visitTable(element: TomlTable) {
                visits.add(TomlTable::class)
                super.visitTable(element)
            }

            override fun visitTableHeader(element: TomlTableHeader) {
                visits.add(TomlTableHeader::class)
                super.visitTableHeader(element)
            }

            override fun visitInlineTable(element: TomlInlineTable) {
                visits.add(TomlInlineTable::class)
                super.visitInlineTable(element)
            }

            override fun visitArrayTable(element: TomlArrayTable) {
                visits.add(TomlArrayTable::class)
                super.visitArrayTable(element)
            }
        }
        runReadActionBlocking { element.accept(visitor) }
        assertEquals(listOf(T::class, *additionalVisits, TomlElement::class), visits)
    }
}
