// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.commandInterface.commandLine;

import com.intellij.commandInterface.command.Argument;
import com.intellij.commandInterface.commandLine.psi.CommandLineFile;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks {@link ValidationResult#getNextArg()} functionality
 *
 * @author Ilya.Kazakevich
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
public final class CommandLineArgsTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  /**
   * Ensures argument is returned if exists
   */
  @Test
  public void testArgsRequired() {
    CommandTestTools.initFileType(py.get().getTestRootDisposable());
    validateNextArgument("command", "positional_argument");
  }

  /**
   * Ensures option argument is returned if exists
   */
  @Test
  public void testOptionArgsRequired() {
    CommandTestTools.initFileType(py.get().getTestRootDisposable());
    validateNextArgument("command positional_argument --available-option", "option argument");
  }

  /**
   * Ensures argument is not returned if not required
   */
  @Test
  public void testNoMoreArgs() {
    CommandTestTools.initFileType(py.get().getTestRootDisposable());
    final CommandLineFile file = CommandTestTools.createFileByText(py.get().getFixture(), "command foo bar spam eggs");
    final ValidationResult validationResult = ReadAction.computeBlocking(() -> file.getValidationResult());
    assert validationResult != null : "validation failed";
    assertNull(validationResult.getNextArg(), "Argument returned while should not");
  }


  /**
   * Runs commands and checks argument is required after it
   * @param commandText command text to run
   * @param expectedArgumentText expected next argument help text
   */
  private void validateNextArgument(@NotNull final String commandText, @NotNull final String expectedArgumentText) {
    final CommandLineFile file = CommandTestTools.createFileByText(py.get().getFixture(), commandText);
    final ValidationResult validationResult = ReadAction.computeBlocking(() -> file.getValidationResult());
    assert validationResult != null : "validation failed";
    final Pair<Boolean, Argument> arg = validationResult.getNextArg();
    assertNotNull(arg, "No argument returned, but should");
    assertTrue(arg.first, "Required argument is not marked as required");
    assertEquals(expectedArgumentText, arg.second.getHelp().getHelpString(), "Wrong argument text");
  }
}
