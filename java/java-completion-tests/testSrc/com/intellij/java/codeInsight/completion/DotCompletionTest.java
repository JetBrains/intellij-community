// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.codeInsight.completion;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.completion.LightCompletionTestFixture;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestFixture;
import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@IndexingModeTemplate
public class DotCompletionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightCompletionTestProjectFixture();
  private final TestFixture<LightCompletionTestFixture> completion =
    lightCompletionTestFixture(projectFixture, JavaTestUtil.getJavaTestDataPath() + "/codeInsight/completion/dot/");

  @Test
  public void testInstance() {
    completion.get().configureByFile("Dot1.java");
    assertEquals("", completion.get().getPrefix());
    completion.get().assertContainsItems("a", "foo");
  }

  @Test
  public void testClass() {
    completion.get().configureByFile("Dot2.java");
    assertEquals("", completion.get().getPrefix());
    completion.get().assertContainsItems("a", "foo");
  }

  @Test
  public void testAnonymous() {
    completion.get().configureByFile("Dot3.java");
    assertEquals("", completion.get().getPrefix());
    completion.get().assertContainsItems("a", "foo");
  }

  @Test
  public void testShowStatic() {
    completion.get().configureByFile("Dot4.java");
    assertEquals("", completion.get().getPrefix());
    completion.get().assertContainsItems("foo");
    completion.get().assertNotContainItems("a");
  }

  @Test
  public void testImports() {
    completion.get().configureByFile("Dot5.java");
    completion.get().assertContainsItems("util", "lang");
  }

  @Test
  @NeedsIndex.ForStandardLibrary
  public void testArrayElement() {
    completion.get().configureByFile("Dot6.java");
    completion.get().assertContainsItems("toString", "substring");
  }

  @Test
  public void testArray() {
    completion.get().configureByFile("Dot7.java");
    completion.get().assertContainsItems("clone", "length");
  }

  @Test
  public void testDuplicatesFromInheritance() {
    completion.get().configureByFile("Dot8.java");
    completion.get().assertContainsItems("toString");
  }

  @Test
  public void testConstructorExclusion() {
    completion.get().configureByFile("Dot9.java");
    completion.get().assertContainsItems("foo");
    completion.get().assertNotContainItems("A");
  }

  @Test
  public void testPrimitiveArray() {
    completion.get().configureByFile("Dot10.java");
    completion.get().assertContainsItems("clone", "length");
  }

  @Test
  public void testThisExpression() {
    completion.get().configureByFile("Dot11.java");
    completion.get().assertContainsItems("foo", "foo1");
  }

  @Test
  public void testSuperExpression() {
    completion.get().configureByFile("Dot12.java");
    completion.get().assertContainsItems("foo");
    completion.get().assertNotContainItems("foo1");
  }

  @Test
  @NeedsIndex.ForStandardLibrary
  public void testMultiCatch() {
    completion.get().configureByFile("MultiCatch.java");
    completion.get().assertContainsItems("i", "addSuppressed", "getMessage", "printStackTrace");
  }
}
