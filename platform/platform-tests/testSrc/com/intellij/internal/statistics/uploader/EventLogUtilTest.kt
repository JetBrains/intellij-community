// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics.uploader

import com.intellij.internal.statistic.config.StatisticsStringUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EventLogUtilTest {

  private fun doTestStringSplit(str: String, separator: Char, expected: List<String>) {
    val actual = StatisticsStringUtil.split(str, separator)
    assertEquals(expected, actual)
  }

  @Test
  fun test_split_build_number() {
    doTestStringSplit("193.12345.124", '.', arrayListOf("193", "12345", "124"))
  }

  @Test
  fun test_split_build_number_with_ending_dot() {
    doTestStringSplit("193.12345.", '.', arrayListOf("193", "12345"))
  }

  @Test
  fun test_split_build_number_with_start_dot() {
    doTestStringSplit(".193.12345", '.', arrayListOf("193", "12345"))
  }

  @Test
  fun test_split_build_number_without_dot() {
    doTestStringSplit("19312345", '.', arrayListOf("19312345"))
  }

  @Test
  fun test_split_empty_string() {
    doTestStringSplit("", '.', arrayListOf())
  }

  @Test
  fun test_split_only_separator_string() {
    doTestStringSplit(".", '.', arrayListOf())
  }

  @Test
  fun test_split_files() {
    doTestStringSplit("/a/b/c:/d/e", ':', arrayListOf("/a/b/c", "/d/e"))
  }

  @Test
  fun test_split_files_win() {
    doTestStringSplit("/a/b/c;/d/e", ';', arrayListOf("/a/b/c", "/d/e"))
  }
}
