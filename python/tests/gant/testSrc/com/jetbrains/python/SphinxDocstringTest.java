// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.docstrings.SphinxDocString;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.toolbox.Substring;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.QuickDocumentation
@Layers.Functional
public class SphinxDocstringTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private static SphinxDocString createSphinxDocstring(@Language("TEXT") @NotNull String unescapedContentWithoutQuotes) {
    return new SphinxDocString(new Substring(unescapedContentWithoutQuotes));
  }

  @Test
  public void testFieldAliases() {
    final SphinxDocString docstring = createSphinxDocstring("""
                                                              :param p1: p1 description
                                                              :parameter p2: p2 description
                                                              :arg p3: p3 description
                                                              :argument p4: p4 description

                                                              :key key1: key1 description
                                                              :keyword key2: key2 description

                                                              :raises Exc1: Exc1 description \s
                                                              :raise Exc2: Exc2 description\s
                                                              :except Exc3: Exc3 description\s
                                                              :exception Exc4: Exc4 description\s""");

    assertThat(docstring.getParameters()).containsExactlyInAnyOrder("p1", "p2", "p3", "p4");
    assertEquals("p1 description", docstring.getParamDescription("p1"));
    assertEquals("p2 description", docstring.getParamDescription("p2"));
    assertEquals("p3 description", docstring.getParamDescription("p3"));
    assertEquals("p4 description", docstring.getParamDescription("p4"));

    assertThat(docstring.getKeywordArguments()).containsExactlyInAnyOrder("key1", "key2");
    assertEquals("key1 description", docstring.getKeywordArgumentDescription("key1"));
    assertEquals("key2 description", docstring.getKeywordArgumentDescription("key2"));

    assertThat(docstring.getRaisedExceptions()).containsExactlyInAnyOrder("Exc1", "Exc2", "Exc3", "Exc4");
    assertEquals("Exc1 description", docstring.getRaisedExceptionDescription("Exc1"));
    assertEquals("Exc2 description", docstring.getRaisedExceptionDescription("Exc2"));
    assertEquals("Exc3 description", docstring.getRaisedExceptionDescription("Exc3"));
    assertEquals("Exc4 description", docstring.getRaisedExceptionDescription("Exc4"));
  }

  // PY-31148
  @Test
  public void testDescriptionOfParamCombinedWithType() {
    final SphinxDocString docstring = createSphinxDocstring(":param int param1: description");
    assertEquals("int", docstring.getParamType("param1"));
    assertEquals("description", docstring.getParamDescription("param1"));
  }
}
