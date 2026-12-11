package com.jetbrains.performanceScripts.lang;

import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.performancePlugin.CommandProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class IJPerfCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(PathManager.getCommunityHomePath() + TestUtil.getDataSubPath("completion"));
  }

  @Test
  public void testEmptyFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
    List<String> expectedCommands = new ArrayList<>(CommandProvider.getAllCommandNames());
    expectedCommands.add("%%project");
    expectedCommands.add("%%profileIndexing");
    List<String> strings = myFixture.getLookupElementStrings();
    assertTrue(strings.containsAll(expectedCommands));
  }

  @Test
  public void testAfterCommand() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNull(lookupElements);
  }

  @Test
  public void testBetweenStatements() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
    List<String> expectedCommands = new ArrayList<>(CommandProvider.getAllCommandNames());
    expectedCommands.add("%%project");
    expectedCommands.add("%%profileIndexing");
    List<String> strings = myFixture.getLookupElementStrings();
    assertTrue(strings.containsAll(expectedCommands));
  }

  @Test
  public void testDoublePrefix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
    assertFalse(Arrays.asList(lookupElements).isEmpty());
    List<String> expectedCommands = Arrays.asList("%%project", "%%profileIndexing");
    List<String> strings = myFixture.getLookupElementStrings();
    assertTrue(expectedCommands.containsAll(strings));
  }

  @Test
  public void testEndOfStatement() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
    assertEquals(0, lookupElements.length);
  }

  @Test
  public void testInOptionList() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
    assertEquals(0, lookupElements.length);
  }

  @Test
  public void testSinglePrefix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
    List<String> expectedCommands = new ArrayList<>(CommandProvider.getAllCommandNames());
    List<String> strings = myFixture.getLookupElementStrings();
    assertTrue(strings.containsAll(expectedCommands));
  }

  @Test
  public void testOnCommand() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
    List<String> expectedCommands = ContainerUtil.filter(CommandProvider.getAllCommandNames(), command -> command.startsWith("%start"));
    List<String> strings = myFixture.getLookupElementStrings();
    assertTrue(strings.containsAll(expectedCommands));
  }

  @Test
  public void testWithoutPrefix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(getTestName() + "." + IJPerfFileType.DEFAULT_EXTENSION);
    final LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
    List<String> expectedCommands = ContainerUtil.filter(CommandProvider.getAllCommandNames(), command -> command.contains("proj"));
    List<String> strings = myFixture.getLookupElementStrings();
    assertTrue(strings.containsAll(expectedCommands));
  }

  private String getTestName() {
    return PlatformTestUtil.getTestName(testMethodName, true);
  }
}
