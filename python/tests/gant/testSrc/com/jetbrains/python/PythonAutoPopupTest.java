// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CompletionAutoPopupTester;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ThrowableRunnable;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
@Subsystems.CodeCompletion
@Layers.Functional
public class PythonAutoPopupTest {
  private static final String FOO_CLASS = """
    class Foo(object):
        def bar(self):
            pass

    """;
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);
  private CompletionAutoPopupTester myTester;

  @BeforeEach
  void setUp() {
    myTester = new CompletionAutoPopupTester(py.get().getFixture());
  }

  private void runTest(@NotNull ThrowableRunnable<Throwable> testRunnable) throws Throwable {
    myTester.runWithAutoPopupEnabled(testRunnable);
  }

  @Test
  public void testAutoPopupAfterDot() throws Throwable {
    runTest(() -> {
      py.get().getFixture().configureByText("a.py", FOO_CLASS + "Foo()<caret>");
      myTester.typeWithPauses(".");
      assertNotNull(myTester.getLookup());
    });
  }

  @Test
  public void testAutoPopupAfterDotDuringAnotherAutoPopup() throws Throwable {
    runTest(() -> {
      py.get().getFixture().configureByText("a.py", FOO_CLASS +
                                        "foo = Foo()\n" +
                                        "foo2 = Foo()\n" +
                                        "<caret>");
      myTester.typeWithPauses("foo");
      LookupImpl lookup1 = myTester.getLookup();
      assertNotNull(lookup1);
      assertFalse(lookup1.isFocused());

      myTester.typeWithPauses(".");
      LookupImpl lookup2 = myTester.getLookup();
      assertNotSame(lookup1, lookup2);
      assertNotNull(lookup2);
      assertFalse(lookup2.isFocused());
    });
  }

  // PY-32808
  @Test
  public void testNoAutoPopupOnTypingFStringPrefix() throws Throwable {
    runTest(() -> {
      py.get().getFixture().configureByText("a.py", "s = <caret>'foo'");
      myTester.typeWithPauses("f");
      assertNull(myTester.getLookup());
    });
  }

  // PY-36639
  @Test
  public void testNoAutoPopupOnTypingPrefixesOfGluedStringElements() throws Throwable {
    runTest(() -> {
      py.get().getFixture().configureByText("a.py", "s = (<caret>'foo'\n" +
                                        "     'bar')");
      myTester.typeWithPauses("r");
      assertNull(myTester.getLookup());

      py.get().getFixture().configureByText("a.py", "s = ('foo'\n" +
                                        "     <caret>'bar')");
      myTester.typeWithPauses("r");
      assertNull(myTester.getLookup());
    });
  }
}
