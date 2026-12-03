// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find;

import com.intellij.codeInsight.hint.EditorHintListener;
import com.intellij.find.impl.livePreview.LivePreview;
import com.intellij.find.impl.livePreview.LivePreviewController;
import com.intellij.find.impl.livePreview.SearchResults;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.registry.RegistryValue;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.EditorOpenTestUtil;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.EditorMouseFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.opentest4j.AssertionFailedError;

import java.awt.Point;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Arrays;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class FindInEditorTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  private LivePreviewController myLivePreviewController;
  private FindModel myFindModel;

  private ByteArrayOutputStream myOutputStream;

  private Disposable myTestRootDisposable;
  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    myTestRootDisposable = codeInsightFixture.get().getTestRootDisposable();

    myFindModel = new FindModel();

    myOutputStream = new ByteArrayOutputStream();
    LivePreview.ourTestOutput = new PrintStream(myOutputStream);
    EditorHintListener listener = new EditorHintListener() {
      @Override
      public void hintShown(@NotNull Editor editor, @NotNull LightweightHint hint, int flags, @NotNull HintHint hintInfo) {
        LivePreview.processNotFound();
      }
    };
    ApplicationManager.getApplication().getMessageBus().connect(myTestRootDisposable).subscribe(EditorHintListener.TOPIC, listener);
  }

  @AfterEach
  void tearDown() {
    myFindModel = null;
    myOutputStream = null;
    myLivePreviewController = null;
  }

  private void initFind() {
    initFind(codeInsightFixture.get().getEditor());
  }

  private void initFind(Editor editor) {
    SearchResults searchResults = new SearchResults(editor, editor.getProject());
    myLivePreviewController = new LivePreviewController(searchResults, null, myTestRootDisposable);
    myFindModel.addObserver(findModel -> myLivePreviewController.updateInBackground(myFindModel, true));
    myLivePreviewController.on();
  }

  @Test
  public void testBasicFind() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("ab");
      initFind();
      myFindModel.setStringToFind("a");
      checkResults();
      myFindModel.setStringToFind("a2");
      assertFalse(myFixture.getEditor().getSelectionModel().hasSelection());
    });
  }

  @Test
  public void testEmacsLikeFallback() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("a\nab");
      initFind();
      myFindModel.setStringToFind("a");
      myFindModel.setStringToFind("ab");
      myFindModel.setStringToFind("a");
      checkResults();
    });
  }

  @Test
  public void testKeepSelection() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("""
                          one
                          two
                          three
                          four""");
      initFind();
      myFindModel.setStringToFind("two");
      myFixture.checkResult("""
                          one
                          <selection>two</selection>
                          three
                          four""");
      myFixture.getEditor().getSelectionModel().setSelection(2, 10);
      myFindModel.setGlobal(false); // search in selection
      myFindModel.setStringToFind("twox");
      myFixture.checkResult("""
                          on<selection>e
                          two
                          th</selection>ree
                          four""");
    });
  }
  
  @Test
  public void testZeroWidthRegexpAtEndOfFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("a\nb\nc");
      initFind();
      myFindModel.setRegularExpressions(true);
      myFindModel.setStringToFind("$");
      checkResults();
    });
  }
  
  @Test
  public void testSearchAdjacentOccurrences() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("testtest");
      initFind();
      myFindModel.setRegularExpressions(true);
      myFindModel.setStringToFind("test");
      checkResults();
    });
  }

  @Test
  public void testReplacementWithEmptyString() throws FindManager.MalformedReplacementStringException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      RegistryValue value = Registry.get("ide.find.show.replacement.hint.for.simple.regexp");
      try {
        value.setValue(true);
        configureFromText("a");
        initFind();

        myFindModel.setRegularExpressions(true);
        myFindModel.setStringToFind("a");
        myFindModel.setStringToReplace("");
        myFindModel.setReplaceState(true);

        myLivePreviewController.performReplace();
        checkResults();
      }
      finally {
        value.resetToDefault();
      }
    });
  }

  @Test
  public void testReplaceShouldNotSkip() throws FindManager.MalformedReplacementStringException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("""
                          <selection>meteor
                          meteor
                          meteor
                          meteor
                          meteor</selection>
                          """);
      initFind();

      myFindModel.setGlobal(false); // search in selection
      myFindModel.setStringToFind("meteor");
      myFindModel.setStringToReplace(".");
      myFindModel.setReplaceState(true);


      myLivePreviewController.performReplace();
      myLivePreviewController.performReplace();
      myLivePreviewController.performReplace();
      checkResults();
    });
  }

  @Test
  public void testNoPreviewReplacementWithEmptyString() throws FindManager.MalformedReplacementStringException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      RegistryValue value = Registry.get("ide.find.show.replacement.hint.for.simple.regexp");
      try {
        value.setValue(false);
        configureFromText("a");
        initFind();

        myFindModel.setRegularExpressions(true);
        myFindModel.setStringToFind("a");
        myFindModel.setStringToReplace("");
        myFindModel.setReplaceState(true);

        myLivePreviewController.performReplace();
        checkResults();
      }
      finally {
        value.resetToDefault();
      }
    });
  }

  @Test
  public void testSecondFind() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("<selection>a<caret></selection> b b a");
      invokeFind();
      new EditorMouseFixture((EditorImpl)myFixture.getEditor()).doubleClickAt(0, 3);
      invokeFind();
      myFixture.checkResult("a <selection>b<caret></selection> b a");
    });
  }

  @Test
  public void testSecondRegexReplaceShowsPopup() throws FindManager.MalformedReplacementStringException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      RegistryValue value = Registry.get("ide.find.show.replacement.hint.for.simple.regexp");
      try {
        value.setValue(true);
        configureFromText("<caret> aba");
        initFind();
        myFindModel.setRegularExpressions(true);
        myFindModel.setStringToFind("a");
        myFindModel.setStringToReplace("c");
        myFindModel.setReplaceState(true);
        myLivePreviewController.performReplace();
        checkResults();
      }
      finally {
        value.resetToDefault();
      }
    });
  }

  @Test
  public void testNoPreviewSecondRegexReplaceShowsPopup() throws FindManager.MalformedReplacementStringException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      RegistryValue value = Registry.get("ide.find.show.replacement.hint.for.simple.regexp");
      try {
        value.setValue(false);
        configureFromText("<caret> aba");
        initFind();
        myFindModel.setRegularExpressions(true);
        myFindModel.setStringToFind("a");
        myFindModel.setStringToReplace("c");
        myFindModel.setReplaceState(true);
        myLivePreviewController.performReplace();
        checkResults();
      }
      finally {
        value.resetToDefault();
      }
    });
  }

  @Test
  public void testMalformedRegex() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("<caret> aba");
      initFind();
      myFindModel.setRegularExpressions(true);
      myFindModel.setStringToFind("a");
      myFindModel.setStringToReplace("c$");
      myFindModel.setReplaceState(true);
      try {
        myLivePreviewController.performReplace();
        fail("There should be an exception, " + FindManager.MalformedReplacementStringException.class);
      }
      catch (FindManager.MalformedReplacementStringException e) {
        //ignore
      }
    });
  }

  @Test
  public void testUndoingReplaceBringsChangePlaceIntoView() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText("abc\n\n\n\n\nabc\n");
      EditorTestUtil.setEditorVisibleSize(myFixture.getEditor(), 100, 3);
      executeAction(IdeActions.ACTION_EDITOR_TEXT_END_WITH_SELECTION);

      EditorTestUtil.testUndoInEditor(myFixture.getEditor(), () -> {
        initFind();
        myFindModel.setReplaceState(true);
        myFindModel.setGlobal(false);
        myFindModel.setStringToFind("abc");
        myFindModel.setStringToReplace("def");

        try {
          myLivePreviewController.performReplace();
          myLivePreviewController.performReplace();
        }
        catch (FindManager.MalformedReplacementStringException e) {
          fail(e.getMessage());
        }

        executeAction(IdeActions.ACTION_UNDO);
        executeAction(IdeActions.ACTION_UNDO);

        myFixture.checkResult("abc\n\n\n\n\nabc\n");
        checkOffsetIsVisible(myFixture.getEditor(), 0);
      });
    });
  }

  private static void checkOffsetIsVisible(@NotNull Editor editor, int offset) {
    Point point = editor.offsetToXY(offset);
    assertTrue(editor.getScrollingModel().getVisibleAreaOnScrollingFinished().contains(point));
  }

  private void invokeFind() {
    executeAction(IdeActions.ACTION_FIND);
    UIUtil.dispatchAllInvocationEvents();
  }

  private void configureFromText(String text) {
    codeInsightFixture.get().configureByText("file.txt", text);
  }

  private void checkResults() {
    String name = myTestName;
    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + "/editor/findInEditor/" + name + ".gold", myOutputStream.toString());
  }

  /**
   * Runs the action in the editor of the fixture in a command, as {@code LightPlatformCodeInsightTestCase.executeAction} did.
   */
  private void executeAction(@NotNull String actionId) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    Editor editor = myFixture.getEditor();
    CommandProcessor.getInstance()
      .executeCommand(myFixture.getProject(), () -> EditorTestUtil.executeAction(editor, actionId, true), "", null, editor.getDocument());
    EditorOpenTestUtil.awaitPendingNavigationAndEditorOpenIfEnabled(myFixture.getProject());
  }

  private static @NotNull String getTestDataPath() {
    return Path.of(PathManager.getCommunityHomePath(), "platform/lang-impl/testData").toString();
  }

  @Test
  public void testSearchAreaUnion() {
    SearchResults.SearchArea emptyArea = new SearchResults.SearchArea(new int[]{}, new int[]{});
    SearchResults.SearchArea area1 = new SearchResults.SearchArea(new int[]{10, 90}, new int[]{30, 95});
    SearchResults.SearchArea area2 = new SearchResults.SearchArea(new int[]{5, 25}, new int[]{15, 45});
    SearchResults.SearchArea area3 = new SearchResults.SearchArea(new int[]{5, 10, 85}, new int[]{6, 12, 90});

    assertSameSearchAreas(area1.union(area1), area1);
    assertSameSearchAreas(area2.union(area2), area2);
    assertSameSearchAreas(area3.union(area3), area3);

    assertSameSearchAreas(area1.union(area2), area2.union(area1));
    assertSameSearchAreas(area1.union(area3), area3.union(area1));
    assertSameSearchAreas(area2.union(area3), area3.union(area2));

    assertSameSearchAreas(new SearchResults.SearchArea(new int[]{5, 90}, new int[]{45, 95}),
                          area1.union(area2));
    assertSameSearchAreas(new SearchResults.SearchArea(new int[]{5, 10, 85}, new int[]{6, 30, 95}),
                          area1.union(area3));
    assertSameSearchAreas(new SearchResults.SearchArea(new int[]{5, 25, 85}, new int[]{15, 45, 90}),
                          area2.union(area3));

    assertSameSearchAreas(new SearchResults.SearchArea(new int[]{5, 85}, new int[]{45, 95}),
                          area1.union(area2).union(area3));

    assertSameSearchAreas(emptyArea, emptyArea.union(emptyArea));
    assertSameSearchAreas(area1, emptyArea.union(area1));
    assertSameSearchAreas(area1, area1.union(emptyArea));
  }

  private static void assertSameSearchAreas(SearchResults.SearchArea expected,
                                            SearchResults.SearchArea actual) {
    if (Arrays.equals(expected.startOffsets(), actual.startOffsets()) &&
        Arrays.equals(expected.endOffsets(), actual.endOffsets())) {
      return;
    }

    throw new AssertionFailedError(null,
                                   "startOffsets:\n" +
                                   StringUtil.join(expected.startOffsets(), "\n") +
                                   "\n\nendOffsets:\n" +
                                   StringUtil.join(expected.endOffsets(), "\n"),
                                   "startOffsets:\n" +
                                   StringUtil.join(actual.startOffsets(), "\n") +
                                   "\n\nendOffsets:\n" +
                                   StringUtil.join(actual.endOffsets(), "\n"));
  }
}
