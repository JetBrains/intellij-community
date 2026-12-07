// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fleet.util.test

import fleet.util.text.NaturalComparator
import fleet.util.text.pluralize
import fleet.util.text.unpluralize
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Partial copy of StringsTest from intellij
 */
class StringsTest {
  @Test
  @Suppress("SpellCheckingInspection")
  fun testUnPluralize() {
    // synthetic
    assertEquals("plurals", "pluralses".unpluralize())
    assertEquals("Inherits", "Inheritses".unpluralize())
    assertEquals("s", "ss".unpluralize())
    assertEquals("I", "Is".unpluralize())
    assertNull("s".unpluralize())
    assertEquals("z", "zs".unpluralize())
    // normal
    assertEquals("case", "cases".unpluralize())
    assertEquals("Index", "Indices".unpluralize())
    assertEquals("fix", "fixes".unpluralize())
    assertEquals("man", "men".unpluralize())
    assertEquals("leaf", "leaves".unpluralize())
    assertEquals("cookie", "cookies".unpluralize())
    assertEquals("search", "searches".unpluralize())
    assertEquals("process", "process".unpluralize())
    assertEquals("PROPERTY", "PROPERTIES".unpluralize())
    assertEquals("THIS", "THESE".unpluralize())
    assertEquals("database", "databases".unpluralize())
    assertEquals("basis", "bases".unpluralize())
  }

  @Test
  fun testPluralize() {
    assertEquals("values", "value".pluralize())
    assertEquals("values", "values".pluralize())
    assertEquals("indices", "index".pluralize())
    assertEquals("matrices", "matrix".pluralize())
    assertEquals("fixes", "fix".pluralize())
    assertEquals("men", "man".pluralize())
    assertEquals("media", "medium".pluralize())
    assertEquals("stashes", "stash".pluralize())
    assertEquals("children", "child".pluralize())
    assertEquals("leaves", "leaf".pluralize())
    assertEquals("These", "This".pluralize())
    assertEquals("cookies", "cookie".pluralize())
    assertEquals("VaLuES", "VaLuE".pluralize())
    assertEquals("PLANS", "PLAN".pluralize())
    assertEquals("stackTraceLineExes", "stackTraceLineEx".pluralize())
    assertEquals("schemas", "schema".pluralize()) // anglicized version
    assertEquals("PROPERTIES", "PROPERTY".pluralize())
    assertEquals("THESE", "THIS".pluralize())
    assertEquals("databases", "database".pluralize())
    assertEquals("bases", "base".pluralize())
    assertEquals("bases", "basis".pluralize())
  }

  private fun naturalCompare(self: String, other: String): Int {
    return NaturalComparator.compare(self, other);
  }

  @Test
  fun testNaturalCompareTransitivity() {
    val s1 = "#"
    val s2 = "0b"
    val s3 = " 0b"
    assertTrue(naturalCompare(s1, s2) < 0)
    assertTrue(naturalCompare(s2, s3) < 0)
    assertTrue(naturalCompare(s1, s3) < 0, "non-transitive")
  }

  @Test
  fun testNaturalCompareStability() {
    assertTrue(naturalCompare("01a1", "1a01") != naturalCompare("1a01", "01a1"))
    assertTrue(naturalCompare("#01A", "# 1A") != naturalCompare("# 1A", "#01A"))
    assertTrue(naturalCompare("aA", "aa") != naturalCompare("aa", "aA"))
  }

  @Test
  fun testNaturalCompare() {
    val numbers = mutableListOf<String?>("1a000001", "000001a1", "001a0001", "0001A001", "00001a01", "01a00001")
    numbers.sortWith(NaturalComparator)
    assertContentEquals(
      listOf("1a000001", "01a00001", "001a0001", "0001A001", "00001a01", "000001a1"),
      numbers
    )

    val test = mutableListOf("test011", "test10", "test10a", "test010")
    test.sortWith(NaturalComparator)
    assertContentEquals(
      listOf("test10", "test10a", "test010", "test011"),
      test
    )

    val strings = mutableListOf("Test99", "tes0", "test0", "testing", "test", "test99", "test011", "test1", "test 3", "test2",
                                "test10a", "test10", "1.2.10.5", "1.2.9.1")
    strings.sortWith(NaturalComparator)
    assertContentEquals(
      listOf("1.2.9.1", "1.2.10.5", "tes0", "test", "test0", "test1", "test2", "test 3", "test10", "test10a",
             "test011", "Test99", "test99", "testing"),
      strings
    )

    val strings2 = mutableListOf("t1", "t001", "T2", "T002", "T1", "t2")
    strings2.sortWith(NaturalComparator)
    assertContentEquals(
      listOf("T1", "t1", "t001", "T2", "t2", "T002"),
      strings2
    )

    assertTrue(naturalCompare("7403515080361171695", "07403515080361171694") > 0)
    assertTrue(naturalCompare("_firstField", "myField1") < 0)

    val strings3 = mutableListOf("C148A_InsomniaCure", "C148B_Escape", "C148C_TersePrincess", "C148D_BagOfMice", "C148E_Porcelain")
    strings3.sortWith(NaturalComparator)
    assertContentEquals(
      listOf("C148A_InsomniaCure", "C148B_Escape", "C148C_TersePrincess", "C148D_BagOfMice", "C148E_Porcelain"),
      strings3
    )

    val l = mutableListOf<String?>("a0002", "a0 2", "a001")
    l.sortWith(NaturalComparator)
    assertContentEquals(
      listOf("a0 2", "a001", "a0002"),
      l
    )
  }
}
