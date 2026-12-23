// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json

import com.intellij.json.psi.JsonArray
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.json.psi.JsonProperty
import com.intellij.json.syntax.JsonLazyParsing
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.impl.source.tree.LazyParseableElement
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.ChildrenReparseTestSupport.Companion.LEAF
import com.intellij.testFramework.ChildrenReparseTestSupport.Companion.OTHER
import com.intellij.testFramework.ChildrenReparseTestSupport.Companion.RANGE
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * A change in a JSON object or array reparses only the items between two safe points of the parser.
 * See `JsonLazyContainerElementType` in `JsonElementFactory` and `object_content` in `json.bnf`.
 * Each case changes the text one step at a time, with a commit after each step, through [ChildrenReparseTestSupport].
 * The kind `R` marks a range reparse, `L` a leaf reparse, and `.` another reparse.
 */
@TestApplication
class JsonChildrenReparseTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val support: ChildrenReparseTestSupport by lazy {
    ChildrenReparseTestSupport(
      project = myFixture.project,
      open = { text, fileName -> myFixture.configureByText(fileName, text); myFixture.file },
      editor = { myFixture.editor },
      defaultFileName = "a.json",
      // The checks of these tests do not tell a node reparse from the full reparse.
      nodeKind = { if (it is LeafElement) LEAF else OTHER },
    )
  }

  /** The support of the brute-force cases: a file with a document and no editor, which is faster to open than a file of the fixture. */
  private val bruteForceSupport: ChildrenReparseTestSupport by lazy {
    ChildrenReparseTestSupport(
      project = myFixture.project,
      open = { text, fileName -> ChildrenReparseTestSupport.createFileWithDocument(myFixture.project, fileName, text) },
      editor = { error("the brute force needs no editor") },
      defaultFileName = "a.json",
      nodeKind = { if (it is LeafElement) LEAF else OTHER },
    )
  }

  /** Only the lazy object and array types reparse a range of children. */
  @BeforeEach
  fun assumeLazyParsing() {
    assumeTrue(JsonLazyParsing, "lazy parsing is off")
  }

  @Test
  fun testNewPropertyAtALineEndOfAFlatObject() = onEdt {
    val file = configure("{\n  \"a\": 1,<caret>\n  \"b\": 2,\n  \"c\": 3\n}")
    val a = property(file, "a")
    val b = property(file, "b")
    val c = property(file, "c")
    // After `"k":`, the value takes the key `"b"`, and the parser recovers at `2`. A property after a recovery is no old safe point.
    // So the range of the next char ends at `"c"`, where the new parse stops too.
    support.checkTyping(file, "\"k\": 1,", "RLLRRRR")
    assertSame(a, property(file, "a"), "the PSI of the property before the change")
    assertSame(b, property(file, "b"), "the PSI of the property after the change")
    assertSame(c, property(file, "c"), "the PSI of the second property after the change")
  }

  @Test
  fun testDoubledCommaThenANewProperty() = onEdt {
    // The states of the sequence: `"b",,`, then `"b",,"a",`, then `"b",,"a":,` and `"b",,"a": 2,`.
    // A quote in a line with more quotes changes the tokens up to the line end, so each property has its own line.
    val file = configure("{\n  \"x\": 0,\n  \"a\": \"b\"<caret>,\n  \"c\": \"d\",\n  \"e\": \"f\"\n}")
    val e = property(file, "e")
    support.checkTyping(file, ",\"a\": 2", "RRLRRRR")
    assertSame(e, property(file, "e"), "the PSI of the last property")
  }

  @Test
  fun testNewPropertyAfterTheComma() = onEdt {
    // `"x" "c"` is a property without a colon, and `"x": "c": "d"` takes the next key as the value.
    val file = configure("{\n  \"a\": \"b\",<caret>\n  \"c\": \"d\",\n  \"e\": \"f\",\n  \"g\": \"h\"\n}")
    val g = property(file, "g")
    support.checkTyping(file, " \"x\"", "RRLL")
    // The value takes the next key. The old property `"c"` follows no comma, so it is no old safe point, and the range ends at `"e"`.
    support.checkTyping(file, ":", "R")
    support.checkTyping(file, " 1,", "RRR")
    assertSame(g, property(file, "g"), "the PSI of the last property")
  }

  @Test
  fun testDeletedCommaBetweenTwoProperties() = onEdt {
    val file = configure("{\"a\": 1<caret>, \"b\": 2, \"c\": 3}")
    assertEquals(RANGE, support.checkStep(file) { it.deleteString(myFixture.caretOffset, myFixture.caretOffset + 1) })
  }

  /** The change deletes the items from one safe point up to the next safe point, so the range gets no new child. */
  @Test
  fun testDeletedItemsUpToTheNextItem() = onEdt {
    val file = configure("{\n  \"a\": 1,\n  \"b\": 2,\n  \"c\": 3,\n  \"d\": 4\n}")
    val d = property(file, "d")
    val start = file.text.indexOf("\"b\"")
    val end = file.text.indexOf("\"d\"")
    assertEquals(RANGE, support.checkStep(file) { it.deleteString(start, end) })
    assertEquals("{\n  \"a\": 1,\n  \"d\": 4\n}", file.text)
    assertSame(d, property(file, "d"), "the PSI of the property after the change")
  }

  /** A new char in a key or a number is a leaf reparse, so the case turns the leaf reparse off. */
  @Test
  @RegistryKey("json.reparse.leaves", "false")
  fun testChangeInTheFirstAndTheLastItem() = onEdt {
    val file = configure("{\"a<caret>\": 1, \"b\": 2}")
    support.checkTyping(file, "x", "R")
    val end = file.text.indexOf("2") + 1
    assertEquals(RANGE, support.checkStep(file) { it.insertString(end, "3") })
  }

  @Test
  fun testNewElementInAFlatArray() = onEdt {
    val file = configure("[\n  1,<caret>\n  2\n]")
    support.checkTyping(file, " 3,", "RRR")
    assertEquals(3, (file.topLevelValue as JsonArray).valueList.size)
  }

  @Test
  fun testNewSiblingAfterTheLastProperty() = onEdt {
    val file = configure("{\"a\": 1, \"b\": 2<caret>\n}\n")
    support.checkTyping(file, ",", "R")
    support.checkTyping(file, " \"c\": 3", "RRLLRRR")
    assertEquals(3, (file.topLevelValue as JsonObject).propertyList.size)
  }

  @Test
  fun testNewPropertyBeforeTheFirstProperty() = onEdt {
    // The leaf before the change is the whitespace after `{`, so no item is before the change. The range starts at `{`.
    // A quoted key would align the diff on the quote of the old first key, and the change would start inside that key.
    val file = configure("{\n  <caret>a: 1,\n  b: 2\n}", "a.json5")
    val a = property(file, "a")
    val b = property(file, "b")
    assertEquals(RANGE, support.checkStep(file) { it.insertString(myFixture.caretOffset, "x: 0,\n  ") })
    assertEquals(listOf("x", "a", "b"), (file.topLevelValue as JsonObject).propertyList.map { it.name })
    assertSame(a, property(file, "a"), "the PSI of the old first property")
    assertSame(b, property(file, "b"), "the PSI of the last property")
  }

  @Test
  fun testNewElementTypedRightAfterTheOpeningBracket() = onEdt {
    val file = configure("[<caret>1, 2, 3]")
    support.checkTyping(file, "0, ", ".RR")
    assertEquals(listOf("0", "1", "2", "3"), (file.topLevelValue as JsonArray).valueList.map { it.text })
  }

  @Test
  fun testDeletedOpeningBraceReparsesTheFile() = onEdt {
    // The leaf before a change at the start of the object is the brace itself. A range of children cannot remove it.
    val file = configure("{\"a\": 1, \"b\": 2}")
    assertEquals(OTHER, support.checkStep(file) { it.deleteString(0, 1) })
  }

  @Test
  fun testColonAfterTheOpeningBracketMakesLeftoversAndReparsesTheNode() = onEdt {
    // The item loop stops at the colon, so every value after it is a leftover. A leftover of an array has the type of an item.
    // The parser declares no safe point at a leftover, so the range reparse refuses, and the node reparse gives the tree of a full parse.
    val file = configure("[<caret>{\"a\": 1}, {\"b\": 2}, 3]")
    support.checkTyping(file, ":", ".")
  }

  @Test
  fun testNewPropertyBeforeTheClosingBrace() = onEdt {
    // The closing brace is an item by its shape, and the parser declares a safe point at it, so the range ends there.
    val file = configure("{\"a\": 1, \"b\": 2, \"c\": 3<caret>}")
    val a = property(file, "a")
    assertEquals(RANGE, support.checkStep(file) { it.insertString(myFixture.caretOffset, ", \"x\": 0") })
    assertEquals(listOf("a", "b", "c", "x"), (file.topLevelValue as JsonObject).propertyList.map { it.name })
    assertSame(a, property(file, "a"), "the PSI of the first property")
  }

  /**
   * A range reparse keeps the comma before its range as the lookup hint of the next commit.
   * The second change is before that comma, so the walk back from the hint finds the comma after `1` as the leaf before the change.
   * The leaf starts at the offset of the walk, and a unit test logs an error when the walk finds another leaf than the lookup from the file.
   */
  @Test
  fun testChangeBeforeTheLastRangeFindsTheLeafByAWalkBack() = onEdt {
    val file = configure("[1,2,3,4,5,6]")
    assertEquals(RANGE, support.checkStep(file) { it.insertString(file.text.indexOf("5"), "9,") })
    assertEquals(RANGE, support.checkStep(file) { it.insertString(file.text.indexOf("2"), "8,") })
    assertEquals("[1,8,2,3,4,9,5,6]", file.text)
  }

  @Test
  fun testNewElementTypedBeforeTheClosingBracket() = onEdt {
    val file = configure("[1, 2, 3<caret>]")
    support.checkTyping(file, ", 4", "RRR")
    assertEquals(4, (file.topLevelValue as JsonArray).valueList.size)
  }

  @Test
  fun testClosingBraceInAValueReparsesTheFile() = onEdt {
    val file = configure("{\"a\": \"x\", \"b\": 1<caret>, \"c\": 2}")
    support.checkTyping(file, "}", ".")
  }

  /**
   * The line comment runs to the end of the file, so the object has no closing brace.
   * The parser reports the missing brace only when no error is before it in the object. The change adds such an error.
   * The range reparse would keep the old error at the end, so the object has no safe point, and the node reparse runs.
   */
  @Test
  fun testChangeInAnObjectThatALineCommentEnds() = onEdt {
    val file = configure("{key: 'v', n: +Infinity, h: 0x1F, // c, \\b\"}", "a.json5")
    val start = file.text.indexOf("n: +I")
    assertEquals(OTHER, support.checkStep(file) { it.replaceString(start, start + "n: +I".length, "*/") })
    assertEquals("{key: 'v', */nfinity, h: 0x1F, // c, \\b\"}", file.text)
  }

  @Test
  fun testChangeInAnArrayThatALineCommentEnds() = onEdt {
    val file = configure("[1, +Infinity, 0x1F, // c, \\b\"]", "a.json5")
    val start = file.text.indexOf("+I")
    assertEquals(OTHER, support.checkStep(file) { it.replaceString(start, start + "+I".length, "*/") })
    assertEquals("[1, */nfinity, 0x1F, // c, \\b\"]", file.text)
  }

  @Test
  fun testNewNestedObjectValue() = onEdt {
    val file = configure("[\n  1,<caret>\n  2\n]")
    support.checkTyping(file, "{\"a\": 1},", "????????R")
    val nested = (file.topLevelValue as JsonArray).valueList[1]
    assertInstanceOf(JsonObject::class.java, nested)
    assertInstanceOf(LazyParseableElement::class.java, nested.node, "the nested object is a lazy node")
  }

  @Test
  fun testJson5IdentifierKeyAndCommentBetweenItems() = onEdt {
    val file = configure("{\n  a: 1, // c\n  b: 2,<caret>\n  /* d */ c: 3\n}", "a.json5")
    support.checkTyping(file, " e: 4,", "RRRRRR")
    assertEquals(4, (file.topLevelValue as JsonObject).propertyList.size)
  }

  @Test
  fun testPasteOfManyProperties() = onEdt {
    // The range gets more than 20 new children, so the diff replaces the root of the range.
    val file = configure("{\n  \"a\": 1,<caret>\n  \"b\": 2\n}")
    val pasted = (0 until 12).joinToString("") { "\n  \"k$it\": $it," }
    assertEquals(RANGE, support.checkStep(file) { it.insertString(myFixture.caretOffset, pasted) })
    assertEquals(14, (file.topLevelValue as JsonObject).propertyList.size)
  }

  @Test
  fun testPasteOfManyPropertiesInTheMiddleOfALargeObject() = onEdt {
    // The diff replaces the root of the range.
    // So each new child goes after the child before the range or after the new child before it.
    val file = configure(largeObjectText(LARGE_ENTRIES))
    val before = property(file, "key-0")
    val justBefore = property(file, "key-90")
    val justAfter = property(file, "key-102")
    val after = property(file, "key-${LARGE_ENTRIES - 1}")
    val offset = file.text.indexOf("\"key-100\"")
    val pasted = (0 until 30).joinToString("") { "\"new-$it\": $it,\n  " }
    assertEquals(RANGE, support.checkStep(file) { it.insertString(offset, pasted) })
    val keys = (file.topLevelValue as JsonObject).propertyList.map { it.name }
    val expectedKeys = (0 until 100).map { "key-$it" } + (0 until 30).map { "new-$it" } + (100 until LARGE_ENTRIES).map { "key-$it" }
    assertEquals(expectedKeys, keys)
    assertSame(before, property(file, "key-0"), "the PSI of the first property")
    assertSame(justBefore, property(file, "key-90"), "the PSI of a property before the range")
    assertSame(justAfter, property(file, "key-102"), "the PSI of a property after the range")
    assertSame(after, property(file, "key-${LARGE_ENTRIES - 1}"), "the PSI of the last property")
  }

  @Test
  fun testChangeOfMostItemsOfALargeObjectReparsesTheObject() = onEdt {
    // One commit changes the second item and the last but one item, so the range holds almost all items.
    val file = configure(largeObjectText(LARGE_ENTRIES))
    assertTrue(file.textLength >= 4096, "the object must be large: ${file.textLength}")
    val kind = support.checkStep(file) {
      it.insertString(file.text.indexOf("\"key-${LARGE_ENTRIES - 2}\"") + 1, "x")
      it.insertString(file.text.indexOf("\"key-1\"") + 1, "x")
    }
    assertEquals(OTHER, kind)
    assertEquals(LARGE_ENTRIES, (file.topLevelValue as JsonObject).propertyList.size)
  }

  /**
   * The values after the colon are leftovers without a safe point, so the range runs from `1` up to `]` and holds most children.
   * The paste adds more than 20 children. So the range reparse refuses, and the node reparse replaces the array in one change.
   */
  @Test
  fun testPasteIntoARangeOfMostChildrenReparsesTheNode() = onEdt {
    val file = configure("[1, <caret>: " + (2..12).joinToString(", ") + "]")
    val pasted = (0 until 10).joinToString("") { "$it, " }
    assertEquals(OTHER, support.checkStep(file) { it.insertString(myFixture.caretOffset, pasted) })
  }

  @Test
  fun testChangeOfFewItemsOfALargeObjectReparsesARange() = onEdt {
    val file = configure(largeObjectText(LARGE_ENTRIES))
    // A new char in a key is a leaf reparse, so the change is a new property between two old ones.
    val kind = support.checkStep(file) {
      it.insertString(file.text.indexOf("\"key-${LARGE_ENTRIES / 2}\""), "\"new\": 0,\n  ")
    }
    assertEquals(RANGE, kind)
  }

  /** The content rule gives items, so the range reparse refuses a too deep array, and the node reparse keeps its content flat. */
  @Test
  fun testChangeInATooDeepArrayReparsesTheNode() = onEdt {
    val file = configure(TOO_DEEP_ARRAY)
    assertEquals(OTHER, support.checkStep(file) { it.insertString(myFixture.caretOffset, " 3,") })
  }

  /**
   * The lazy parse keeps the content of an array with more than 500 parents flat, as raw tokens.
   * The node reparse parses the new array in a dummy holder, but it must count the parents of the old array.
   */
  @Test
  @RegistryKey("json.reparse.children", "false")
  fun testNodeReparseOfATooDeepArrayKeepsItsContentFlat() = onEdt {
    val file = configure(TOO_DEEP_ARRAY)
    assertEquals(OTHER, support.checkStep(file) { it.insertString(myFixture.caretOffset, " 3,") })
  }

  @Test
  @RegistryKey("json.reparse.children", "false")
  fun testRegistryKeyOffDisablesTheRangeReparse() = onEdt {
    val file = configure("{\n  \"a\": 1,<caret>\n  \"b\": 2\n}")
    support.checkTyping(file, "\"k\": 1,", ".LL....")
  }

  /**
   * Makes each one-char insertion and deletion in a few samples, with a commit after each.
   * Each tree must equal a new parse. Most changes must take the range reparse or the leaf reparse.
   */
  @Test
  fun testBruteForceOneCharChanges() = onEdt {
    val samples = listOf(
      "{\"a\": 1, \"b\": [1, 2, {\"x\": null}], \"c\": {\"d\": \"e\", \"f\": true}, \"g\": 3}" to "a.json",
      "[1, \"two\", [3, 4], {\"five\": 5}, 6]" to "a.json",
      "{\n  a: 1, // one\n  'b': [2,\n    3],\n  /* three */ c: {d: 4},\n}" to "a.json5",
    )
    val result = bruteForceSupport.bruteForce(samples, ",:\"'{}[]1x \n/")
    // The node reparse of a lazy object or array accepts a new text with a different brace nesting. It is older than the range reparse.
    result.assertNoProblem()
    val incremental = result.total - result.count(OTHER)
    assertTrue(incremental * 2 > result.total, "range and leaf reparses: $incremental of ${result.total}")
  }

  /**
   * `[2]` is no property, so the items of the object end there. `"b"`, `"c"`, `"d"` and `3` are leftover values without a safe point.
   * The replace of `"b"`, `"c"` and `"d"` with copies of the items of an array keeps the text.
   * The copies are items by their shape, but the parser declares no safe point at a leftover value.
   * So a change of `"c"` refuses the range reparse, and the node reparse gives the tree of a new parse.
   * A new char in a string is a leaf reparse, so the case turns the leaf reparse off.
   */
  @Test
  @RegistryKey("json.reparse.leaves", "false")
  fun testPsiCopyOfAnItemIntoTheLeftoversOfAnObject() = onEdt {
    val file = configure("[{\"a\": 1, [2], \"b\", \"c<caret>\", \"d\", 3}, [\"b\", \"c\", \"d\"]]")
    val top = file.topLevelValue as JsonArray
    val obj = top.valueList[0] as JsonObject
    val items = (top.valueList[1] as JsonArray).valueList

    WriteCommandAction.runWriteCommandAction(myFixture.project) {
      for (item in items) {
        // The PSI replace of JSON also fixes the commas and the format, so the test swaps the nodes and keeps the text.
        obj.node.replaceChild(obj.node.getChildren(null).single { it.text == item.text }, item.node.copyElement())
      }
      PsiDocumentManager.getInstance(myFixture.project).doPostponedOperationsAndUnblockDocument(myFixture.editor.document)
    }
    assertEquals("[{\"a\": 1, [2], \"b\", \"c\", \"d\", 3}, [\"b\", \"c\", \"d\"]]", file.text)

    support.checkTyping(file, "x", ".")
  }

  /**
   * Makes each one-char insertion and deletion in samples that start broken: with leftovers, stray commas and missing commas.
   * Each tree must equal a new parse. A wrong tree does not stop the loop, so the assertion lists all of them.
   */
  @Test
  fun testBruteForceOneCharChangesOfBrokenSamples() = onEdt {
    val samples = listOf(
      "[{\"a\": 1, [2], \"b\", 3}, {,\"c\": 4,, \"d\" 5 ] \"e\": 6}]",
      "[[1,, 2 3, }, 4], [, : 5]]",
      "{\"a\": {\"b\": 1 \"c\": [2 : 3]}, \"d\": [4, {5}]}",
    )
    val result = bruteForceSupport.bruteForce(samples, ",:\"{}[]1 ")
    result.assertNoProblem()
  }

  /**
   * Makes random scenarios of replacements of many chars and commits in valid and broken samples.
   * A replacement can paste a part of the text, so the steps also move whole items and brackets.
   * Each tree must equal a new parse, the event must give the old text, and the safe points must match the parser.
   * On the first problem, jetCheck shrinks the scenario and fails with its log.
   */
  @Test
  fun testRandomReplacements() = onEdt {
    val samples = listOf(
      "{\"a\": 1, \"b\": [1, 2, {\"x\": null}], \"c\": {\"d\": \"e\", \"f\": true}, \"g\": 3}" to "a.json",
      "[1, \"two\", [3, 4], {\"five\": 5}, 6]" to "a.json",
      "{\n  a: 1, // one\n  'b': [2,\n    3],\n  /* three */ c: {d: 4},\n}" to "a.json5",
      "[{\"a\": 1, [2], \"b\", 3}, {,\"c\": 4,, \"d\" 5 ] \"e\": 6}]" to "a.json",
      largeObjectText(30) to "a.json",
    )
    val result = bruteForceSupport.randomReplacements(samples, ",:\"'{}[]1x \n/")
    assertTrue(result.ranges > 0, "no range reparse: ${result.kinds}")
  }

  private fun configure(text: String, fileName: String = "a.json"): JsonFile = support.configure(text, fileName) as JsonFile

  private fun property(file: JsonFile, name: String): JsonProperty =
    (file.topLevelValue as JsonObject).findProperty(name)!!

  private fun onEdt(action: () -> Unit) {
    timeoutRunBlocking(timeout = 10.minutes) {
      withContext(Dispatchers.EDT) { action() }
    }
  }
}

/** One object with [entries] number properties, one per line, about 20 chars each. */
private fun largeObjectText(entries: Int): String = buildString {
  append("{\n")
  for (i in 0 until entries) {
    append("  \"key-$i\": $i")
    append(if (i < entries - 1) ",\n" else "\n")
  }
  append("}\n")
}

/** The innermost array has 501 parents, so its content is flat, see `isContainerTooDeep`. Its few tokens keep a range reparse small. */
private const val TOO_DEEP_DEPTH = 501
private val TOO_DEEP_ARRAY = "[".repeat(TOO_DEEP_DEPTH) + "1,<caret> 2" + "]".repeat(TOO_DEEP_DEPTH)

/** The properties of a large object: more than 4096 chars, the limit of a range reparse of more than half of a node. */
private const val LARGE_ENTRIES = 300
