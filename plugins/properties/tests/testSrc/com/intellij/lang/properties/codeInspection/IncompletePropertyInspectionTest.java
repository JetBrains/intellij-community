// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties.codeInspection;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.ex.InspectionProfileImpl;
import com.intellij.lang.properties.PropertiesImplUtil;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.profile.codeInspection.InspectionProfileManager;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class IncompletePropertyInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private IncompletePropertyInspection myInspection;

  @BeforeEach
  void setUp() {
    InspectionProfileImpl.INIT_INSPECTIONS = true;
    myInspection = new IncompletePropertyInspection();
    codeInsightFixture.get().enableInspections(myInspection);
  }

  @AfterEach
  void tearDown() {
    InspectionProfileImpl.INIT_INSPECTIONS = false;
  }

  @Test
  public void testHighlightsIncompleteProperty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "");
    myFixture.addFileToProject("p_fr.properties", "");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "<error descr=\"Property 'key' is missing translations in: en, fr\">key</error>=value\n").getVirtualFile());
    myFixture.checkHighlighting();
  }

  @Test
  public void testNoHighlightWhenComplete() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "key=value eng");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "key=value\n").getVirtualFile());
    myFixture.checkHighlighting();
  }

  @Test
  public void testNoHighlightForSingleFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "key=value\n").getVirtualFile());
    myFixture.checkHighlighting();
  }

  @Test
  public void testIgnoredSuffixesNotHighlighted() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "");
    myFixture.addFileToProject("p_fr.properties", "");
    myInspection.suffixes.addAll(List.of("en", "fr"));
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "key=value\n").getVirtualFile());
    myFixture.checkHighlighting();
  }

  @Test
  public void testPartiallyIgnoredSuffixes() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "");
    myFixture.addFileToProject("p_fr.properties", "");
    myInspection.suffixes.add("en");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "<error descr=\"Property 'key' is missing translations in: fr\">key</error>=value\n").getVirtualFile());
    myFixture.checkHighlighting();
  }

  @Test
  public void testQuickFixAddsIgnoredSuffixes() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "");
    myFixture.addFileToProject("p_fr.properties", "");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "ke<caret>y=value\n").getVirtualFile());

    assertTrue(myInspection.suffixes.isEmpty());

    ModCommand command = ReadAction.computeBlocking(() -> ModCommand.updateInspectionOption(
      myFixture.getFile(), new IncompletePropertyInspection(), tool -> tool.suffixes.addAll(List.of("en", "fr"))));

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () ->
      ModCommandExecutor.getInstance().executeInteractively(myFixture.getActionContext(), command, myFixture.getEditor()), null, null));

    IncompletePropertyInspection updated = (IncompletePropertyInspection)InspectionProfileManager.getInstance(myFixture.getProject())
      .getCurrentProfile().getUnwrappedTool(IncompletePropertyInspection.TOOL_KEY, myFixture.getFile());
    assertTrue(updated.suffixes.containsAll(List.of("en", "fr")));
  }

  @Test
  public void testAddMissingTranslation() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "");
    myFixture.addFileToProject("p_fr.properties", "");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "<caret>key=value\n").getVirtualFile());

    assertNotNull(myFixture.findSingleIntention("Add missing translation"));
  }

  @Test
  public void testAddMissingTranslationStepsHighlightOnlyTheCurrentFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String longerContent = "other=a value that makes this file longer than the file in the editor\n";
    myFixture.addFileToProject("p_en.properties", longerContent);
    myFixture.addFileToProject("p_fr.properties", longerContent);
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "<caret>key=value\n").getVirtualFile());

    ModCommandAction modAction = myFixture.findSingleIntention("Add missing translation").asModCommandAction();
    assertNotNull(modAction, "Intention is expected to be a ModCommandAction");

    ActionContext context = ReadAction.computeBlocking(() -> ActionContext.from(myFixture.getEditor(), myFixture.getFile()));
    ModChooseAction chooser = assertInstanceOf(ModChooseAction.class, ReadAction.computeBlocking(() -> modAction.perform(context)));
    assertEquals(2, chooser.actions().size());

    int editorTextLength = myFixture.getEditor().getDocument().getTextLength();
    for (ModCommandAction step : chooser.actions()) {
      Presentation presentation = ReadAction.computeBlocking(() -> step.getPresentation(context));
      assertNotNull(presentation);
      for (Presentation.HighlightRange highlight : presentation.rangesToHighlight()) {
        assertTrue(highlight.range().getEndOffset() <= editorTextLength,
                   "The popup puts " + highlight.range() + " on the editor of p.properties, which has " + editorTextLength + " characters");
      }
    }
  }

  @Test
  public void testNoHighlightWhenCompleteWithSpaceKey() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "foo\\ bar=value eng");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "foo\\ bar=value\n").getVirtualFile());
    myFixture.checkHighlighting();
  }

  @Test
  public void testNoHighlightWhenCompleteWithUnicodeKey() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "A=en");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "\\u0041=value\n").getVirtualFile());
    myFixture.checkHighlighting();
  }

  @Test
  public void testApplyAddMissingTranslationWithSpaceKey() throws IOException {
    doApplyAddMissingTranslation("foo\\ bar=value\n", "foo bar");
  }

  @Test
  public void testApplyAddMissingTranslationWithUnicodeKey() throws IOException {
    doApplyAddMissingTranslation("\\u0041=value\n", "A");
  }

  private void doApplyAddMissingTranslation(String sourceFileContent, String expectedUnescapedKey) throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile enVFile = myFixture.addFileToProject("p_en.properties", "").getVirtualFile();
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("p.properties", "<caret>" + sourceFileContent).getVirtualFile());

    IntentionAction intention = myFixture.findSingleIntention("Add missing translation");
    ModCommandAction modAction = intention.asModCommandAction();
    assertNotNull(modAction, "Intention is expected to be a ModCommandAction");

    ActionContext context = ReadAction.computeBlocking(() -> ActionContext.from(myFixture.getEditor(), myFixture.getFile()));
    ModCommand command = ReadAction.computeBlocking(() -> modAction.perform(context));

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () ->
      ModCommandExecutor.getInstance().executeInBatch(context, command), null, null));

    PropertiesFile enPropsFile = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(
      PsiManager.getInstance(myFixture.getProject()).findFile(enVFile)));
    assertNotNull(enPropsFile);
    assertNotNull(ReadAction.computeBlocking(() -> enPropsFile.findPropertyByKey(expectedUnescapedKey)),
                  "Expected '" + expectedUnescapedKey + "' in p_en.properties after applying fix. Actual content: " +
                  VfsUtilCore.loadText(enVFile));
  }
}
