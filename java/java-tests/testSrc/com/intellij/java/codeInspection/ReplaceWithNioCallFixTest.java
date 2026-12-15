// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInspection;

import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.codeInspection.IOStreamConstructorInspection;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.TextRange;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The occurrences chooser of the variable step of {@code IOStreamConstructorInspection.ReplaceWithNioCallFix} highlights the ranges
 * of the physical file: an existing {@code file.toPath()} at its own range, and the one the replacement creates at the range of the
 * stream constructor call it replaces.
 */
@TestApplication
public class ReplaceWithNioCallFixTest {
  private static final String EXISTING_CONVERSION = "file.toPath()";

  private static final TestFixture<LightJavaProject> projectFixture =
    lightJavaProjectFixture(lightJavaTestDescriptor(LanguageLevel.JDK_1_9, IdeaTestUtil::getMockJdk9));
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testHighlightedRangesWithImportOnDemand() {
    doTest("""
             import java.io.*;
             import java.nio.file.*;

             class Foo {
                 void foo(File file) throws IOException {
                     InputStream in = new File<caret>InputStream(file);
                     System.out.println(file.toPath());
                 }
             }
             """,
           """
             import java.io.*;
             import java.nio.file.*;

             class Foo {
                 void foo(File file) throws IOException {
                     Path path = file.toPath();
                     InputStream in = Files.newInputStream(path);
                     System.out.println(path);
                 }
             }
             """);
  }

  @Test
  public void testHighlightedRangesWithAddedImport() {
    doTest("""
             import java.io.*;

             class Foo {
                 void foo(File file) throws IOException {
                     InputStream in = new File<caret>InputStream(file);
                     System.out.println(file.toPath());
                 }
             }
             """,
           """
             import java.io.*;
             import java.nio.file.Files;
             import java.nio.file.Path;

             class Foo {
                 void foo(File file) throws IOException {
                     Path path = file.toPath();
                     InputStream in = Files.newInputStream(path);
                     System.out.println(path);
                 }
             }
             """);
  }

  /**
   * The comment in the arguments is moved in front of the statement, so the earlier {@code file.toPath()} is shifted in the copy
   * by the import and by the comment, not by the shift of the replaced call.
   */
  @Test
  public void testHighlightedRangesWithCommentInArgumentsAndEarlierOccurrence() {
    doTest("new FileInputStream(/*c*/ file)",
           """
             import java.io.*;

             class Foo {
                 void foo(File file) throws IOException {
                     System.out.println(file.toPath());
                     InputStream in = new File<caret>InputStream(/*c*/ file);
                 }
             }
             """,
           """
             import java.io.*;
             import java.nio.file.Files;
             import java.nio.file.Path;

             class Foo {
                 void foo(File file) throws IOException {
                     Path path = file.toPath();
                     System.out.println(path);
                     /*c*/
                     InputStream in = Files.newInputStream(path);
                 }
             }
             """);
  }

  private void doTest(String text, String expectedText) {
    doTest("new FileInputStream(file)", text, expectedText);
  }

  private void doTest(String replacedCallText, String text, String expectedText) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    TemplateManagerImpl.setTemplateTesting(myFixture.getTestRootDisposable());
    myFixture.enableInspections(new IOStreamConstructorInspection());
    myFixture.configureByText("Test.java", text);
    ModCommandAction action = myFixture.findSingleIntention("Replace with 'Files.newInputStream()'").asModCommandAction();
    assertNotNull(action);
    String fileText = myFixture.getFile().getText();
    TextRange replacedCall = TextRange.from(fileText.indexOf(replacedCallText), replacedCallText.length());
    TextRange existingConversion = TextRange.from(fileText.indexOf(EXISTING_CONVERSION), EXISTING_CONVERSION.length());
    List<TextRange> allOccurrences = ContainerUtil.sorted(List.of(replacedCall, existingConversion), Segment.BY_START_OFFSET_THEN_END_OFFSET);
    EdtTestUtil.runInEdtAndWait(() -> {
      ActionContext context = ActionContext.from(myFixture.getEditor(), myFixture.getFile());
      ModChooseAction chooser = assertInstanceOf(ModChooseAction.class, action.perform(context));
      List<String> highlightedChoices = ContainerUtil.map(chooser.actions(), choice -> {
        Presentation presentation = requireNonNull(choice.getPresentation(context));
        return presentation.name() + " " + ContainerUtil.map(presentation.rangesToHighlight(), range -> range.range());
      });
      assertEquals(List.of("Replace this occurrence only " + List.of(replacedCall),
                           "Replace all 2 occurrences " + allOccurrences),
                   highlightedChoices);
      ModCommandAction replaceAll = ContainerUtil.find(chooser.actions(), choice -> {
        return requireNonNull(choice.getPresentation(context)).name().startsWith("Replace all");
      });
      myFixture.runInCommand(() -> {
        ModCommandExecutor.getInstance().executeInteractively(context, requireNonNull(replaceAll).perform(context), myFixture.getEditor());
      });
      TemplateState templateState = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
      if (templateState != null) {
        templateState.gotoEnd(false);
      }
      myFixture.checkResult(expectedText);
    });
  }
}
