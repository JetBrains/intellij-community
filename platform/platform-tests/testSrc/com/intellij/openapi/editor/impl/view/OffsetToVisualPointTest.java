// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.EditorModelFixture;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;

import static com.intellij.openapi.editor.impl.EditorModelFixtureKt.editorModelFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks that {@link EditorCoordinateMapper#offsetToVisualPoint} gives the visual position of
 * {@link EditorView#offsetToVisualPosition} and the x of {@link EditorView#visualPositionToXY} for each offset.
 */
@TestApplication
public class OffsetToVisualPointTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<EditorModelFixture> editorFixture = editorModelFixture(codeInsightModuleFixture(projectFixture));

  private EditorModelFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = editorFixture.get();
  }

  @Test
  public void testIndentsOfSpacesAndTabs() {
    myFixture.runTest(() -> {
      myFixture.initText("  a\n\tb\n \t c\n\n    d e f\n\t\t\n   ");
      assertEquals(offsetCount(), checkAllOffsets(), "the one pass answers each offset of plain text");
    });
  }

  @Test
  public void testCollapsedFoldRegions() {
    myFixture.runTest(() -> {
      myFixture.initText("  f(\n    a\n  ) {\n    b\n  } else {\n    c\n  }\nxy zw\n  tail");
      myFixture.addCollapsedFoldRegion(4, 13, "...");
      myFixture.addCollapsedFoldRegion(15, 26, "{...}");
      myFixture.addCollapsedFoldRegion(35, 37, "");
      myFixture.addCollapsedFoldRegion(46, 47, "");
      myFixture.addCollapsedFoldRegion(52, 53, "•");
      myFixture.addInlay(37);
      assertTrue(checkAllOffsets() > 0);
      assertOnePass(13); // the end of the fold that joins the lines
      assertOnePass(25); // inside the fold of the block
    });
  }

  @Test
  public void testFoldRegionAtLineStart() {
    myFixture.runTest(() -> {
      myFixture.initText("  a\n    b\n    c\n  d\n");
      myFixture.addCollapsedFoldRegion(0, 6, "...");
      myFixture.addCollapsedFoldRegion(14, 16, "");
      assertTrue(checkAllOffsets() > 0);
    });
  }

  @Test
  public void testInlays() {
    myFixture.runTest(() -> {
      myFixture.initText("  a b\n    c\n\td\n  e\n");
      myFixture.addInlay(0);
      myFixture.addInlay(2);
      myFixture.addInlay(2, true);
      myFixture.addInlay(4, 7);
      myFixture.addInlay(6);
      myFixture.addInlay(10, true);
      myFixture.addInlay(12);
      myFixture.addInlay(12);
      myFixture.addAfterLineEndInlay(5, 13);
      myFixture.addAfterLineEndInlay(5, 9);
      myFixture.addBlockInlay(6, true, 30);
      assertTrue(checkAllOffsets() > 0);
    });
  }

  @Test
  public void testSoftWraps() {
    myFixture.runTest(() -> {
      myFixture.initText("  aaaa bbbb cccc dddd\n    eeee ffff gggg hhhh\n\tiiii jjjj kkkk\n");
      myFixture.configureSoftWraps(8);
      assertTrue(checkAllOffsets() > 0);
    });
  }

  @Test
  public void testSoftWrapsWithoutCustomIndent() {
    myFixture.runTest(() -> {
      myFixture.initText("  aaaa bbbb cccc dddd\n    eeee ffff gggg hhhh\n");
      myFixture.configureSoftWraps(8, false);
      myFixture.addInlay(9);
      assertTrue(checkAllOffsets() > 0);
    });
  }

  @Test
  public void testRightToLeftText() {
    myFixture.runTest(() -> {
      myFixture.initText("  ab אבג cd\n  דה x\nالع 12 ب\n  א b\n");
      assertTrue(checkAllOffsets() > 0);
    });
  }

  @Test
  public void testRightToLeftTextWithInlays() {
    myFixture.runTest(() -> {
      myFixture.initText("  \u05d0\u05d1 \u05d2\u05d3 x\n\u05d4\u05d5 y\n");
      myFixture.addInlay(2);
      myFixture.addInlay(4);
      myFixture.addInlay(5, true);
      myFixture.addInlay(7);
      myFixture.addInlay(10);
      myFixture.addInlay(12, true);
      assertTrue(checkAllOffsets() > 0);
    });
  }

  @Test
  public void testRightAlignment() {
    myFixture.runTest(() -> {
      myFixture.initText("  a\n    bb\n\tccc\n");
      EditorImpl editor = (EditorImpl)myFixture.getEditor();
      editor.getContentComponent().setSize(1000, 100);
      editor.setHorizontalTextAlignment(EditorImpl.TEXT_ALIGNMENT_RIGHT);
      try {
        assertEquals(offsetCount(), checkAllOffsets(), "the one pass answers each offset of a right-aligned editor");
      } finally {
        editor.setHorizontalTextAlignment(EditorImpl.TEXT_ALIGNMENT_LEFT);
      }
    });
  }

  @Test
  public void testCustomFoldRegion() {
    myFixture.runTest(() -> {
      myFixture.initText("  a\n    b\n    c\n  d\n");
      myFixture.addCustomFoldRegion(1, 2);
      assertTrue(checkAllOffsets() > 0);
    });
  }

  @Test
  public void testPrefixText() {
    myFixture.runTest(() -> {
      myFixture.initText("  a\n    b\n");
      EditorImpl editor = (EditorImpl)myFixture.getEditor();
      editor.setPrefixTextAndAttributes(">>> ", new TextAttributes(Color.black, null, null, null, Font.PLAIN));
      assertEquals(offsetCount(), checkAllOffsets(), "the one pass answers each offset after a prefix");
    });
  }

  @Test
  public void testSurrogatePairs() {
    myFixture.runTest(() -> {
      myFixture.initText("a😀b\n  😀\n");
      assertTrue(checkAllOffsets() > 0);
    });
  }

  @Test
  public void testEmptyText() {
    myFixture.runTest(() -> {
      myFixture.initText("");
      assertEquals(offsetCount(), checkAllOffsets(), "the one pass answers the offset of the empty text");
    });
  }

  /**
   * Checks that the one pass answers {@code offset}. {@link #checkAllOffsets} checks the answer.
   */
  private void assertOnePass(int offset) {
    EditorView view = ((EditorImpl)myFixture.getEditor()).getView();
    DocumentText document = view.getDocument().getDocumentText();
    view.offsetToVisualPosition(offset, false, false);
    assertNotNull(new EditorCoordinateMapper(view).offsetToVisualPointInOnePass(document, offset), "offset " + offset);
  }

  private int offsetCount() {
    return myFixture.getEditor().getDocument().getTextLength() + 1;
  }

  /**
   * Checks each offset of the editor. Returns the number of offsets that the one pass answers.
   */
  private int checkAllOffsets() {
    EditorView view = ((EditorImpl)myFixture.getEditor()).getView();
    EditorCoordinateMapper mapper = new EditorCoordinateMapper(view);
    DocumentText document = view.getDocument().getDocumentText();
    int onePassCount = 0;
    for (int offset = 0; offset <= document.length(); offset++) {
      VisualPosition expectedPosition = view.offsetToVisualPosition(offset, false, false);
      double expectedX = view.visualPositionToXY(expectedPosition).getX();
      String message = "offset " + offset + " of " + document.chars();
      VisualPoint point = view.offsetToVisualPoint(offset);
      assertPoint(expectedPosition, expectedX, point, message);
      VisualPoint onePassPoint = mapper.offsetToVisualPointInOnePass(document, offset);
      if (onePassPoint != null) {
        assertPoint(expectedPosition, expectedX, onePassPoint, message);
        onePassCount++;
      }
    }
    return onePassCount;
  }

  private static void assertPoint(VisualPosition expectedPosition, double expectedX, VisualPoint point, String message) {
    VisualPosition position = point.position();
    assertEquals(expectedPosition.line, position.line, message);
    assertEquals(expectedPosition.column, position.column, message);
    assertEquals(expectedPosition.leansRight, position.leansRight, message);
    assertEquals(expectedX, point.x(), message);
  }
}
