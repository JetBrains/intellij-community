/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.intellij.commandInterface.commandLine;

import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * Tests references provide correct suggestions for commands, options and argument in command line
 *
 * @author Ilya.Kazakevich
 */
@TestApplication
public final class CommandLineSuggestionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, CommandTestTools.TEST_PATH);

  /**
   * Ensures suggestions are correct
   */
  @Test
  public void testSuggestions() {
    CommandTestTools.initFileType(py.get().getTestRootDisposable());
    CommandTestTools.createFileByText(py.get().getFixture(), "command positional_ar --a");

    ensureSuggestions("command", "command");
    ensureSuggestions("positional_ar", "positional_argument", "--option-no-argument", "--available-option");
    ensureSuggestions("--a", "--option-no-argument", "--available-option");
  }

  /**
   * @param initialPositionText place to move cusor to
   * @param expectedSuggestions expected suggestions
   */
  private void ensureSuggestions(@NotNull final String initialPositionText, final String @NotNull ... expectedSuggestions) {
    py.get().moveByText(initialPositionText);
    final Set<String> completions = new HashSet<>();
    for (final LookupElement element : py.get().getFixture().completeBasic()) {
      completions.add(element.getLookupString());
    }

    MatcherAssert.assertThat("Bad suggestions", completions,
                      Matchers.containsInAnyOrder(expectedSuggestions));
  }

}
