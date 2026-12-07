package com.intellij.codeInsight;

import com.intellij.codeInsight.editorActions.UnSelectWordHandler;
import com.intellij.ide.DataManager;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.actionSystem.EditorAction;
import com.intellij.openapi.editor.actionSystem.EditorActionHandler;
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.platform.testFramework.core.FileComparisonFailedError;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataFile;
import com.intellij.testFramework.common.EditorCaretTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SelectWordWithoutPSITest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  private static @NotNull String getTestDataPath() {
    return PlatformTestUtil.getPlatformTestDataPath();
  }

  @Test
  public void testTest1() {
    doTest();
  }

  @Test
  public void testCamelHumps() {
    EditorSettingsExternalizable.getInstance().setCamelWords(true);
    try {
      doTest();
    }
    finally {
      EditorSettingsExternalizable.getInstance().setCamelWords(false);
    }
  }

  private void doTest() {
    doTest(false); // UnselectWordAtCaretAction is not implemented
  }

  private void doTest(boolean unselect) {
    @NonNls final String path = "/codeInsight/selectWordWithoutPSIAction/" + testName;
    runInEdtAndWait(() -> {
      final Editor editor = configureByFileWithoutPSI(path + "/before");
      try {
        int i = 1;
        while (true) {
          final String fileName = "/after" + i;
          @NonNls String resultPath = path + fileName;
          if (new File(getTestDataPath() + resultPath).exists()) {
            getHandler().execute(editor, null, DataManager.getInstance().getDataContext());
            checkResultByFile(fileName, editor, resultPath);
            i++;
          }
          else {
            break;
          }
        }
        assertTrue(i > 1);

        if (!unselect) return;

        i--;
        while (true) {
          i--;
          if (i == 0) {
            break;
          }
          final String fileName = "/after" + i;
          new UnSelectWordHandler(null).execute(editor, null, DataManager.getInstance().getDataContext());
          checkResultByFile(fileName, editor, path + fileName);
        }
      }
      finally {
        EditorFactory.getInstance().releaseEditor(editor);
      }
    });
  }

  @NotNull
  private static Editor configureByFileWithoutPSI(@TestDataFile @NonNls @NotNull String filePath) {
    try {
      final File ioFile = new File(getTestDataPath() + filePath);
      String fileText = FileUtilRt.loadFile(ioFile, CharsetToolkit.UTF8, true);
      return configureFromFileTextWithoutPSI(fileText);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  private static @NotNull Editor configureFromFileTextWithoutPSI(@NonNls @NotNull String fileText) {
    Project project = projectFixture.get();
    return WriteCommandAction.writeCommandAction(project).compute(() -> {
      Document fakeDocument = EditorFactory.getInstance().createDocument(fileText);
      EditorCaretTestUtil.CaretAndSelectionState caretsState = EditorTestUtil.extractCaretAndSelectionMarkers(fakeDocument);

      String newFileText = fakeDocument.getText();
      Document document = EditorFactory.getInstance().createDocument(newFileText);
      Editor editor = EditorFactory.getInstance().createEditor(document, project);
      ((EditorImpl)editor).setCaretActive();

      EditorTestUtil.setCaretsAndSelection(editor, caretsState);
      return editor;
    });
  }

  private static void checkResultByFile(@Nullable String message, @NotNull Editor editor, @TestDataFile @NotNull String filePath) {
    try {
      final File ioFile = new File(getTestDataPath() + filePath);
      String fileText = FileUtil.loadFile(ioFile, StandardCharsets.UTF_8);
      checkResultByTextWithoutPSI(message, editor, StringUtil.convertLineSeparators(fileText), ioFile.getPath());
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  private static void checkResultByTextWithoutPSI(@Nullable String message,
                                                  @NotNull Editor editor,
                                                  @NotNull String fileText,
                                                  @Nullable String filePath) {
    Document fakeDocument = EditorFactory.getInstance().createDocument(fileText);
    EditorCaretTestUtil.CaretAndSelectionState carets = EditorTestUtil.extractCaretAndSelectionMarkers(fakeDocument);

    String newFileText = fakeDocument.getText();
    String fileText1 = editor.getDocument().getText();
    String failMessage = message != null ? message + " [Text mismatch]" : "Text mismatch";
    if (filePath != null && !newFileText.equals(fileText1)) {
      throw new FileComparisonFailedError(failMessage, newFileText, fileText1, filePath);
    }
    assertEquals(newFileText, fileText1, failMessage);

    EditorTestUtil.verifyCaretAndSelectionState(editor, carets, message);
  }

  private static EditorActionHandler getHandler() {
    EditorAction action = (EditorAction)ActionManager.getInstance().getAction(IdeActions.ACTION_EDITOR_SELECT_WORD_AT_CARET);
    return action.getHandler();
  }
}
