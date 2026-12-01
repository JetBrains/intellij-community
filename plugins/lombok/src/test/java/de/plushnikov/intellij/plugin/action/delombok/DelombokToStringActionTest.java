// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.action.delombok;

import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import de.plushnikov.intellij.plugin.action.LombokActionFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokActionFixture;

@TestApplication
public class DelombokToStringActionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LombokActionFixture> lombokAction =
    lombokActionFixture(projectFixture, "/action/delombok/tostring", () -> new DelombokToStringAction());

  @Test
  public void testClassToStringSimple() throws Exception {
    lombokAction.get().doTest();
  }

  @Test
  public void testClassToStringOf() throws Exception {
    lombokAction.get().doTest();
  }

  @Test
  public void testClassToStringNoGetters() throws Exception {
    lombokAction.get().doTest();
  }

  @Test
  public void testClassToStringExclude() throws Exception {
    lombokAction.get().doTest();
  }

  @Test
  public void testClassToStringCallSuper() throws Exception {
    lombokAction.get().doTest();
  }
}
