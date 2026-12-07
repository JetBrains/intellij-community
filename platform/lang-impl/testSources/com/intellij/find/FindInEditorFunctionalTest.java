// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find;

import com.intellij.BundleBase;
import com.intellij.find.editorHeaderActions.AddOccurrenceAction;
import com.intellij.find.editorHeaderActions.RemoveOccurrenceAction;
import com.intellij.find.editorHeaderActions.ToggleFindInSelectionAction;
import com.intellij.find.impl.livePreview.EditorLivePreviewPresentation;
import com.intellij.find.impl.livePreview.LivePreview;
import com.intellij.find.impl.livePreview.LivePreviewController;
import com.intellij.find.impl.livePreview.LivePreviewPresentation;
import com.intellij.find.impl.livePreview.SearchResults;
import com.intellij.ide.DataManager;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.ActionButtonComponent;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.Shortcut;
import com.intellij.openapi.actionSystem.ShortcutSet;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.ActionButton;
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl;
import com.intellij.openapi.application.ApplicationBundle;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.ex.MarkupModelEx;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.keymap.KeymapUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.TextWithMnemonic;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.ExperimentalUI;
import com.intellij.util.ArrayUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.ComponentWithEmptyText;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import java.awt.Color;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.intellij.find.FindInEditorTestFixtureKt.findInEditorFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FindInEditorFunctionalTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<FindInEditorTestFixture> findFixture = findInEditorFixture(projectFixture);

  @AfterEach
  void tearDown() {
    EdtTestUtil.runInEdtAndWait(() -> {
      EditorSearchSession component = findFixture.get().getEditorSearchComponent();
      if (component != null) {
        FindModel model = component.getFindModel();
        model.setRegularExpressions(false);
        model.setWholeWordsOnly(false);
        model.setCaseSensitive(false);
      }
    });
  }

  @Test
  public void testFindInSelection() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      if (ExperimentalUI.isNewUI()) {
        // in new ui EditorSearchSession contains another actions
        // TODO: rewrite test
        return;
      }
      String origText = "first foo\n<selection>foo bar baz\nbaz bar foo</selection>\nlast foo";
      fixture.init(origText);
      fixture.initFind();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      SearchReplaceComponent component = session.getComponent();
      Editor editor = fixture.getEditor();
      assertSame(editor, session.getEditor());
      for (ActionToolbarImpl toolbar : UIUtil.findComponentsOfType(component, ActionToolbarImpl.class)) {
        PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync());
      }
      Map<Class<?>, ActionButton> actions = UIUtil.findComponentsOfType(component, ActionButton.class).stream()
        .collect(Collectors.toMap(button -> button.getAction().getClass(), Function.identity(), (a, b) -> null));
      model.setGlobal(false);// 'Find' action puts multiline text in search field (in contrast to 'Replace' action)
      assertFalse(model.isGlobal()); // multiline selection = no-global
      assertEquals(ActionButtonComponent.PUSHED, actions.get(ToggleFindInSelectionAction.class).getPopState());
      assertFalse(actions.get(AddOccurrenceAction.class).isEnabled());
      assertFalse(actions.get(RemoveOccurrenceAction.class).isEnabled());
      ShortcutSet shortcuts = actions.get(ToggleFindInSelectionAction.class).getAction().getShortcutSet();
      assertEquals(ActionManager.getInstance().getAction(IdeActions.ACTION_TOGGLE_FIND_IN_SELECTION_ONLY).getShortcutSet(), shortcuts);

      model.setStringToFind("foo");
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 1, 2), component.getStatusText());
      fixture.checkResultByText(origText);

      model.setGlobal(true);
      assertEquals(ActionButtonComponent.NORMAL, actions.get(ToggleFindInSelectionAction.class).getPopState());
      assertTrue(actions.get(AddOccurrenceAction.class).isEnabled());
      assertTrue(actions.get(RemoveOccurrenceAction.class).isEnabled());
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 2, 4), component.getStatusText());
      fixture.checkResultByText("""
                          first foo
                          <selection>foo</selection> bar baz
                          baz bar foo
                          last foo""");
      model.setGlobal(false); // restore selection
      fixture.checkResultByText(origText);
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 1, 2), component.getStatusText());
      // React on selection change
      editor.getSelectionModel().setSelection(0, editor.getDocument().getLineEndOffset(2));
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 2, 3), component.getStatusText());
      editor.getSelectionModel().removeSelection();
      assertEquals(ApplicationBundle.message("editorsearch.noselection"), component.getStatusText());

      fixture.closeFind();
      fixture.init(origText);
      editor.getSelectionModel().removeSelection();
      fixture.initFind();
      session = fixture.getEditorSearchComponent();
      model = session.getFindModel();
      assertEquals("foo", model.getStringToFind());

      fixture.closeFind();
      fixture.init(origText);
      fixture.initFind();
      session = fixture.getEditorSearchComponent();
      model = session.getFindModel();
      assertEquals("foo bar baz\nbaz bar foo", editor.getSelectionModel().getSelectedText());
      assertEquals(editor.getSelectionModel().getSelectedText(), model.getStringToFind());//Don't use multilite selection as string to find
    });
  }

  @Test
  public void testFindEmptyText() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      String origText = "first foo\n<selection>foo bar baz\nbaz bar foo</selection>\nlast foo";
      fixture.init(origText);
      fixture.initFind();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      SearchReplaceComponent component = session.getComponent();
      model.setStringToFind("");
      model.setGlobal(false);
      Shortcut shortcut = ArrayUtil.getFirstElement(ActionManager.getInstance().getAction(IdeActions.ACTION_TOGGLE_FIND_IN_SELECTION_ONLY).getShortcutSet().getShortcuts());
      if (shortcut != null) {
        assertEquals(ApplicationBundle.message("editorsearch.in.selection.with.hint", KeymapUtil.getShortcutText(shortcut)),
                     ((ComponentWithEmptyText)component.getSearchTextComponent()).getEmptyText().getText());
      } else {
        assertEquals(ApplicationBundle.message("editorsearch.in.selection"),
                     ((ComponentWithEmptyText)component.getSearchTextComponent()).getEmptyText().getText());

      }
      fixture.getEditor().getSelectionModel().removeSelection();
      assertEquals(ApplicationBundle.message("editorsearch.in.selection"), ((ComponentWithEmptyText)component.getSearchTextComponent()).getEmptyText().getText());
    });
  }

  @Test
  public void testLivePreviewReusesTheCursorHighlighter() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("foo bar foo");
      SearchResults searchResults = new SearchResults(fixture.getEditor(), fixture.getCodeInsight().getProject());
      LivePreviewController controller = new LivePreviewController(searchResults, null, fixture.getCodeInsight().getTestRootDisposable());
      FindModel findModel = new FindModel();
      findModel.setStringToFind("foo");
      controller.updateInBackground(findModel, false);
      EditorColorsScheme scheme = (EditorColorsScheme)EditorColorsManager.getInstance().getGlobalScheme().clone();
      LivePreviewPresentation presentation = new EditorLivePreviewPresentation(scheme);
      LivePreview preview = new LivePreview(searchResults, presentation);
      try {
        RangeHighlighter cursor = findCursorHighlighter(presentation);
        assertNotNull(cursor);
        assertEquals(0, cursor.getStartOffset());
        preview.searchResultsUpdated(searchResults);
        assertSame(cursor, findCursorHighlighter(presentation));

        fixture.getEditor().getCaretModel().moveToOffset(8);
        assertFalse(cursor.isValid());
        cursor = findCursorHighlighter(presentation);
        assertNotNull(cursor);
        assertEquals(8, cursor.getStartOffset());

        Color color = Color.RED.equals(scheme.getColor(EditorColors.CARET_COLOR)) ? Color.BLUE : Color.RED;
        scheme.setColor(EditorColors.CARET_COLOR, color);
        preview.globalSchemeChange(scheme);
        assertFalse(cursor.isValid());
        cursor = findCursorHighlighter(presentation);
        assertNotNull(cursor);
        assertEquals(color, cursor.getTextAttributes(fixture.getEditor().getColorsScheme()).getEffectColor());

        cursor.dispose();
        preview.searchResultsUpdated(searchResults);
        assertNotNull(findCursorHighlighter(presentation));

        findModel.setStringToFind("missing");
        controller.updateInBackground(findModel, false);
        assertNull(findCursorHighlighter(presentation));
      }
      finally {
        preview.dispose();
      }
    });
  }

  @Test
  public void testLivePreviewReusesOccurrenceHighlightersAfterDocumentChanges() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("foo bar foo bar foo bar foo");
      SearchResults searchResults = new SearchResults(fixture.getEditor(), fixture.getCodeInsight().getProject());
      searchResults.setChunkMatchLimit(1);
      LivePreviewController controller = new LivePreviewController(searchResults, null, fixture.getCodeInsight().getTestRootDisposable());
      EditorColorsScheme scheme = (EditorColorsScheme)EditorColorsManager.getInstance().getGlobalScheme().clone();
      LivePreviewPresentation presentation = new EditorLivePreviewPresentation(scheme);
      LivePreview preview = new LivePreview(searchResults, presentation);
      try {
        FindModel findModel = new FindModel();
        findModel.setStringToFind("foo");
        controller.updateInBackground(findModel, false);
        List<RangeHighlighter> occurrences = findOccurrenceHighlighters(presentation);
        assertEquals(4, occurrences.size());

        preview.searchResultsUpdated(searchResults);
        assertThat(findOccurrenceHighlighters(presentation)).containsExactlyInAnyOrderElementsOf(occurrences);

        searchResults.setChunkMatchLimit(Integer.MAX_VALUE);
        WriteCommandAction.runWriteCommandAction(fixture.getCodeInsight().getProject(), () -> fixture.getEditor().getDocument().insertString(0, "bar "));
        controller.updateInBackground(findModel, false);
        assertThat(findOccurrenceHighlighters(presentation)).containsExactlyInAnyOrderElementsOf(occurrences);
        for (RangeHighlighter highlighter : occurrences) {
          assertTrue(highlighter.isValid());
          assertEquals("foo", fixture.getEditor().getDocument().getText(highlighter.getTextRange()));
        }

        findModel.setStringToFind("missing");
        controller.updateInBackground(findModel, false);
        assertThat(findOccurrenceHighlighters(presentation)).isEmpty();
        for (RangeHighlighter highlighter : occurrences) {
          assertFalse(highlighter.isValid());
        }
      }
      finally {
        preview.dispose();
      }
    });
  }

  @Test
  public void testLivePreviewDoesNotDuplicateEmptyMatchesAcrossChunks() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("bar foo bar foo bar foo bar foo");
      SearchResults searchResults = new SearchResults(fixture.getEditor(), fixture.getCodeInsight().getProject());
      searchResults.setChunkMatchLimit(1);
      LivePreviewController controller = new LivePreviewController(searchResults, null, fixture.getCodeInsight().getTestRootDisposable());
      EditorColorsScheme scheme = (EditorColorsScheme)EditorColorsManager.getInstance().getGlobalScheme().clone();
      LivePreviewPresentation presentation = new EditorLivePreviewPresentation(scheme);
      LivePreview preview = new LivePreview(searchResults, presentation);
      try {
        searchResults.setChunkHook(() -> {
          List<RangeHighlighter> highlighters = findEmptyMatchHighlighters(presentation);
          assertEquals(highlighters.size(), highlighters.stream().map(RangeHighlighter::getTextRange).distinct().count());
        });
        FindModel findModel = new FindModel();
        findModel.setStringToFind("(?=foo)");
        findModel.setRegularExpressions(true);
        controller.updateInBackground(findModel, false);
        assertEquals(4, findEmptyMatchHighlighters(presentation).size());
      }
      finally {
        searchResults.setChunkHook(null);
        preview.dispose();
      }
    });
  }

  @Test
  public void testLivePreviewReusesMatchingHighlighterWhenRangesCollapse() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("foo foo");
      SearchResults searchResults = new SearchResults(fixture.getEditor(), fixture.getCodeInsight().getProject());
      LivePreviewController controller = new LivePreviewController(searchResults, null, fixture.getCodeInsight().getTestRootDisposable());
      EditorColorsScheme scheme = (EditorColorsScheme)EditorColorsManager.getInstance().getGlobalScheme().clone();
      LivePreviewPresentation presentation = new EditorLivePreviewPresentation(scheme);
      LivePreview preview = new LivePreview(searchResults, presentation);
      try {
        FindModel findModel = new FindModel();
        findModel.setStringToFind("(?=foo)");
        findModel.setRegularExpressions(true);
        controller.updateInBackground(findModel, false);
        List<RangeHighlighter> highlighters = findEmptyMatchHighlighters(presentation);
        assertEquals(2, highlighters.size());
        RangeHighlighter first = highlighters.get(0);
        RangeHighlighter second = highlighters.get(1);
        ((MarkupModelEx)fixture.getEditor().getMarkupModel()).setRangeHighlighterAttributes(first, presentation.getExcludedAttributes());

        WriteCommandAction.runWriteCommandAction(fixture.getCodeInsight().getProject(), () -> fixture.getEditor().getDocument().deleteString(0, 4));
        assertTrue(first.isValid());
        assertTrue(second.isValid());
        assertEquals(first.getTextRange(), second.getTextRange());
        controller.updateInBackground(findModel, false);

        assertThat(findEmptyMatchHighlighters(presentation)).containsExactlyInAnyOrderElementsOf(List.of(second));
        assertFalse(first.isValid());
        assertTrue(second.isValid());
      }
      finally {
        preview.dispose();
      }
    });
  }

  private List<RangeHighlighter> findEmptyMatchHighlighters(LivePreviewPresentation presentation) {
    return ContainerUtil.filter(findFixture.get().getEditor().getMarkupModel().getAllHighlighters(),
                                highlighter -> presentation.getEmptyRangeAttributes().equals(
                                  highlighter.getTextAttributes(findFixture.get().getEditor().getColorsScheme())));
  }

  private List<RangeHighlighter> findOccurrenceHighlighters(LivePreviewPresentation presentation) {
    return ContainerUtil.filter(findFixture.get().getEditor().getMarkupModel().getAllHighlighters(),
                                highlighter -> highlighter.getLayer() == presentation.getDefaultLayer() &&
                                               presentation.getDefaultAttributes().equals(
                                                 highlighter.getTextAttributes(findFixture.get().getEditor().getColorsScheme())));
  }

  private RangeHighlighter findCursorHighlighter(LivePreviewPresentation presentation) {
    return ContainerUtil.find(findFixture.get().getEditor().getMarkupModel().getAllHighlighters(),
                              highlighter -> presentation.getCursorAttributes().equals(
                                highlighter.getTextAttributes(findFixture.get().getEditor().getColorsScheme())));
  }

  @Test
  public void testFindToggleInSelection() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      String origText = "first foo\n<selection>foo bar baz\nbaz bar foo</selection>\nlast foo";
      fixture.init(origText);
      fixture.initFind();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      assertTrue(model.isGlobal());
      assertEquals("foo bar baz\nbaz bar foo", model.getStringToFind());
      model.setGlobal(false);
      assertEquals("", model.getStringToFind());
    });
  }
  @Test
  public void testReplaceToggleInSelection() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      String origText = "first foo\n<selection>foo bar baz\nbaz bar foo</selection>\nlast foo";
      fixture.init(origText);
      fixture.initReplace();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      assertFalse(model.isGlobal());
      assertEquals("", model.getStringToFind());
      model.setGlobal(true);
      assertEquals("foo bar baz\nbaz bar foo", model.getStringToFind());
      model.setGlobal(false);
      assertEquals("", model.getStringToFind());
    });
  }

  @Test
  public void testFindSingleWord() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      String origText = "first foo\n<selection>foo</selection> bar baz\nbaz bar foo\nlast foo";
      fixture.init(origText);
      fixture.initFind();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      assertEquals("foo", model.getStringToFind());
      assertTrue(model.isGlobal());
    });
  }

  @Test
  public void testFindSetTextInField() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      String origText = "first foo\nfoo bar baz\nbaz bar foo\nlast foo";
      fixture.init(origText);
      fixture.initFind();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      session.setTextInField("baz bar");
      assertEquals("baz bar", model.getStringToFind());
      assertEquals("baz bar", session.getComponent().getSearchTextComponent().getText());
    });
  }

  public void testReplaceActionButtonsDoNotShowMnemonicMarkers() {
    init("foo");
    initReplace();
    SearchReplaceComponent component = getEditorSearchComponent().getComponent();
    for (ActionToolbarImpl toolbar : UIUtil.findComponentsOfType(component, ActionToolbarImpl.class)) {
      PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync());
    }

    String expectedText = TextWithMnemonic.parse(ApplicationBundle.message("editorsearch.replace.all.action.text")).getText();
    assertNotNull(ContainerUtil.find(UIUtil.findComponentsOfType(component, JButton.class),
                                    button -> expectedText.equals(button.getText())));
    for (JButton button : UIUtil.findComponentsOfType(component, JButton.class)) {
      String text = button.getText();
      if (text != null) {
        assertFalse(text, text.contains(BundleBase.MNEMONIC_STRING));
      }
    }
  }

  private static ActionButton findActionButton(JComponent component, @NonNls @NotNull String bundleKey) {
    String text = TextWithMnemonic.parse(FindBundle.message(bundleKey)).getText();
    return ContainerUtil.find(UIUtil.findComponentsOfType(component, ActionButton.class),
                              button -> {
                                return text.equals(button.getAction().getTemplatePresentation().getText());
                              });
  }

  @Test
  public void testFindRegexp() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      String origText = "first foo\nfoo bar baz\nbaz bar foo\nlast foo";
      fixture.init(origText);
      fixture.initFind();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      SearchReplaceComponent component = session.getComponent();
      ActionButton actionButton = findActionButton(component, "find.regex");
      assertFalse(model.isRegularExpressions()); // default is false
      assertFalse(actionButton.isSelected());
      model.setStringToFind("[");
      assertEquals(ApplicationBundle.message("editorsearch.matches", 0), component.getStatusText());

      model.setRegularExpressions(true);
      assertTrue(actionButton.isSelected());
      assertEquals(FindBundle.message(SearchSession.INCORRECT_REGEXP_MESSAGE_KEY), component.getStatusText());
      model.setStringToFind("|");
      assertEquals(ApplicationBundle.message("editorsearch.empty.string.matches"), component.getStatusText());
      model.setStringToFind("ba.?");
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 1, 4), component.getStatusText());
    });
  }

  @Test
  public void testFindWholeWords() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      String origText = "ab abc abcd";
      fixture.init(origText);
      fixture.initFind();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      SearchReplaceComponent component = session.getComponent();
      ActionButton actionButton = findActionButton(component, "find.whole.words");

      assertFalse(model.isWholeWordsOnly()); // default is false
      assertFalse(actionButton.isSelected());
      model.setStringToFind("abc");
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 1, 2), component.getStatusText());
      model.setWholeWordsOnly(true);
      assertTrue(actionButton.isSelected());
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 1, 1), component.getStatusText());
    });
  }

  @Test
  public void testFindCaseSensitive() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      String origText = "ab Ab AB aB";
      fixture.init(origText);
      fixture.initFind();
      EditorSearchSession session = fixture.getEditorSearchComponent();
      FindModel model = session.getFindModel();
      SearchReplaceComponent component = session.getComponent();
      ActionButton actionButton = findActionButton(component, "find.case.sensitive");

      assertFalse(model.isCaseSensitive()); // default is false
      assertFalse(actionButton.isSelected());
      model.setStringToFind("ab");
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 1, 4), component.getStatusText());
      model.setCaseSensitive(true);
      assertTrue(actionButton.isSelected());
      assertEquals(ApplicationBundle.message("editorsearch.current.cursor.position", 1, 1), component.getStatusText());
    });
  }

  @Test
  public void testSearchContextActionsDisabledWithoutSession() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      List<String> actionIds = List.of("SearchContext.Anywhere", "SearchContext.InComments", "SearchContext.InStringLiterals",
                                       "SearchContext.ExceptComments", "SearchContext.ExceptStringLiterals",
                                       "SearchContext.ExceptCommentsAndStringLiterals");
      fixture.init("some text");
      for (String actionId : actionIds) {
        AnAction action = getRegisteredAction(actionId);
        AnActionEvent event = AnActionEvent.createEvent(action, DataContext.EMPTY_CONTEXT, null, ActionPlaces.ACTION_SEARCH, ActionUiKind.NONE, null);
        ActionUtil.updateAction(action, event);
        assertFalse(event.getPresentation().isEnabled(), actionId + " must be disabled without a search session");
      }
      fixture.initFind();
      DataContext sessionContext = DataManager.getInstance().getDataContext(fixture.getEditorSearchComponent().getComponent());
      for (String actionId : actionIds) {
        AnAction action = getRegisteredAction(actionId);
        AnActionEvent event = AnActionEvent.createEvent(action, sessionContext, null, ActionPlaces.EDITOR_TOOLBAR, ActionUiKind.TOOLBAR, null);
        ActionUtil.updateAction(action, event);
        assertTrue(event.getPresentation().isEnabled(), actionId + " must be enabled in a search session");
      }
    });
  }

  private static @NotNull AnAction getRegisteredAction(String actionId) {
    AnAction action = ActionManager.getInstance().getAction(actionId);
    assertNotNull(action, actionId);
    return action;
  }

  @Test
  public void testNextFromFoldedRegion() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("<caret>first line\nsecond line");
      fixture.initFind();
      fixture.setTextToFind("line");
      fixture.checkResultByText("first <selection>line</selection>\nsecond line");
      fixture.getEditor().getFoldingModel().runBatchFoldingOperation(() ->
                                                               fixture.getEditor().getFoldingModel().addFoldRegion(0, 11, "...").setExpanded(false));
      fixture.checkResultByText("<caret>first line\nsecond line");
      fixture.nextOccurrence();
      fixture.checkResultByText("first <selection>line</selection>\nsecond line");
      fixture.nextOccurrence();
      fixture.checkResultByText("first line\nsecond <selection>line</selection>");
    });
  }

  @Test
  public void testAllHighlightersAreRemovedAfterSessionFinish() {
    FindInEditorTestFixture fixture = findFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      fixture.init("some text");
      fixture.initFind();
      fixture.setTextToFind("e");
      fixture.allOccurrences();
      assertThat(fixture.getEditor().getMarkupModel().getAllHighlighters()).isEmpty();
    });
  }
}
