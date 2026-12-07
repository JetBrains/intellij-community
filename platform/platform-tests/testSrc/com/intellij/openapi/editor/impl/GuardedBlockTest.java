package com.intellij.openapi.editor.impl;

import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.CommonProcessors;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class GuardedBlockTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private RangeMarker createGuard(final int start, final int end) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final Document document = myFixture.getEditor().getDocument();
    return document.createGuardedBlock(start, end);
  }

  @Test
  public void testZero() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "xxxx");
    RangeMarker guard = createGuard(0, 0);
    guard.setGreedyToLeft(true);
    guard.setGreedyToRight(true);
    checkUnableToTypeIn(0);
    checkCanTypeIn(1);
  }

  @Test
  public void testInTheMiddle() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "xxxxxxxx");
    createGuard(1, 4);
    checkUnableToTypeIn(2);
    checkCanTypeIn(0);
  }

  @Test
  public void testGreedy() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "012345678");
    {
      RangeMarker guard = createGuard(0, 5);
      guard.setGreedyToLeft(true);
      guard.setGreedyToRight(false);
    }
    {
      RangeMarker guard = createGuard(5, 6);
      guard.setGreedyToLeft(false);
      guard.setGreedyToRight(true);
    }
    checkCanTypeIn(5);
    checkUnableToTypeIn(0);
  }
  @Test
  public void testGreedyEnd() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "012345678");
    {
      RangeMarker guard = createGuard(0, 5);
      guard.setGreedyToLeft(true);
      guard.setGreedyToRight(true);
    }
    checkUnableToTypeIn(5);
  }

  private void checkUnableToTypeIn(int offset) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = myFixture.getEditor().getDocument().getText();
    try {
      runInEdtAndWait(() -> {
        myFixture.getEditor().getCaretModel().moveToOffset(offset);
        myFixture.type("y");
      });
    }
    catch (RuntimeException e) {
      assertEquals("Unable to perform an action since it changes read-only fragments of the current document",e.getMessage());
      assertEquals(text, myFixture.getEditor().getDocument().getText());
      return;
    }
    fail("must be read only at "+offset);
  }

  private void checkCanTypeIn(int offset) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    runInEdtAndWait(() -> {
      myFixture.getEditor().getCaretModel().moveToOffset(offset);
      myFixture.type("yy");
    });
  }

  @Test
  public void testNoCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "abc abd a<caret> abx";
    myFixture.configureByText("x.txt", text);
    int offset = ReadAction.computeBlocking(() -> myFixture.getEditor().getCaretModel().getOffset());
    createGuard(offset - 1, ReadAction.computeBlocking(() -> myFixture.getFile().getTextLength())).setGreedyToRight(true);

    assertNull(myFixture.completeBasic());
    myFixture.checkResult(text);

    //no hippie completion
    runInEdtAndWait(() -> myFixture.performEditorAction(IdeActions.ACTION_HIPPIE_BACKWARD_COMPLETION));
    assertNull(LookupManager.getInstance(myFixture.getProject()).getActiveLookup());
    myFixture.checkResult(text);
    
    //no completion at the file end
    runInEdtAndWait(() -> myFixture.getEditor().getCaretModel().moveToOffset(myFixture.getFile().getTextLength()));
    assertNull(myFixture.completeBasic());
    myFixture.checkResult("abc abd a abx<caret>");

    //completion at the beginning of the guard fragment
    runInEdtAndWait(() -> myFixture.getEditor().getCaretModel().moveToOffset(offset - 1));
    assertNotNull(myFixture.completeBasic());
  }

  @Test
  public void testDocumentGuardedTextUtilDuplicateLine() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "a\n#%%\nc";
    //              ^^^^^^^   <- guarded
    // com.intellij.openapi.editor.actions.DocumentGuardedTextUtil.insertString handles this case and inserts "\na" after first "a"
    myFixture.configureByText("x.txt", text);
    RangeMarker guard = createGuard(1, 6);

    runInEdtAndWait(() -> myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DUPLICATE_LINES));
    myFixture.checkResult("a\na\n#%%\nc");
    assertTrue(guard.isValid());
    assertEquals(3, guard.getStartOffset());
    assertEquals(8, guard.getEndOffset());
  }

  @Test
  public void testDocumentGuardedTextUtilDeleteLine() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "a\n<caret>b\n#%%\nc";
    //                        ^^^^^^^   <- guarded
    // com.intellij.openapi.editor.actions.DocumentGuardedTextUtil.deleteString handles this case and removes \n before caret
    myFixture.configureByText("x.txt", text);
    RangeMarker guard = createGuard(3, 8);

    runInEdtAndWait(() -> myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE_LINE));
    myFixture.checkResult("a\n#%%\nc");
    assertTrue(guard.isValid());
    assertEquals(1, guard.getStartOffset());
    assertEquals(6, guard.getEndOffset());
  }

  @Test
  public void testDocumentGuardedTextUtilDuplicateLineWithGreedy() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "a\n#%%\nc";
    //              ^^^^^^^   <- guarded
    myFixture.configureByText("x.txt", text);
    createGuard(1, 6).setGreedyToLeft(true);

    try {
      runInEdtAndWait(() -> myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DUPLICATE_LINES));
    }
    catch (RuntimeException e) {
      assertEquals("Unable to perform an action since it changes read-only fragments of the current document", e.getMessage());
      myFixture.checkResult(text);
      return;
    }
    fail("must be read only at " + 1);
  }

  @Test
  public void testDocumentGuardedTextUtilDeleteLineWithGreedy() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "a\n<caret>b\n#%%\nc";
    //                        ^^^^^^^   <- guarded
    myFixture.configureByText("x.txt", text);
    createGuard(3, 8).setGreedyToLeft(true);

    try {
      runInEdtAndWait(() -> myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE_LINE));
    }
    catch (RuntimeException e) {
      assertEquals("Unable to perform an action since it changes read-only fragments of the current document", e.getMessage());
      myFixture.checkResult(text);
      return;
    }
    fail("must be read only at " + 3);
  }

  @Test
  public void testGuardedBlockListIsEmpty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    assertThat(getGuardedBlocks()).as("expected no guarded block in the document").isEmpty();
  }

  @Test
  public void testCreateGuardedBlock() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    assertThat(getGuardedBlocks()).as("expected no guarded block in the document").isEmpty();
    createGuard(0, 1);
    assertEquals(1, getGuardedBlocks().size(), "expected one guarded block in the document");
    createGuard(0, 1);
    assertEquals(2, getGuardedBlocks().size(), "expected two guarded blocks in the document");
  }

  @Test
  public void testRemoveGuardedBlock() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    getDocument().removeGuardedBlock(createGuard(0, 1));
    assertThat(getGuardedBlocks()).as("expected the guarded block to be removed").isEmpty();
  }

  @Test
  public void testCreateRemoveCreateGuardedBlock() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    getDocument().removeGuardedBlock(createGuard(0, 1));
    createGuard(0, 1);
    assertEquals(1, getGuardedBlocks().size());
  }

  @Test
  public void testGetGuardedBlockByOffset() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    DocumentEx document = getDocument();
    RangeMarker guard = createGuard(1, 3);
    assertNull(document.getOffsetGuard(0), "no guarded block expected covering the offset");
    assertNull(document.getOffsetGuard(4), "no guarded block expected covering the offset");
    assertEquals(guard, document.getOffsetGuard(2), "guarded block expected covering the offset");
  }

  @Test
  public void testGetRangeGuardInRange() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    DocumentEx document = getDocument();
    RangeMarker guard = createGuard(2, 5);
    assertEquals(guard, document.getRangeGuard(0, 6), "intersection expected ( [ ] )");
    assertEquals(guard, document.getRangeGuard(0, 3), "intersection expected ( [ ) ]");
    assertEquals(guard, document.getRangeGuard(4, 6), "intersection expected [ ( ] )");
    assertEquals(guard, document.getRangeGuard(3, 4), "intersection expected [ () ]");
    assertEquals(guard, document.getRangeGuard(2, 3), "intersection expected [()  ]");
    assertEquals(guard, document.getRangeGuard(4, 5), "intersection expected [  ()]");
  }

  @Test
  public void testGetRangeGuardNotInRange() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    DocumentEx document = getDocument();
    createGuard(2, 5);
    assertNull(document.getRangeGuard(0, 1), "no intersection expected () [ ]");
    assertNull(document.getRangeGuard(6, 7), "no intersection expected [ ] ()");
  }

  @Test
  public void testGetRangeGuardInRangeGreedy() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    DocumentEx document = getDocument();
    RangeMarker guard = createGuard(2, 5);
    assertNull(document.getRangeGuard(0, 2), "no intersection expected ( | ]");
    assertNull(document.getRangeGuard(5, 6), "no intersection expected [ | )");
    guard.setGreedyToLeft(true);
    guard.setGreedyToRight(true);
    assertEquals(guard, document.getRangeGuard(0, 2), "intersection expected ( | ]");
    assertEquals(guard, document.getRangeGuard(5, 6), "intersection expected [ | )");
  }

  @Test
  public void testGuardIsAvailableViaDocumentRangeMarkerTree() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    createGuard(0, 1);
    var collector = new CommonProcessors.CollectProcessor<>();
    getDocument().processRangeMarkers(collector);
    assertEquals(1, collector.getResults().size(), "guarded block expected to be available via range marker tree");
  }

  @Test
  public void testGuardedBlockApiIsNotBypassed() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    RangeMarker guard = createGuard(0, 1);
    //noinspection DataFlowIssue
    assertThrows(Exception.class, () -> getGuardedBlocks().add(guard));
    //noinspection DataFlowIssue
    assertThrows(Exception.class, () -> getGuardedBlocks().clear());
    //noinspection DataFlowIssue
    assertThrows(Exception.class, () -> getGuardedBlocks().remove(guard));
    assertEquals(1, getGuardedBlocks().size(), "guarded block list must not be modified directly");
    assertThat(getGuardedBlocks()).isNotEmpty();
  }

  @SuppressWarnings("CallToSystemGC")
  @Test
  public void testGuardIsNotCollectedByGC() throws InterruptedException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    createGuard(0, 1);
    System.gc(); Thread.sleep(200);
    System.gc(); Thread.sleep(200);
    List<RangeMarker> blocks = getGuardedBlocks();
    RangeMarker guard = blocks.get(0);

    assertTrue(guard.isValid(), "guarded block expected to be valid");
    assertEquals(new TextRange(0, 1), guard.getTextRange(), "guarded block bounds expected to be preserved");
    assertEquals(1, blocks.size(), "expected only one guarded block in the document");
  }

  @Test
  public void testRemovedGuardIsDisposed() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "0123456789");
    RangeMarker guard = createGuard(0, 1);
    getDocument().removeGuardedBlock(guard);

    assertThat(getDocument().getGuardedBlocks()).as("expected no guarded block in document").isEmpty();
    assertFalse(guard.isValid(), "removed guard expected to be not valid");

    var collector = new CommonProcessors.CollectProcessor<>();
    getDocument().processRangeMarkers(collector);
    assertThat(collector.getResults()).as("removed guard expected to be unregistered from range tree").isEmpty();
  }

  private @NotNull List<RangeMarker> getGuardedBlocks() {
    return getDocument().getGuardedBlocks();
  }

  private @NotNull DocumentEx getDocument() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    return ((DocumentEx)myFixture.getEditor().getDocument());
  }
}
