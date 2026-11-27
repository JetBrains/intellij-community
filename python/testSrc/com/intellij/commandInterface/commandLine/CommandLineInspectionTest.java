// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.commandInterface.commandLine;

import com.intellij.commandInterface.commandLine.psi.CommandLineFile;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Tests command line inspection
 *
 * @author Ilya.Kazakevich
 */
@TestApplication
public final class CommandLineInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, CommandTestTools.TEST_PATH);

  @BeforeEach
  void setUp() {
    CommandTestTools.initFileType(py.get().getTestRootDisposable());
  }

  /**
   * Everything should be ok
   */
  @Test
  public void testGoodCommandLine() {
    doTest();
  }

  /**
   * No command provided in file
   */
  @Test
  public void testBadCommandLineNoCommand() {
    doTest();
  }

  /**
   * Command provided, but args and opts have errors
   */
  @Test
  public void testBadCommandLineWithCommand() {
    doTest();
  }

  /**
   * Enables inspection on testName.cmdline and checks it.
   */
  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PsiFile file = myFixture.configureByFile(py.get().getTestName(true) + '.' + CommandLineFileType.EXTENSION);
    assertSame(CommandLineFile.class, file.getClass(), "Bad file type!");
    final CommandLineFile commandLineFile = (CommandLineFile)file;
    commandLineFile.setCommands(CommandTestTools.createCommands());
    myFixture.enableInspections(CommandLineInspection.class);
    myFixture.checkHighlighting();
  }
}
