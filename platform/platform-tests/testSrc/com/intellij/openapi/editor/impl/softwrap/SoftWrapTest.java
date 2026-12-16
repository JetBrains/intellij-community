// Copyright 2000-2026 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.impl.softwrap;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.SoftWrap;
import com.intellij.openapi.editor.colors.FontPreferences;
import com.intellij.openapi.editor.colors.impl.FontPreferencesImpl;
import com.intellij.openapi.editor.ex.SoftWrapChangeListener;
import com.intellij.openapi.editor.ex.SoftWrapModelEx;
import com.intellij.openapi.editor.impl.EditorModelFixture;
import com.intellij.openapi.editor.impl.SoftWrapModelImpl;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.intellij.openapi.editor.colors.FontPreferencesTest.getExistingNonDefaultFontName;
import static com.intellij.openapi.editor.impl.EditorModelFixtureKt.editorModelFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class SoftWrapTest {
  private static final int CHAR_WIDTH = EditorModelFixture.TEST_CHAR_WIDTH;
  private static final String WRAPPED_LINE = "aaaa bbbb cccc dddd eeee ffff\n"; // longer than the 10 characters of the editor
  private static final int WRAPPED_LINE_COUNT = 12;

  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<EditorModelFixture> editorFixture = editorModelFixture(codeInsightModuleFixture(projectFixture));

  private EditorModelFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = editorFixture.get();
  }

  @Test
  public void testCollapsedRegionWithLongPlaceholderAtLineStart1() {
    myFixture.runTest(() -> {
      doTestSoftWraps("<fold text='veryVeryVeryLongPlaceholder'>foo</fold>");
    });
  }

  @Test
  public void testCollapsedRegionWithLongPlaceholderAtLineStart2() {
    myFixture.runTest(() -> {
      doTestSoftWraps("<fold text='veryVeryVeryLongPlaceholder'>foo</fold><wrap>bar");
    });
  }

  @Test
  public void testCollapsedRegionWithLongPlaceholderAtLineStart3() {
    myFixture.runTest(() -> {
      doTestSoftWraps("<fold text='veryVeryVeryLongPlaceholder'>foo</fold>\nvery long <wrap>text");
    });
  }

  @Test
  public void testCollapsedRegionWithEmptyPlaceholderAtLineStart1() {
    myFixture.runTest(() -> {
      doTestSoftWraps("<fold text=''># </fold>abcdefghij<wrap>klm");
    });
  }

  @Test
  public void testCollapsedRegionWithEmptyPlaceholderAtLineStart2() {
    myFixture.runTest(() -> {
      doTestSoftWraps("<fold text=''># </fold><fold text='veryVeryVeryLongPlaceholder'>foo</fold><wrap>bar");
    });
  }

  @Test
  public void testNoWrapInsideFoldRegion() {
    myFixture.runTest(() -> {
      doTestSoftWraps("start<fold text='.....'>text with space</fold><wrap>end");
    });
  }

  @Test
  public void testChangeOfEffectiveFontFamiliesOnlyResetsSoftWraps() {
    myFixture.runTest(() -> {
      myFixture.init("some text that is long enough to wrap", PlainTextFileType.INSTANCE);
      Editor editor = myFixture.getEditor();
      EditorTestUtil.configureSoftWraps(editor, 10);
      String fontFamily = getExistingNonDefaultFontName();
      var first = new FontPreferencesImpl();
      first.register(fontFamily, 14);
      editor.getColorsScheme().setFontPreferences(first);

      var changes = new AtomicInteger();
      ((SoftWrapModelEx)editor.getSoftWrapModel()).addSoftWrapChangeListener(new SoftWrapChangeListener() {
        @Override
        public void softWrapsChanged() {
          changes.incrementAndGet();
        }

        @Override
        public void recalculationEnds() {
        }
      });
      var second = new FontPreferencesImpl();
      first.copyTo(second);
      second.setEffectiveFontFamilies(List.of(fontFamily, FontPreferences.DEFAULT_FONT_NAME));
      editor.getColorsScheme().setFontPreferences(second);

      assertTrue(changes.get() > 0, "Soft wraps were not reset");
    });
  }

  @Test
  public void testHiddenSignsReserveNoSpace() {
    myFixture.runTest(() -> {
      Editor editor = initWrappedText("aaaa bbbb cccc dddd eeee", false, false);
      assertEquals(List.of(10, 20), softWrapOffsets(editor));
      assertEquals(List.of(0, 0), wrappedLineStartXs(editor));
    });
  }

  @Test
  public void testHiddenSignsKeepTheCustomIndent() {
    myFixture.runTest(() -> {
      Editor editor = initWrappedText("  aaaa bbbb", false, true);
      assertEquals(List.of((2 + 1) * CHAR_WIDTH), wrappedLineStartXs(editor));
    });
  }

  @Test
  public void testChangeOfPaintSoftWrapsChangesTheLayout() {
    myFixture.runTest(() -> {
      Editor editor = initWrappedText("aaaa bbbb cccc dddd eeee", true, false);
      assertEquals(List.of(9, 15), softWrapOffsets(editor));
      assertEquals(List.of(CHAR_WIDTH, CHAR_WIDTH), wrappedLineStartXs(editor));
      editor.getSettings().setPaintSoftWraps(false);
      assertEquals(List.of(10, 20), softWrapOffsets(editor));
      assertEquals(List.of(0, 0), wrappedLineStartXs(editor));
      editor.getSettings().setPaintSoftWraps(true);
      assertEquals(List.of(9, 15), softWrapOffsets(editor));
      assertEquals(List.of(CHAR_WIDTH, CHAR_WIDTH), wrappedLineStartXs(editor));
    });
  }

  @Test
  public void testHiddenSignsGiveNoSpaceToTheMouse() {
    myFixture.runTest(() -> {
      Editor editor = initWrappedText("aaaa bbbb cccc dddd eeee", false, false);
      int wrapOffset = softWrapOffsets(editor).getFirst();
      int y = editor.offsetToXY(wrapOffset).y;
      assertEquals(wrapOffset, editor.logicalPositionToOffset(editor.xyToLogicalPosition(new Point(CHAR_WIDTH / 2 - 1, y))));
      assertEquals(wrapOffset + 1, editor.logicalPositionToOffset(editor.xyToLogicalPosition(new Point(CHAR_WIDTH / 2 + 1, y))));
    });
  }

  @Test
  public void testFoldBatchGivesTheSoftWrapsOfAFullRecalculation() {
    myFixture.runTest(() -> {
      Editor editor = initWrappedText(WRAPPED_LINE.repeat(WRAPPED_LINE_COUNT), true, false);
      myFixture.foldOccurrences("bbbb", ".");
      assertSoftWrapsOfFullRecalculation(editor);
    });
  }

  @Test
  public void testTypingAfterFoldsGivesTheSoftWrapsOfAFullRecalculation() {
    myFixture.runTest(() -> {
      Editor editor = initWrappedText(WRAPPED_LINE.repeat(WRAPPED_LINE_COUNT), true, false);
      myFixture.foldOccurrences("bbbb", ".");
      softWrapOffsets(editor);
      Document document = editor.getDocument();
      int deletionStart = WRAPPED_LINE.length() * 7 + WRAPPED_LINE.indexOf("cccc");
      int insertionOffset = WRAPPED_LINE.length() * 3 + 2;
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
        document.deleteString(deletionStart, deletionStart + "cccc ".length());
        document.insertString(insertionOffset, "xxxx yyyy ");
      });
      assertSoftWrapsOfFullRecalculation(editor);
    });
  }

  @Test
  public void testInlayBatchGivesTheSoftWrapsOfAFullRecalculation() {
    myFixture.runTest(() -> {
      Editor editor = initWrappedText(WRAPPED_LINE.repeat(WRAPPED_LINE_COUNT), true, false);
      softWrapOffsets(editor);
      List<Inlay<?>> inlays = new ArrayList<>();
      editor.getInlayModel().execute(true, () -> {
        for (int line = 1; line < WRAPPED_LINE_COUNT; line += 3) {
          inlays.add(EditorTestUtil.addInlay(editor, WRAPPED_LINE.length() * line + 2, false, 3 * CHAR_WIDTH));
        }
      });
      assertSoftWrapsOfFullRecalculation(editor);
      editor.getInlayModel().execute(true, () -> {
        Disposer.dispose(inlays.get(1));
      });
      assertSoftWrapsOfFullRecalculation(editor);
    });
  }

  /**
   * Checks that the soft wraps of the editor are the soft wraps of a full recalculation.
   */
  private static void assertSoftWrapsOfFullRecalculation(Editor editor) {
    List<Integer> incremental = softWrapOffsets(editor);
    ((SoftWrapModelImpl)editor.getSoftWrapModel()).getApplianceManager().recalculateAll("test");
    List<Integer> full = softWrapOffsets(editor);
    assertTrue(full.size() > WRAPPED_LINE_COUNT, "Too few soft wraps: " + full);
    assertEquals(full, incremental);
  }

  /**
   * Opens {@code text} in an editor that is 10 characters wide.
   * Each soft-wrap sign is 1 character wide, and the custom soft-wrap indent is 1 character.
   */
  private Editor initWrappedText(String text, boolean paintSoftWraps, boolean useCustomSoftWrapIndent) {
    myFixture.init(text, PlainTextFileType.INSTANCE);
    Editor editor = myFixture.getEditor();
    editor.getSettings().setPaintSoftWraps(paintSoftWraps);
    editor.getSettings().setCustomSoftWrapIndent(1);
    EditorTestUtil.configureSoftWraps(editor, 10 * CHAR_WIDTH + 1, 1000, CHAR_WIDTH, useCustomSoftWrapIndent);
    return editor;
  }

  /**
   * Returns the start offsets of the soft wraps that the next mapping of the editor uses.
   */
  private static List<Integer> softWrapOffsets(Editor editor) {
    ((SoftWrapModelImpl)editor.getSoftWrapModel()).prepareToMapping();
    List<Integer> result = new ArrayList<>();
    for (SoftWrap wrap : editor.getSoftWrapModel().getSoftWrapsForRange(0, editor.getDocument().getTextLength())) {
      result.add(wrap.getStart());
    }
    return result;
  }

  private static List<Integer> wrappedLineStartXs(Editor editor) {
    List<Integer> result = new ArrayList<>();
    for (int offset : softWrapOffsets(editor)) {
      result.add(editor.offsetToXY(offset).x);
    }
    return result;
  }

  private static final String TAGS_PATTERN = "(<fold(\\stext='([^']*)')?>)|(</fold>)|<wrap>";

  private void doTestSoftWraps(String text) {
    List<MyFoldRegion> foldRegions = new ArrayList<>();
    List<Integer> wrapPositions = new ArrayList<>();
    int foldInsertPosition = 0;
    int pos = 0;
    int docPos = 0;
    Matcher matcher = Pattern.compile(TAGS_PATTERN).matcher(text);
    StringBuilder cleanedText = new StringBuilder();
    while(matcher.find()) {
      cleanedText.append(text, pos, matcher.start());
      docPos += matcher.start() - pos;
      pos = matcher.end();
      if (matcher.group(1) != null) {       // <fold>
        foldRegions.add(foldInsertPosition++, new MyFoldRegion(docPos, matcher.group(3), matcher.group(2) != null));
      }
      else if (matcher.group(4) != null) {  // </fold>
        assertTrue(foldInsertPosition > 0, "Misplaced closing fold marker tag: " + text);
        foldRegions.get(--foldInsertPosition).endPos = docPos;
      }
      else {                                // <wrap>
        wrapPositions.add(docPos);
      }
    }
    assertEquals(0, foldInsertPosition, "Missing closing fold marker tag: " + text);
    cleanedText.append(text.substring(pos));

    myFixture.init(cleanedText.toString(), PlainTextFileType.INSTANCE);

    for (MyFoldRegion region : foldRegions) {
      FoldRegion r = myFixture.addFoldRegion(region.startPos, region.endPos, region.placeholder);
      if (region.collapse) {
        myFixture.toggleFoldRegionState(r, false);
      }
    }

    EditorTestUtil.configureSoftWraps(myFixture.getEditor(), 10);

    List<Integer> actualWrapPositions = new ArrayList<>();
    Editor editor = myFixture.getEditor();
    for (SoftWrap wrap : editor.getSoftWrapModel().getSoftWrapsForRange(0, editor.getDocument().getTextLength())) {
      actualWrapPositions.add(wrap.getStart());
    }
    assertEquals(wrapPositions, actualWrapPositions, "Wrong wrap positions");
  }

  private static final class MyFoldRegion {
    private final int startPos;
    private int endPos;
    private final String placeholder;
    private final boolean collapse;

    private MyFoldRegion(int pos, String placeholder, boolean collapse) {
      this.startPos = pos;
      this.placeholder = placeholder;
      this.collapse = collapse;
    }
  }
}
