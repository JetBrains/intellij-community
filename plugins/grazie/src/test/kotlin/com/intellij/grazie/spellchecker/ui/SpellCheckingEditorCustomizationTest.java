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
package com.intellij.grazie.spellchecker.ui;

import com.intellij.codeInspection.ex.InspectionProfileImpl;
import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.SpellCheckingEditorCustomizationProvider;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.EditorCustomization;
import com.intellij.ui.EditorTextFieldProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SuppressWarnings("SpellCheckingInspection")
@TestApplication
public class SpellCheckingEditorCustomizationTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testEnabled() {
    doTest(true, "<TYPO descr=\"Typo: In word 'missspelling'\">missspelling</TYPO>");
  }

  @Test
  public void testDisabled() {
    doTest(false, "missspelling");
  }

  @Test
  public void testEnabledEvenIfDisabledInMainProfile() {
    //todo[batrak] ((CodeInsightTestFixtureImpl)myFixture).myDisabledInspections.add(SpellCheckingInspection.SPELL_CHECKING_INSPECTION_TOOL_NAME);
    testEnabled();
  }

  private void doTest(boolean enabled, String document) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    InspectionProfileImpl.INIT_INSPECTIONS = true;
    try {
      myFixture.configureByText(PlainTextFileType.INSTANCE, document);
      myFixture.enableInspections(new GrazieSpellCheckingInspection());

      EditorCustomization customization = SpellCheckingEditorCustomizationProvider.getInstance().getCustomization(enabled);
      assertNotNull(customization);
      EdtTestUtil.runInEdtAndWait(() -> customization.customize((EditorEx)myFixture.getEditor()));

      myFixture.checkHighlighting();
    }
    finally {
      InspectionProfileImpl.INIT_INSPECTIONS = false;
    }
  }

  @Test
  public void testHighlightingWorksInEditorTextFieldWithCustomization(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new GrazieSpellCheckingInspection());

    var customization = SpellCheckingEditorCustomizationProvider.getInstance().getEnabledCustomization();
    assertNotNull(customization);

    var field = EdtTestUtil.runInEdtAndGet(() -> {
      var editorField = EditorTextFieldProvider.getInstance().getEditorField(PlainTextLanguage.INSTANCE, myFixture.getProject(), Set.of(customization));
      editorField.addNotify();
      return editorField;
    });
    Disposer.register(disposable, () -> EdtTestUtil.runInEdtAndWait(() -> field.removeNotify()));

    var document = field.getEditor().getDocument();
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.setText("A <TYPO descr=\"Typo: In word 'misake'\">misake</TYPO>"));

    myFixture.configureFromExistingVirtualFile(FileDocumentManager.getInstance().getFile(document));
    myFixture.checkHighlighting();
  }
}