/*
 * Copyright 2000-2019 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.codeInspection;

import org.jetbrains.annotations.Nls;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInspection.NlsCapitalizationUtil.isCapitalizationSatisfied;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class NlsCapitalizationUtilTest {

  @Test
  public void testEmptyValue() {
    assertSentence("");
    assertTitle("");
  }

  @Test
  public void testSentence() {
    assertSentence("Word");
    assertSentence("Minimal sentence");
    assertSentence("A bit more normal sentence");
  }

  @Test
  public void testSentenceNotSatisfied() {
    assertNotCapitalization("all lowercase", Nls.Capitalization.Sentence);
    assertNotCapitalization("All Uppercase", Nls.Capitalization.Sentence);
  }

  @Test
  public void testSentenceIgnoreUppercaseWords() {
    assertSentence("Fix C issues");
    assertSentence("Fix SQL issues");
    assertSentence("Fix I18n issues");
  }

  @Test
  public void testSentenceIgnoreNonLetterWords() {
    assertSentence("@charset is invalid");
    assertSentence("Add 'this' qualifier");
  }

  @Test
  public void testSentenceUppercaseWordsBelowThreshold() {
    assertSentence("One Two three");
    assertSentence("Two Uppercase three lower case");
    assertSentence("Three Uppercase Words two lowercase");
    assertSentence("Please select the configuration file (usually named IntelliLang.xml) to import.");
  }

  @Test
  public void testSentenceTooManyUppercaseWords() {
    assertNotCapitalization("Four Upper Case Words two lowercase", Nls.Capitalization.Sentence);
  }

  @Test
  public void testAppleOSDoesntNeedCapitalization() {
    assertTitle("iOS");
    assertTitle("macOS");
  }

  @Test
  public void testTitle() {
    assertTitle("Word");
    assertTitle("Word Two");
    assertTitle("Word Two   SomeSpaces");
  }

  @Test
  public void testTitleNotSatisfied() {
    assertNotCapitalization("lowercase", Nls.Capitalization.Title);
    assertNotCapitalization("Word lowercase", Nls.Capitalization.Title);
  }

  @Test
  public void testFixValueSentence() {
    assertEquals("First word", NlsCapitalizationUtil.fixValue("First Word", Nls.Capitalization.Sentence));
  }

  @Test
  public void testFixValueTitle() {
    assertEquals("Upper Case", NlsCapitalizationUtil.fixValue("upper case", Nls.Capitalization.Title));
  }

  private static void assertSentence(String value) {
    assertCapitalization(value, Nls.Capitalization.Sentence);
  }

  private static void assertTitle(String value) {
    assertCapitalization(value, Nls.Capitalization.Title);
  }

  private static void assertCapitalization(String value, Nls.Capitalization capitalization) {
    assertTrue(isCapitalizationSatisfied(value, capitalization), "'" + value + "' does not satisfy " + capitalization);
  }

  private static void assertNotCapitalization(String value, Nls.Capitalization capitalization) {
    assertFalse(isCapitalizationSatisfied(value, capitalization), "'" + value + "' should not satisfy " + capitalization);
  }

  @Test
  public void testTitleCapitalizationArticles() {
    assertTitle("Compare with the Latest Repository Version");
    assertTitle("A Good Example");
    assertTitle("An Important Message");
  }

  @Test
  public void testTitleCapitalizationConjunctions() {
    assertTitle("Search and Replace");
    assertTitle("Save or Discard Changes");
    assertTitle("This but Not That");
  }

  @Test
  public void testTitleCapitalizationPrepositions() {
    assertTitle("Compare with Latest Version");
    assertTitle("Search in Files");
    assertTitle("Go to Declaration");
    assertTitle("Copy from Here");
    assertTitle("Paste as Plain Text");
    assertTitle("Open In…");
  }

  @Test
  public void testTitleCapitalizationFirstAndLastWords() {
    assertTitle("Compare With");
    assertTitle("The First Word");
    assertTitle("Go to the End");
  }

  @Test
  public void testTitleCapitalizationNotSatisfied() {
    assertNotCapitalization("Compare With The Latest Repository Version", Nls.Capitalization.Title);
    assertNotCapitalization("Search And Replace", Nls.Capitalization.Title);
    assertNotCapitalization("compare with Latest Version", Nls.Capitalization.Title);
    assertNotCapitalization("Compare With Latest Version", Nls.Capitalization.Title);
    assertNotCapitalization("Compare with", Nls.Capitalization.Title);
    assertNotCapitalization("Save Current Layout As New", Nls.Capitalization.Title);
    assertNotCapitalization("Compare with…", Nls.Capitalization.Title);
    assertNotCapitalization("Open in…", Nls.Capitalization.Title);
  }

  @Test
  public void testFixValueTitleWithArticles() {
    assertEquals("Compare with the Latest Version", NlsCapitalizationUtil.fixValue("Compare With The Latest Version", Nls.Capitalization.Title));
  }
}