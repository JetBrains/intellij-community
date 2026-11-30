// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.execution.ui;

import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.ui.VmOptionsEditor;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.EditorTextField;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class VmOptionsEditorTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  @Test
  public void testVmOptionsEditor() {
    ApplicationConfiguration configuration = new ApplicationConfiguration("Test", projectFixture.get());
    EdtTestUtil.runInEdtAndWait(() -> {
      VmOptionsEditor editor = new VmOptionsEditor(configuration);
      String text = "  -XX:Abc=\"hello world\"   -XX<caret>:Def=123";
      EditorTextField origField = editor.getTextField();
      origField.addNotify();
      assertNotNull(origField.getEditor(true));
      assertTrue(origField.getEditor().isOneLineMode());
      assertFalse(editor.isExpanded());
      origField.setText(text.replace("<caret>", ""));
      origField.getEditor().getCaretModel().moveToOffset(text.indexOf("<caret>"));
      checkExpectedText(origField, text);

      editor.expand();
      assertTrue(editor.isExpanded());
      EditorTextField expanded = editor.getTextField();
      expanded.addNotify();
      assertNotNull(expanded.getEditor(true));
      assertFalse(expanded.getEditor().isOneLineMode());
      checkExpectedText(expanded, """
        -XX:Abc="hello world"
        -XX<caret>:Def=123""");
      editor.collapse();

      expanded.removeNotify();
      origField.removeNotify();
    });
  }

  private static void checkExpectedText(EditorTextField expanded, String expected) {
    int offset = expanded.getEditor().getCaretModel().getOffset();
    String expandedText = expanded.getText();
    String expandedTextWithCaret = expandedText.substring(0, offset) + "<caret>" + expandedText.substring(offset);
    assertEquals(expected, expandedTextWithCaret);
  }
}
