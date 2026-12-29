// Copyright 2000-2026 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.impl;

import com.intellij.codeInsight.daemon.impl.TestDaemonCodeAnalyzerImpl;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.lang.FileASTNode;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.impl.UndoManagerImpl;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.LazyRangeMarkerFactory;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.MarkupModelEx;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.ex.RangeMarkerEx;
import com.intellij.openapi.editor.ex.RangeMarkers;
import com.intellij.openapi.editor.impl.event.DocumentEventImpl;
import com.intellij.openapi.editor.impl.marker.SnapshotMarkerReference;
import com.intellij.openapi.editor.impl.marker.SnapshotRangeMarkerImpl;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.MarkupModel;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.TextRangeScalarUtil;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.Trinity;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentListener;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiManager;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.PsiToDocumentSynchronizer;
import com.intellij.testFramework.LeakHunter;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.Timings;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.RunInEdt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.FixturesKt;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.CommonProcessors;
import com.intellij.util.DocumentUtil;
import com.intellij.util.LocalTimeCounter;
import com.intellij.util.TestTimeOut;
import com.intellij.util.ref.GCUtil;
import com.intellij.util.ui.EDT;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@RunInEdt(writeIntent = true)
@TestApplication
@SuppressWarnings({"deprecation", "WeakerAccess"})
public class RangeMarkerTest {
  private static final Logger LOG = Logger.getInstance(RangeMarkerTest.class);
  private static final TestFixture<Project> PROJECT_FIXTURE =
    FixturesKt.projectFixture(FixturesKt.tempPathFixture(), OpenProjectTask.build(), true);
  private static final TestFixture<Module> MODULE_FIXTURE = FixturesKt.moduleFixture(PROJECT_FIXTURE, "range-marker", null);

  private final TestFixture<PsiDirectory> sourceRootFixture = FixturesKt.sourceRootFixture(MODULE_FIXTURE);

  @TestDisposable
  @SuppressWarnings("unused")
  private Disposable testDisposable;

  private PsiDocumentManagerEx documentManager;
  private PsiToDocumentSynchronizer synchronizer;
  private Document document;
  private PsiFile psiFile;
  private String testName;

  private FileASTNode fileNode; // to avoid GC

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = testInfo.getTestMethod().orElseThrow().getName();
    documentManager = (PsiDocumentManagerEx)PsiDocumentManager.getInstance(getProject());
    synchronizer = documentManager.getSynchronizer();
  }

  @AfterEach
  void tearDown() {
    documentManager = null;
    synchronizer = null;
    psiFile = null;
    Reference.reachabilityFence(fileNode);
    fileNode = null;
    document = null;
  }

  private static Project getProject() {
    return PROJECT_FIXTURE.get();
  }

  private VirtualFile getSourceRoot() {
    return sourceRootFixture.get().getVirtualFile();
  }

  private static PsiManager getPsiManager() {
    return PsiManager.getInstance(getProject());
  }

  private Disposable getTestRootDisposable() {
    return testDisposable;
  }

  private String getTestName() {
    return PlatformTestUtil.getTestName(testName, false);
  }

  @SuppressWarnings("SameParameterValue")
  private static PsiFile createFile(@NonNls @NotNull String fileName, @NonNls @NotNull String text) {
    FileType fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName);
    return PsiFileFactory.getInstance(getProject())
      .createFileFromText(fileName, fileType, text, LocalTimeCounter.currentTime(), true, false);
  }

  @Test
  public void testCreation() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    assertEquals(2, marker.getStartOffset());
    assertEquals(5, marker.getEndOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testDeleteBeforeStart() {
    RangeMarker marker = createMarker("01[234]56789");

    deleteString(marker.getDocument(), 0, 1);

    assertEquals(1, marker.getStartOffset());
    assertEquals(4, marker.getEndOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testInsertIntoRange() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    insertString(marker.getDocument(), 4, "xxx");

    assertEquals(2, marker.getStartOffset());
    assertEquals(8, marker.getEndOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testInsertIntoPoint() {
    RangeMarker marker = createMarker("0123456789", 2, 2);

    insertString(marker.getDocument(), 2, "xxx");

    assertEquals(2, marker.getStartOffset());
    assertEquals(2, marker.getEndOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testDeletePoint() {
    RangeMarker marker = createMarker("0123456789", 2, 2);

    deleteString(marker.getDocument(), 1, 3);

    assertFalse(marker.isValid());
  }

  @Test
  public void testDeleteRangeInside() {
    RangeMarker marker = createMarker("0123456789", 1, 7);

    deleteString(marker.getDocument(), 2, 5);

    assertTrue(marker.isValid());
  }

  @Test
  public void testReplaceRangeToSingleChar() {
    RangeMarker marker = createMarker("0123456789", 1, 7);

    replaceString(marker.getDocument(), 2, 5, " ");

    assertTrue(marker.isValid());
  }

  @Test
  public void testReplaceWholeRange() {
    RangeMarker marker = createMarker("0123456789", 1, 7);
    replaceString(marker.getDocument(), 1, 7, "abc");
    assertValidMarker(marker, 1, 4);
  }

  @Test
  public void testUpdateInvalid() {
    RangeMarker marker = createMarker("01[]23456789");

    deleteString(marker.getDocument(), 1, 3);
    assertFalse(marker.isValid());

    insertString(marker.getDocument(), 2, "xxx");

    assertEquals(2, marker.getStartOffset());
    assertEquals(2, marker.getEndOffset());
    assertFalse(marker.isValid());
  }

  @Test
  public void testInsertAfterEnd() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    insertString(marker.getDocument(), 6, "xxx");

    assertEquals(2, marker.getStartOffset());
    assertEquals(5, marker.getEndOffset());
    assertTrue(marker.isValid());
  }


  @Test
  public void testDeleteEndPart() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    deleteString(marker.getDocument(), 4, 6);

    assertValidMarker(marker, 2, 4);
  }

  @Test
  public void testDeleteStartPart() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    deleteString(marker.getDocument(), 0, 4);

    assertValidMarker(marker, 0, 1);
  }

  @Test
  public void testReplaceStartPartInvalid() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    replaceString(marker.getDocument(), 0, 4, "xxxx");

    assertValidMarker(marker, 4, 5);
  }

  @Test
  public void testDeleteFirstChar() {
    RangeMarker marker = createMarker("0123456789", 0, 5);

    deleteString(marker.getDocument(), 0, 1);

    assertValidMarker(marker, 0, 4);
  }

  @Test
  public void testInsertBeforeStart() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    insertString(marker.getDocument(), 0, "xxx");

    assertEquals(5, marker.getStartOffset());
    assertEquals(8, marker.getEndOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testInsertIntoStart() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    insertString(marker.getDocument(), 2, "xxx");

    assertValidMarker(marker, 5, 8);
  }

  @Test
  public void testInsertIntoStartExpandToLeft() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    marker.setGreedyToLeft(true);

    insertString(marker.getDocument(), 2, "xxx");

    assertEquals(2, marker.getStartOffset());
    assertEquals(8, marker.getEndOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testInsertIntoEnd() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    insertString(marker.getDocument(), 5, "xxx");

    assertEquals(2, marker.getStartOffset());
    assertEquals(5, marker.getEndOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testInsertIntoEndExpandRight() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    marker.setGreedyToRight(true);

    insertString(marker.getDocument(), 5, "xxx");

    assertEquals(2, marker.getStartOffset());
    assertEquals(8, marker.getEndOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testNoNegative() {
    RangeMarker marker = createMarker("package safd;\n\n[import javax.swing.JPanel;]\nimport java.util.ArrayList;\n\nclass T{}");

    replaceString(marker.getDocument(), 15, 15 + "import javax.swing.JPanel;\nimport java.util.ArrayList;".length(),
                  "import java.util.ArrayList;");

    assertEquals(15, marker.getStartOffset());
  }

  @Test
  public void testReplaceRightIncludingFirstChar() {
    String s = "12345\n \n12345";
    RangeMarker marker = createMarker(s, 6, 8);

    replaceString(marker.getDocument(), 0, s.length(), s.replace(" ", ""));

    assertValidMarker(marker, 6, 7);
  }

  @Test
  public void testDeleteRightPart() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    deleteString(marker.getDocument(), 4, 6);

    assertValidMarker(marker, 2, 4);
  }

  @Test
  public void testDeleteRightPart2() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    deleteString(marker.getDocument(), 4, 5);

    assertValidMarker(marker, 2, 4);
  }

  private static void deleteString(Document document, int startOffset, int endOffset) {
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.deleteString(startOffset, endOffset));
  }
  private static void replaceString(Document document, int startOffset, int endOffset, String xxx) {
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.replaceString(startOffset, endOffset, xxx));
  }
  private static void insertString(Document document, int offset, String xxx) {
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(offset, xxx));
  }
  private static void moveText(DocumentEx document, int srcStart, int srcEnd, int dstOffset) {
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.moveText(srcStart, srcEnd, dstOffset));
  }

  @Test
  public void testReplaceRightPartInvalid() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    replaceString(marker.getDocument(), 4, 6, "xxx");

    assertValidMarker(marker, 2, 4);
  }

  @Test
  public void testDeleteWholeRange() {
    RangeMarker marker = createMarker("0123456789", 2, 5);
    deleteString(marker.getDocument(), 1, 6);
    assertFalse(marker.isValid());
  }

  @Test
  public void testDeleteExactRange() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    deleteString(marker.getDocument(), 2, 5);
    assertValidMarker(marker, 2, 2);
  }

  @Test
  public void testDeleteJustBeforeStart() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    deleteString(marker.getDocument(), 0, 2);
    assertValidMarker(marker, 0, 3);
  }

  @Test
  public void testDeleteRightAfterEnd() {
    RangeMarker marker = createMarker("0123456789", 2, 2);

    deleteString(marker.getDocument(), 2, 5);
    assertValidMarker(marker, 2, 2);
  }

  @Test
  public void testReplacementWithOldTextOverlap() {
    RangeMarker marker = createMarker("0123456789", 2, 5);

    replaceString(marker.getDocument(), 0, 10, "0123456789");
    assertValidMarker(marker, 2, 5);
  }

  // Psi -> Document synchronization

  @Test
  public void testPsi2Doc1() {
    StringBuilder buffer = new StringBuilder("0123456789");
    RangeMarker marker = createMarker(buffer.toString(), 2, 5);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      synchronizer.startTransaction(getProject(), document, psiFile);

      synchronizer.insertString(document, 3, "a");
      buffer.insert(3, "a");

      synchronizer.commitTransaction(document);
    });
    assertEquals(buffer.toString(), document.getText());

    assertValidMarker(marker, 2, 6);
  }

  @Test
  public void testDocSynchronizerPrefersLineBoundaryChanges() {
    String text = """
      import java.awt.List;
      [import java.util.ArrayList;
      ]import java.util.HashMap;
      import java.util.Map;""";
    RangeMarker marker = createMarker(text);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      synchronizer.startTransaction(getProject(), document, psiFile);

      String newText = StringUtil.replaceSubstring(document.getText(), marker.getTextRange(), "");
      synchronizer.replaceString(document, 0, document.getTextLength(), newText);

      List<DocumentEvent> events = new ArrayList<>();
      document.addDocumentListener(new DocumentListener() {
        @Override
        public void documentChanged(@NotNull DocumentEvent e) {
          events.add(e);
        }
      }, getTestRootDisposable());
      synchronizer.commitTransaction(document);
      assertEquals(newText, document.getText());
      assertThat(events).hasSize(1);
      DocumentEvent event = events.get(0);
      assertEquals("DocumentEventImpl[myOffset=22, myOldLength=28, myNewLength=0]", event.toString());
    });

  }

  @Test
  public void testPsi2DocReplaceAfterAdd() {
    StringBuilder buffer = new StringBuilder("0123456789");
    RangeMarker marker = createMarker(buffer.toString(), 2, 5);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
    synchronizer.startTransaction(getProject(), document, psiFile);

    synchronizer.insertString(document, 1, "a");
    buffer.insert(1, "a");

    synchronizer.replaceString(document, 3, 4, "a");
    buffer.replace(3, 4, "a");

    synchronizer.commitTransaction(document);

    assertEquals(buffer.toString(), document.getText());

    assertValidMarker(marker, 3, 6);
    });
  }

  @Test
  public void testPsi2DocTwoReplacements() {
    RangeMarker marker = createMarker("fooFooFoo fooFooFoo", 10, 19);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
    synchronizer.startTransaction(getProject(), document, psiFile);
    synchronizer.replaceString(document, 0, 9, "xxx");
    synchronizer.replaceString(document, 4, 13, "xxx");
    synchronizer.commitTransaction(document);
    assertValidMarker(marker, 4, 7);
    });
  }

  @Test
  public void testPsi2DocThreeOverlappingReplacements() {
    createMarker("abc", 0, 0);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
    synchronizer.startTransaction(getProject(), document, psiFile);
    synchronizer.replaceString(document, 0, 1, "xy");
    synchronizer.replaceString(document, 3, 4, "yz");
    synchronizer.replaceString(document, 0, 5, "xxx");
    synchronizer.commitTransaction(document);
    assertEquals("xxx", document.getText());
    });
  }

  @Test
  public void testPsi2DocMergeReplaceAfterAdd() {
    StringBuilder buffer = new StringBuilder("0123456789");
    RangeMarker marker = createMarker(buffer.toString(), 2, 5);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
    synchronizer.startTransaction(getProject(), document, psiFile);

    synchronizer.insertString(document, 1, "a");
    buffer.insert(1, "a");

    synchronizer.replaceString(document, 3, 4, "a");
    buffer.replace(3, 4, "a");

    synchronizer.replaceString(document, 3, 5, "bb");
    buffer.replace(3, 5, "bb");
    PsiToDocumentSynchronizer.DocumentChangeTransaction transaction = Objects.requireNonNull(synchronizer.getTransaction(document));
    assertThat(transaction.getAffectedFragments().keySet()).hasSize(2);

    synchronizer.commitTransaction(document);

    assertEquals(buffer.toString(), document.getText());

    assertValidMarker(marker, 3, 6);
    });
  }

  @Test
  public void testPsi2DocMergeReplaceWithMultipleAdditions() {
    StringBuilder buffer = new StringBuilder("0123456789");
    RangeMarker marker = createMarker(buffer.toString(), 2, 5);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
    synchronizer.startTransaction(getProject(), document, psiFile);

    synchronizer.replaceString(document, 0, 10, "0");
    buffer.replace(0, 10, "0");

    for (int i = 1; i < 10; i++) {
      synchronizer.insertString(document, i, String.valueOf(i));
      buffer.insert(i, i);
    }
    PsiToDocumentSynchronizer.DocumentChangeTransaction transaction = Objects.requireNonNull(synchronizer.getTransaction(document));
    assertThat(transaction.getAffectedFragments().keySet()).hasSize(1);

    synchronizer.commitTransaction(document);


    assertEquals(buffer.toString(), document.getText());

    assertValidMarker(marker, 2, 5);
    });
  }

  @Test
  public void testPsi2DocMergeMultipleAdditionsWithReplace() {
    StringBuilder buffer = new StringBuilder("0123456789");
    RangeMarker marker = createMarker(buffer.toString(), 2, 5);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
    synchronizer.startTransaction(getProject(), document, psiFile);
    PsiToDocumentSynchronizer.DocumentChangeTransaction transaction = synchronizer.getTransaction(document);
    assertNotNull(transaction);

    for (int i = 0; i < 10; i++) {
      synchronizer.insertString(document, i, String.valueOf(i));
      buffer.insert(i, i);
    }

    assertThat(transaction.getAffectedFragments().keySet()).hasSize(1);
    synchronizer.replaceString(document, 0, 20, "0123456789");
    buffer.replace(0, 20, "0123456789");

    assertThat(transaction.getAffectedFragments().keySet()).hasSize(1);

    synchronizer.commitTransaction(document);

    assertEquals(buffer.toString(), document.getText());

    assertValidMarker(marker, 2, 5);
    });
  }

  @Test
  public void testPsi2DocSurround() {
    StringBuilder buffer = new StringBuilder("0123456789");
    RangeMarker marker = createMarker(buffer.toString(), 2, 5);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
    synchronizer.startTransaction(getProject(), document, psiFile);

    synchronizer.replaceString(document, 3, 5, "3a4");
    buffer.replace(3, 5, "3a4");

    synchronizer.insertString(document, 3, "b");
    buffer.insert(3, "b");

    synchronizer.insertString(document, 7, "d");
    buffer.insert(7, "d");

    PsiToDocumentSynchronizer.DocumentChangeTransaction transaction = Objects.requireNonNull(synchronizer.getTransaction(document));
    assertThat(transaction.getAffectedFragments().keySet()).hasSize(3);

    synchronizer.commitTransaction(document);

    assertEquals(buffer.toString(), document.getText());

    assertValidMarker(marker, 2, 7);
    });
  }

  @Test
  public void testPsi2DocForwardRangesChanges() {
    StringBuilder buffer = new StringBuilder("0123456789");
    RangeMarker marker = createMarker(buffer.toString(), 2, 5);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
    synchronizer.startTransaction(getProject(), document, psiFile);

    synchronizer.replaceString(document, 4, 5, "3a4");
    buffer.replace(4, 5, "3a4");

    synchronizer.insertString(document, 7, "b");
    buffer.insert(7, "b");

    synchronizer.insertString(document, 1, "b");
    buffer.insert(1, "b");

    synchronizer.commitTransaction(document);

    assertEquals(buffer.toString(), document.getText());

    assertValidMarker(marker, 3, 8);
    });
  }

  @PerformanceUnitTest
  @Test
  public void testPsi2DocManyFragmentsInOneTransactionPerformance() {
    int n = 10_000;
    createMarker(StringUtil.repeatSymbol('x', 2 * n), 0, 0);
    Benchmark.newBenchmark(classPlusTestName(), () -> {
      WriteCommandAction.runWriteCommandAction(getProject(), () -> {
        synchronizer.startTransaction(getProject(), document, psiFile);
        for (int i = 0; i < n; i++) {
          synchronizer.replaceString(document, 2 * i, 2 * i + 1, "y");
        }
        assertThat(Objects.requireNonNull(synchronizer.getTransaction(document)).getAffectedFragments()).hasSize(n);
        synchronizer.commitTransaction(document);
        synchronizer.startTransaction(getProject(), document, psiFile);
        synchronizer.replaceString(document, 0, 2 * n, StringUtil.repeatSymbol('x', 2 * n));
        synchronizer.commitTransaction(document);
      });
    }).runAsStressTest().start();
  }

  @Test
  public void testPsi2DocManyRandomReplacementsInOneTransaction() {
    for (int seed = 0; seed < 20; seed++) {
      Random random = new Random(seed);
      StringBuilder buffer = new StringBuilder(randomText(random, 200));
      createMarker(buffer.toString(), 0, 0);
      WriteCommandAction.runWriteCommandAction(getProject(), () -> {
        synchronizer.startTransaction(getProject(), document, psiFile);
        PsiToDocumentSynchronizer.DocumentChangeTransaction transaction = Objects.requireNonNull(synchronizer.getTransaction(document));
        for (int i = 0; i < 500; i++) {
          int start = random.nextInt(buffer.length() + 1);
          int maxLength = random.nextInt(10) == 0 ? 50 : 5;
          int end = Math.min(buffer.length(), start + random.nextInt(maxLength + 1));
          String replacement = randomText(random, random.nextInt(6));
          synchronizer.replaceString(document, start, end, replacement);
          buffer.replace(start, end, replacement);

          List<TextRange> fragments = new ArrayList<>(transaction.getAffectedFragments().keySet());
          for (int j = 1; j < fragments.size(); j++) {
            assertThat(fragments.get(j - 1).getEndOffset()).isLessThan(fragments.get(j).getStartOffset());
          }
        }
        synchronizer.commitTransaction(document);
        assertEquals(buffer.toString(), document.getText());
      });
    }
  }

  private static @NotNull String randomText(@NotNull Random random, int length) {
    StringBuilder text = new StringBuilder(length);
    for (int i = 0; i < length; i++) {
      text.append("ab \n".charAt(random.nextInt(4)));
    }
    return text.toString();
  }

  @Test
  public void testMarkersShiftAfterBulkMultiReplaceAtDescendingOffsets() {
    RangeMarker markerA = createMarker("xxxx mmmm yyyy nnnn zzzz tail", 5, 9);
    Document document = markerA.getDocument();
    RangeMarker markerB = document.createRangeMarker(15, 19);
    RangeMarker markerC = document.createRangeMarker(25, 29);

    WriteCommandAction.runWriteCommandAction(getProject(), () ->
      DocumentUtil.executeInBulk(document, () -> {
        document.replaceString(20, 24, "zzzzTT");
        document.replaceString(10, 14, "yyyyTT");
        document.replaceString(0, 4, "xxxxTT");
      }));

    assertEquals("xxxxTT mmmm yyyyTT nnnn zzzzTT tail", document.getText());
    assertValidMarker(markerA, 7, 11);
    assertValidMarker(markerB, 19, 23);
    assertValidMarker(markerC, 31, 35);
  }

  private static void assertValidMarker(@NotNull RangeMarker marker, int start, int end) {
    assertTrue(marker.isValid());
    assertEquals(start, marker.getStartOffset());
    assertEquals(end, marker.getEndOffset());
  }

  @Test
  public void testNested() {
    RangeMarker marker1 = createMarker("0[12345678]9");
    Document document = marker1.getDocument();
    RangeMarker marker2 = document.createRangeMarker(2, 5);
    RangeMarker marker3 = document.createRangeMarker(3, 4);
    insertString(document, 0, "x");

    assertEquals(2, marker1.getStartOffset());
    assertEquals(3, marker2.getStartOffset());
    assertEquals(4, marker3.getStartOffset());
  }

  @Test
  public void testNestedAfter() {
    RangeMarker marker1 = createMarker("0[12345678]90123");
    Document document = marker1.getDocument();
    RangeMarker marker2 = document.createRangeMarker(2, 5);
    RangeMarker marker3 = document.createRangeMarker(3, 4);
    insertString(document, 10, "x");

    assertEquals(1, marker1.getStartOffset());
    assertEquals(2, marker2.getStartOffset());
    assertEquals(3, marker3.getStartOffset());
  }

  @Test
  public void testNested3() {
    RangeMarker marker1 = createMarker("01[23]4567890123");
    DocumentEx document = (DocumentEx)marker1.getDocument();
    RangeMarker marker2 = document.createRangeMarker(9, 11);
    RangeMarker marker3 = document.createRangeMarker(1, 12);
    marker3.dispose();

    deleteString(document, marker1.getEndOffset(), marker2.getStartOffset());
  }

  @Test
  public void testBranched() {
    RangeMarker marker1 = createMarker("01234567890123456", 0, 1);
    DocumentEx document = (DocumentEx)marker1.getDocument();
    RangeMarker marker2 = document.createRangeMarker(2, 3);
    RangeMarker marker3 = document.createRangeMarker(4, 5);
    RangeMarker marker4 = document.createRangeMarker(6, 7);
    RangeMarker marker5 = document.createRangeMarker(8, 9);
    RangeMarker marker6 = document.createRangeMarker(10, 11);
    RangeMarker marker7 = document.createRangeMarker(12, 13);
    RangeMarker marker8 = document.createRangeMarker(14, 15);
    deleteString(document, 1, 2);
    assertTrue(marker2.isValid());
    assertTrue(marker3.isValid());
    assertTrue(marker4.isValid());
    assertTrue(marker5.isValid());
    assertTrue(marker6.isValid());
    assertTrue(marker7.isValid());
    assertTrue(marker8.isValid());
  }

  @Test
  public void testDevourMarkerWithDeletion() {
    RangeMarker marker1 = createMarker("012345[67890123456]7");
    DocumentEx document = (DocumentEx)marker1.getDocument();
    deleteString(document, 1, document.getTextLength());
  }

  @Test
  public void testLL() {
    RangeMarker marker1 = createMarker("012345678901234567", 5,6);
    DocumentEx document = (DocumentEx)marker1.getDocument();
    document.createRangeMarker(4, 5);
    document.createRangeMarker(6, 7);
    document.createRangeMarker(0, 4);
    deleteString(document, 1, 2);

    document.createRangeMarker(0, 7);
    document.createRangeMarker(0, 7);
  }

  @Test
  public void testSwap() {
    RangeMarker marker1 = createMarker("012345678901234567", 5,6);
    Document document = marker1.getDocument();
    document.createRangeMarker(3, 5);
    document.createRangeMarker(6, 7);
    document.createRangeMarker(4, 4);
    marker1.dispose();
  }

  @Test
  public void testX() {
    RangeMarker marker1 = createMarker(StringUtil.repeatSymbol(' ', 10), 3,6);
    DocumentEx document = (DocumentEx)marker1.getDocument();
    document.createRangeMarker(2, 3);
    document.createRangeMarker(3, 8);
    document.createRangeMarker(7, 9);
    RangeMarker r1 = document.createRangeMarker(6, 8);

    r1.dispose();
    marker1.dispose();
  }

  @Test
  public void testStickingToRight() {
    RangeMarker marker = createMarker("ab", 1, 1);
    marker.setStickingToRight(true);
    insertString(marker.getDocument(), 1, " ");
    assertTrue(marker.isValid());
    assertEquals(2, marker.getStartOffset());
    assertEquals(2, marker.getEndOffset());
  }

  private static List<RangeMarker> add(DocumentEx document, int... offsets) {
    List<RangeMarker> result = new ArrayList<>();
    for (int i=0; i<offsets.length; i+=2) {
      int start = offsets[i];
      int end = offsets[i+1];
      RangeMarker m = document.createRangeMarker(start, end);
      result.add(m);
    }
    return result;
  }
  private static void delete(List<? extends RangeMarker> mm, int... indexes) {
    WriteAction.run(() -> {
      for (int index : indexes) {
        RangeMarker m = mm.get(index);
        m.dispose();
      }
    });
  }
  @Test
  public void testX2() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm =
      add(document, 2,9, 0,0, 7,7
      );
    delete(mm, 0);
  }
  @Test
  public void testX3() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm =
      add(document, 1,9, 8,8, 8,8, 0,5, 4,5
      );
    delete(mm, 0);
  }

  private static void edit(DocumentEx document, int... offsets) {
    for (int i = 0; i < offsets.length; i+=3) {
      int offset = offsets[i];
      int oldlength = offsets[i+1];
      int newlength = offsets[i+2];

      replaceString(document, offset, offset + oldlength, StringUtil.repeatSymbol(' ', newlength));
    }
  }

  @Test
  public void testE1() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm =
      add(document, 3,5, 0,1, 9,9
      );
    edit(document, 3,6,0);
    delete(mm, 0);
  }

  @Test
  public void testE2() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm =
      add(document, 0,3, 6,9, 8,8
      );
    edit(document, 0,3,0);
    delete(mm, 0);
  }

  @Test
  public void testE3() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm =
      add(document, 4,5, 6,8, 3,4, 4,9, 2,9
      );
    edit(document, 4,6,0);
    delete(mm, 0);
  }

  @Test
  public void testE4() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm =
      add(document, 3,5, 5,6, 4,8, 6,9, 8,9
      );
    edit(document, 6,0,0,  3,0,2);
    delete(mm, 1,0);
  }
  @Test
  public void testE5() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm =
      add(document, 9,9, 4,4, 1,7, 7,7, 4,7
      );
    edit(document, 1,5,0);
    delete(mm, 3);
  }

  @Test
  public void testE6() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm = add(document, 4,8, 4,4, 4,9, 0,2, 6,8);
    edit(document, 3,2,0);
    assertNotNull(mm);
  }

  @Test
  public void testE7() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm = add(document, 6,7, 0,3, 3,6, 5,9, 2,9);
    edit(document, 5,2,0);
    assertNotNull(mm);
  }

  @Test
  public void testE8() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm = add(document, 5,5, 8,8, 1,3, 3,9);
    edit(document, 4,3,0);
    assertNotNull(mm);
  }

  @Test
  public void testE9() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm = add(document, 4,5, 9,9, 1,2, 0,3);
    edit(document, 0,3,0);
    assertNotNull(mm);
  }

  @Test
  public void testE10() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm = add(document, 9,9, 6,8, 8,8, 5,9);
    edit(document, 2,6,0,  2,0,4);
    assertNotNull(mm);
  }

  @Test
  public void testE11() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm = add(document, 9,9, 7,7, 1,6, 3,7);
    delete(mm, 1);
  }
  @Test
  public void testE12() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm = add(document, 3,3, 8,8, 5,5, 5,6);
    edit(document, 2,0,2);
    delete(mm, 2);
  }

  @Test
  public void testE13() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 10));
    List<RangeMarker> mm = add(document, 5,9, 9,9, 7,7, 6,8);
    edit(document, 2,1,0);
    delete(mm, 0, 2);
  }

  @Test
  public void testE14() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 100));
    List<RangeMarker> mm = add(document, 6,11, 2,13, 17,17, 13,19, 2,3, 9,10, 10,11, 14,14, 1,3, 4,12, 14,15, 3,10, 14,14, 4,4, 4,8, 6,14, 8,16, 2,12, 11,19, 10,13);
    edit(document, 19,0,0,  7,3,0,  16,0,3);
    assertNotNull(mm);
  }

  @Test
  public void testE15() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 100));
    List<RangeMarker> mm = add(document, 90,93, 0,9, 44,79, 4,48, 44,99, 53,64, 59,82, 12,99, 81,86, 8,40, 24,55, 32,50, 74,79, 14,94, 7,14);
    edit(document, 34,0,4,  99,0,3);
    assertNotNull(mm);
  }

  @Test
  public void testE16() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 100));
    List<RangeMarker> mm = add(document, 29,63, 47,52, 72,86, 19,86, 13,55, 18,57, 92,95, 83,99, 41,80, 53,85, 10,30, 28,44, 23,32, 70,95, 14,28);
    edit(document, 67,5,0,  1,0,4);
    delete(mm, 11);
  }
  @Test
  public void testE17() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', 100));

    List<RangeMarker> mm = add(document, 15,85, 79,88, 90,94, 43,67, 54,89, 81,98, 1,34, 58,93, 22,23, 44,45, 63,84, 45,76, 58,87, 40,59, 5,81, 95,95, 12,61, 52,65, 80,95, 6,16, 7,67, 59,63, 91,96, 99,99, 50,96, 72,78, 78,78, 85,85, 5,51, 90,91);
    edit(document, 20,26,0,  15,0,4,  64,4,0);
    assertNotNull(mm);
  }

  @Test
  public void testRandomStressEdit() {
    Random gen = new Random();
    int N_TRIES = Timings.adjustAccordingToMySpeed(7000, false);
    LOG.debug("N_TRIES = " + N_TRIES);
    DocumentEx document = null;
    final int N = 100;
    for (int tryn = 0; tryn < N_TRIES; tryn++) {
      ((UndoManagerImpl)UndoManager.getInstance(getProject())).flushCurrentCommandMerger();
      ((UndoManagerImpl)UndoManager.getGlobalInstance()).flushCurrentCommandMerger();
      if (document != null) {
        ((UndoManagerImpl)UndoManager.getInstance(getProject())).clearUndoRedoQueueInTests(document);
        ((UndoManagerImpl)UndoManager.getGlobalInstance()).clearUndoRedoQueueInTests(document);
      }

      if (tryn % 10000 == 0) {
        LOG.debug("iteration "+tryn);
      }
      document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', N));

      DocumentEx finalDocument = document;
      WriteCommandAction.runWriteCommandAction(getProject(), () -> {
        List<Pair<RangeMarker, TextRange>> adds = new ArrayList<>();
        List<Pair<RangeMarker, TextRange>> dels = new ArrayList<>();
        List<Trinity<Integer, Integer, Integer>> edits = new ArrayList<>();

        try {
          for (int i = 0; i < 30; i++) {
            int x = gen.nextInt(N);
            int y = x + gen.nextInt(N - x);
            RangeMarker r = finalDocument.createRangeMarker(x, y);
            adds.add(Pair.create(r, r.getTextRange()));
          }

          for (int i = 0; i < 10; i++) {
            int offset = gen.nextInt(finalDocument.getTextLength());
            if (gen.nextBoolean()) {
              int length = gen.nextInt(5);
              edits.add(Trinity.create(offset, 0, length));
              insertString(finalDocument, offset, StringUtil.repeatSymbol(' ', length));
            }
            else {
              int length = gen.nextInt(finalDocument.getTextLength() - offset);
              edits.add(Trinity.create(offset, length, 0));
              deleteString(finalDocument, offset, offset + length);
            }
          }
          List<Pair<RangeMarker, TextRange>> candidates = new ArrayList<>(adds);
          while (!candidates.isEmpty()) {
            int size = candidates.size();
            int x = gen.nextInt(size);
            Pair<RangeMarker, TextRange> c = candidates.remove(x);
            RangeMarker r = c.first;
            assertEquals(size - 1, candidates.size());
            dels.add(c);
            r.dispose();
          }
        }
        catch (AssertionError e) {
          printFailingSteps(adds, dels, edits);
          throw e;
        }
      });
    }
  }

  @Test
  public void testRandomAddDeleteStress() {
    int N_TRIES = Timings.adjustAccordingToMySpeed(100_000, false);
    LOG.debug("N_TRIES = " + N_TRIES);
    int LEN = 1000;
    Random random = new Random();
    IntStream.range(0, N_TRIES)
      .parallel()
      .forEach(_-> {
        long seed = random.nextLong();
        addDelete(seed, LEN);
      });
  }

  private static void addDelete(long seed, int LEN) {
    Random gen = new Random(seed);
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol(' ', LEN));

    List<RangeMarker> adds = new ArrayList<>();
    try {
      for (int i = 0; i < 1000; i++) {
        boolean create = gen.nextBoolean();
        if (create || adds.isEmpty()) {
          int x = gen.nextInt(LEN);
          int y = x + gen.nextInt(LEN - x);
          RangeMarker r = document.createRangeMarker(x, y);
          adds.add(r);
        }
        else {
          int c = gen.nextInt(adds.size());
          RangeMarker marker = adds.get(c);
          marker.dispose();
          adds.remove(c);
        }
      }
    }
    catch (AssertionError e) {
      System.err.println("Error during testing seed="+seed+"L");
      throw e;
    }
  }

  private static void printFailingSteps(List<Pair<RangeMarker, TextRange>> adds,
                                        List<Pair<RangeMarker, TextRange>> dels,
                                        List<Trinity<Integer, Integer, Integer>> edits) {
    StringBuilder s = new StringBuilder("adds: ");
    for (Pair<RangeMarker, TextRange> c : adds) {
      TextRange t = c.second;
      s.append(t.getStartOffset()).append(",").append(t.getEndOffset()).append(", ");
    }

    s.append("\nedits: ");
    for (Trinity<Integer, Integer, Integer> edit : edits) {
      s.append(edit.first).append(",").append(edit.second).append(",").append(edit.third).append(",  ");
    }
    s.append("\ndels: ");

    for (Pair<RangeMarker, TextRange> c : dels) {
      int index = adds.indexOf(c);
      assertSame(c, adds.get(index));
      s.append(index).append(", ");
    }
    System.err.println(s);
  }

  @NotNull
  private RangeMarkerEx createMarker(@NotNull String text, int start, int end) {
    psiFile = createFile("x.txt", text);
    fileNode = psiFile.getNode(); // the node should be loaded, otherwise PsiToDocumentSynchronizer will ignore our commands
    return createMarker(psiFile, start, end);
  }

  @NotNull
  private RangeMarkerEx createMarker(@NotNull PsiFile psiFile, int start, int end) {
    document = Objects.requireNonNull(documentManager.getDocument(psiFile));
    return (RangeMarkerEx)document.createRangeMarker(start, end);
  }

  @NotNull
  private RangeMarkerEx createMarker(@NonNls @NotNull String string) {
    int start = string.indexOf('[');
    assertTrue(start != -1);
    string = string.replace("[", "");
    int end = string.indexOf(']');
    assertTrue(end != -1);
    string = string.replace("]", "");
    return createMarker(string, start, end);
  }

  @Test
  public void testRangeMarkerInstancesAreNotRetainedByDocument() {
    Document document = EditorFactory.getInstance().createDocument("[xxxxxxxxxxxxxx]");
    Set<RangeMarker> markers = new HashSet<>();
    for (int i = 0; i < 10; i++) {
      markers.add(document.createRangeMarker(0, document.getTextLength()));
    }

    LeakHunter.checkLeak(document, RangeMarker.class, o -> markers.contains(o));
  }

  @Test
  public void testRangeMarkerDoesNotRetainDocumentIfNotNeeded() {
    VirtualFile virtualFile = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "   ");
    Document document = FileDocumentManager.getInstance().getDocument(virtualFile);
    RangeMarker marker = document.createRangeMarker(0, 1);
    LeakHunter.checkLeak(marker, Document.class, _ -> true);
  }

  @Test
  public void testRangeMarkerUserDataIsAvailableWhenProcessingOverlappingMarkers() {
    RangeMarker marker = createMarker("0123456789", 2, 5);
    Key<Object> key = Key.create("range.marker.test.data");
    Object value = new Object();
    marker.putUserData(key, value);

    Ref<RangeMarker> processedMarker = new Ref<>();
    assertTrue(((DocumentEx)document).processRangeMarkersOverlappingWith(2, 5, candidate -> {
      processedMarker.set(candidate);
      return true;
    }));

    assertNotNull(processedMarker.get());
    assertSame(value, processedMarker.get().getUserData(key));
  }

  // Exercises specification replacement after the marker has acquired a lazy offset shift and checks handle identity.
  @Test
  public void testGreedinessChangeAfterLazyShiftPreservesMarker() {
    RangeMarker marker = createMarker("0123456789", 4, 6);
    Key<Object> key = Key.create("range.marker.shifted.data");
    Object value = new Object();
    marker.putUserData(key, value);

    insertString(document, 0, "xx");
    assertValidMarker(marker, 6, 8);
    marker.setGreedyToLeft(true);
    insertString(document, 6, "y");
    assertValidMarker(marker, 6, 9);

    Ref<RangeMarker> processedMarker = new Ref<>();
    assertTrue(((DocumentEx)document).processRangeMarkersOverlappingWith(6, 9, candidate -> {
      if (candidate == marker) {
        processedMarker.set(candidate);
      }
      return true;
    }));
    assertSame(marker, processedMarker.get());
    assertSame(value, processedMarker.get().getUserData(key));
  }

  // Covers disposal of an already-invalid marker, including preservation of its last known range and enumeration cleanup.
  @Test
  public void testDisposeInvalidatedMarkerPreservesRangeAndRemovesItFromEnumeration() {
    RangeMarker marker = createMarker("0123456789", 2, 5);
    deleteString(document, 1, 6);
    assertFalse(marker.isValid());
    TextRange invalidRange = marker.getTextRange();

    marker.dispose();

    assertFalse(marker.isValid());
    assertEquals(invalidRange, marker.getTextRange());
    assertTrue(((DocumentEx)document).processRangeMarkersOverlappingWith(0, document.getTextLength(), candidate -> {
      assertNotSame(marker, candidate);
      return true;
    }));
  }

  // Verifies that an invalid marker remains weakly owned and that queue processing purges its persistent state after GC.
  @Test
  public void testInvalidMarkerIsPurgedAfterGc() {
    Ref<RangeMarkerEx> markerRef = new Ref<>(createMarker("0123456789", 2, 5));
    long markerId = markerRef.get().getId();
    boolean snapshotMarker = markerRef.get() instanceof SnapshotRangeMarkerImpl;
    SnapshotMarkerReference<?> handle = snapshotMarker ? ((SnapshotRangeMarkerImpl)markerRef.get()).getMarkerHandle() : null;
    deleteString(document, 1, 6);
    assertFalse(markerRef.get().isValid());

    Reference<RangeMarker> reference = new WeakReference<>(markerRef.get());
    markerRef.set(null);
    GCUtil.tryGcSoftlyReachableObjects(() -> reference.get() == null);
    assertNull(reference.get());
    if (snapshotMarker) {
      while (!SnapshotMarkerReference.processQueue()) {
        Thread.yield();
      }
    }
    ((DocumentEx)document).processRangeMarkers(candidate -> {
      assertTrue(markerId != ((RangeMarkerEx)candidate).getId(), "Garbage-collected marker was enumerated");
      return true;
    });
    if (snapshotMarker) {
      DocumentImpl documentImpl = (DocumentImpl)document;
      assertFalse(documentImpl.getRangeMarkers().rootStore().purgeMany(documentImpl.getCore().snapshot(), List.of(handle)));
    }
  }

  // Ensures explicit disposal immediately excludes only the disposed handle from overlapping-marker enumeration.
  @Test
  public void testDisposedMarkerIsNotEnumerated() {
    RangeMarker disposedMarker = createMarker("0123456789", 2, 6);
    RangeMarker liveMarker = document.createRangeMarker(3, 7);
    disposedMarker.dispose();

    List<RangeMarker> processedMarkers = new ArrayList<>();
    assertTrue(((DocumentEx)document).processRangeMarkersOverlappingWith(3, 6, candidate -> {
      processedMarkers.add(candidate);
      return true;
    }));

    assertEquals(1, processedMarkers.size());
    assertSame(liveMarker, processedMarkers.getFirst());
  }

  // Checks that early termination releases enumeration state so the selected marker can be disposed immediately afterward.
  @Test
  public void testDisposeAfterEnumerationStopsEarly() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument("0123456789");
    List<RangeMarker> markers = List.of(
      document.createRangeMarker(1, 5),
      document.createRangeMarker(2, 6),
      document.createRangeMarker(3, 7)
    );
    Ref<RangeMarker> selectedMarker = new Ref<>();

    assertFalse(document.processRangeMarkersOverlappingWith(3, 4, candidate -> {
      selectedMarker.set(candidate);
      return false;
    }));
    assertNotNull(selectedMarker.get());
    selectedMarker.get().dispose();

    List<RangeMarker> processedMarkers = new ArrayList<>();
    assertTrue(document.processRangeMarkersOverlappingWith(3, 4, candidate -> {
      processedMarkers.add(candidate);
      return true;
    }));

    List<RangeMarker> expectedMarkers = new ArrayList<>(markers);
    expectedMarkers.remove(selectedMarker.get());
    assertThat(processedMarkers).containsExactlyInAnyOrderElementsOf(expectedMarkers);
  }

  // Guards disposal idempotence for invalid markers and ensures repeated calls do not lose their retained offsets.
  @Test
  public void testRepeatedDisposeAfterInvalidationIsIdempotent() {
    RangeMarker marker = createMarker("0123456789", 2, 5);
    deleteString(document, 1, 6);
    assertFalse(marker.isValid());
    TextRange invalidRange = marker.getTextRange();

    marker.dispose();
    marker.dispose();

    assertFalse(marker.isValid());
    assertEquals(invalidRange, marker.getTextRange());
  }

  @Test
  public void testRangeMarkersAreGarbageCollectableAndWhenTheyHaveTheyLeaveNoTracesInDocumentEvenTheirIds() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument("[xxxxxxxxxxxxxx]");
    Ref<RangeMarkerEx> markerRef = new Ref<>((RangeMarkerEx)document.createRangeMarker(0, document.getTextLength()));
    long markerId = markerRef.get().getId();
    Reference<RangeMarkerEx> reference = new WeakReference<>(markerRef.get());
    markerRef.set(null);
    GCUtil.tryGcSoftlyReachableObjects(()->reference.get() == null);

    document.processRangeMarkers(m -> {
      assertNotEquals(markerId, ((RangeMarkerEx)m).getId(), "Found marker with id:" + markerId + ": " + m);
      return true;
    });
  }

  @Test
  public void testRangeHighlightersRecreateBug() {
    Document document = EditorFactory.getInstance().createDocument("[xxxxxxxxxxxxxx]");

    MarkupModel markupModel = DocumentMarkupModel.forDocument(document, getProject(), true);
    for (int i=0; i<2; i++) {
      RangeMarker m = markupModel.addRangeHighlighter(null, 1, 6, 0, HighlighterTargetArea.EXACT_RANGE);
      RangeMarker m2 = markupModel.addRangeHighlighter(null, 2, 7, 0, HighlighterTargetArea.EXACT_RANGE);
      RangeMarker m3 = markupModel.addRangeHighlighter(null, 1, 6, 0, HighlighterTargetArea.EXACT_RANGE);
      markupModel.removeAllHighlighters();
      assertFalse(m.isValid());
      assertFalse(m2.isValid());
      assertFalse(m3.isValid());
    }
  }
  @Test
  public void testValidationBug() {
    Document document = EditorFactory.getInstance().createDocument("[xxxxxxxxxxxxxx]");
    Editor editor = EditorFactory.getInstance().createEditor(document);

    try {
      FoldRegion[] fold = new FoldRegion[1];
      editor.getFoldingModel().runBatchFoldingOperation(() -> fold[0] = editor.getFoldingModel().addFoldRegion(0, 2, ""));
      RangeMarker marker = document.createRangeMarker(0, 2);
      deleteString(document, 1, 2);

      assertTrue(marker.isValid());
      assertNotNull(fold[0]);
    }
    finally {
      EditorFactory.getInstance().releaseEditor(editor);
    }
  }
  @Test
  public void testPersistent() {
    String text = "xxx\nzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz";
    Document document = EditorFactory.getInstance().createDocument(text);
    int startOffset = text.indexOf('z');
    int endOffset = text.lastIndexOf('z');
    RangeMarker marker = document.createRangeMarker(startOffset, endOffset, true);

    replaceString(document, startOffset + 1, endOffset - 1, "ccc");

    assertTrue(marker.isValid());
  }

  @Test
  public void testPersistentMarkerDoesntImpactNormalMarkers() {
    Document doc = new DocumentImpl("text");
    RangeMarker normal = doc.createRangeMarker(1, 3);
    RangeMarker persistent = doc.createRangeMarker(1, 3, true);

    replaceString(doc, 0, 4, "before\ntext\nafter");

    assertTrue(persistent.isValid());
    assertFalse(normal.isValid());
  }

  @Test
  public void testPersistentMarkerDoesUseSharedDiff() {
    String oldText = "alpha\ntarget\nomega";
    String newText = "prefix\nalpha\ntarget\nomega\nsuffix";
    Document document = new DocumentImpl(oldText, true);
    int markerStart = oldText.indexOf("target") + 1;
    RangeMarker marker = document.createRangeMarker(markerStart, markerStart + 3, true);
    AtomicReference<DocumentEventImpl> changeEvent = new AtomicReference<>();
    document.addDocumentListener(new DocumentListener() {
      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        changeEvent.set((DocumentEventImpl)event);
      }
    }, getTestRootDisposable());

    replaceString(document, 0, oldText.length(), newText);

    int expectedStart = newText.indexOf("target") + 1;
    assertTrue(changeEvent.get().getLineDiff().isComputed());
    assertValidMarker(marker, expectedStart, expectedStart + 3);
  }

  @Test
  public void testMoveTextRetargetsMarkers() {
    RangeMarker marker1 = createMarker("01234567890", 1, 3);
    DocumentEx document = (DocumentEx)marker1.getDocument();
    RangeMarker marker2 = document.createRangeMarker(2, 4);

    moveText(document, 0, 5, 8);
    assertEquals("56701234890", document.getText());

    assertValidMarker(marker1, 4, 6);
    assertValidMarker(marker2, 5, 7);
  }

  @Test
  public void testMoveText2() {
    RangeMarker marker1 = createMarker(StringUtil.repeat(" ",100), 0, 0);
    DocumentEx document = (DocumentEx)marker1.getDocument();
    RangeMarker marker2 = document.createRangeMarker(49, 49);

    moveText(document, 0, 1, 49);
    marker1.dispose();
    marker2.dispose();
  }

  @Test
  public void testMoveTextToTheBeginningRetargetsMarkers() {
    RangeMarker marker1 = createMarker("01234567890", 5, 5);
    DocumentEx document = (DocumentEx)marker1.getDocument();
    RangeMarker marker2 = document.createRangeMarker(5, 7);

    moveText(document, 4, 7, 1);
    assertEquals("04561237890", document.getText());

    assertValidMarker(marker1, 2, 2);
    assertValidMarker(marker2, 2, 4);
  }

  @Test
  public void testRangeHighlighterDisposeVsRemoveAllConflict() {
    Document document = EditorFactory.getInstance().createDocument("[xxxxxxxxxxxxxx]");

    MarkupModel markupModel = DocumentMarkupModel.forDocument(document, getProject(), true);
    RangeMarker m = markupModel.addRangeHighlighter(null, 1, 6, 0, HighlighterTargetArea.EXACT_RANGE);
    assertTrue(m.isValid());
    markupModel.removeAllHighlighters();
    assertFalse(m.isValid());
    assertThat(markupModel.getAllHighlighters()).isEmpty();
    m.dispose();
    assertFalse(m.isValid());
  }

  @PerformanceUnitTest
  @Test
  public void testRangeHighlighterLinesInRangeForVeryLongLinePerformance() {
    int N = 500_000;
    Document document = EditorFactory.getInstance().createDocument(StringUtil.repeatSymbol('x', 2 * N));

    MarkupModelEx markupModel = (MarkupModelEx)DocumentMarkupModel.forDocument(document, getProject(), true);
    for (int i=0; i<N-1;i++) {
      markupModel.addRangeHighlighter(null, 2 * i, 2 * i + 1, 0, HighlighterTargetArea.EXACT_RANGE);
    }
    markupModel.addRangeHighlighter(null, N / 2, N / 2 + 1, 0, HighlighterTargetArea.LINES_IN_RANGE);

    Benchmark.newBenchmark(classPlusTestName(), () -> {
      List<RangeHighlighterEx> list = new ArrayList<>();
      CommonProcessors.CollectProcessor<RangeHighlighterEx> coll = new CommonProcessors.CollectProcessor<>(list);
      for (int i=0; i<N-1;i++) {
        list.clear();
        markupModel.processRangeHighlightersOverlappingWith(2*i, 2*i+1, coll);
        assertEquals(2, list.size());  // 1 line plus one exact range marker
      }
    }).runAsStressTest().start();
  }

  @Test
  public void testRangeHighlighterIteratorOrder() {
    Document document = EditorFactory.getInstance().createDocument("1234567890");

    MarkupModelEx markupModel = (MarkupModelEx)DocumentMarkupModel.forDocument(document, getProject(), true);
    RangeHighlighter exact = markupModel.addRangeHighlighter(null, 3, 6, 0, HighlighterTargetArea.EXACT_RANGE);
    RangeHighlighter line = markupModel.addRangeHighlighter(null, 4, 5, 0, HighlighterTargetArea.LINES_IN_RANGE);
    List<RangeHighlighter> list = new ArrayList<>();
    markupModel.processRangeHighlightersOverlappingWith(2, 9, new CommonProcessors.CollectProcessor<>(list));
    assertEquals(Arrays.asList(line, exact), list);
  }

  @Test
  public void testLazyRangeMarkers() {
    psiFile = createFile("x.txt", "xxx");

    LazyRangeMarkerFactoryImpl factory = (LazyRangeMarkerFactoryImpl)LazyRangeMarkerFactory.getInstance(getProject());
    VirtualFile virtualFile = psiFile.getVirtualFile();
    RangeMarker marker = factory.createRangeMarker(virtualFile, 0);
    assertTrue(marker.isValid());
    assertEquals(0, marker.getStartOffset());

    marker.dispose();
    assertFalse(marker.isValid());


    marker = factory.createRangeMarker(virtualFile, 0);
    assertTrue(marker.isValid());
    assertEquals(0, marker.getStartOffset());

    Document document = marker.getDocument();
    insertString(document, 2, "yyy");
    assertTrue(marker.isValid());
    assertEquals(0, marker.getStartOffset());

    marker.dispose();
  }

  @Test
  public void testLazyFileRangeMarkerDoesNotLoadDocument() {
    VirtualFile file = VfsTestUtil.createFile(getSourceRoot(), "lazy.txt", "0123456789");

    RangeMarker marker = LazyRangeMarkerFactory.getInstance(getProject()).createRangeMarker(file, 4);

    assertNull(FileDocumentManager.getInstance().getCachedDocument(file));
    marker.dispose();
    assertNull(FileDocumentManager.getInstance().getCachedDocument(file));
  }

  @Test
  public void testLazyPersistentFileRangeMarkerRestoresLineColumn() {
    VirtualFile file = VfsTestUtil.createFile(getSourceRoot(), "lazy.txt", "zero\none-two\nthree");

    RangeMarker marker = LazyRangeMarkerFactory.getInstance(getProject()).createRangeMarker(file, 1, 3, true);

    assertNull(FileDocumentManager.getInstance().getCachedDocument(file));
    assertEquals(8, marker.getStartOffset());
    assertEquals(8, marker.getEndOffset());
  }

  @Test
  public void testLazyRangeMarkersWithInvalidOffsetWhenNoDocumentCreatedMustInvalidateThemSelvesOnFirstOpportunity() {
    psiFile = createFile("x.txt", "");

    LazyRangeMarkerFactoryImpl factory = (LazyRangeMarkerFactoryImpl)LazyRangeMarkerFactory.getInstance(getProject());
    VirtualFile virtualFile = psiFile.getVirtualFile();

    assertEquals("", psiFile.getText());

    RangeMarker marker = factory.createRangeMarker(virtualFile, 1 /* invalid offset */);

    document = FileDocumentManager.getInstance().getDocument(virtualFile);
    replaceString(document, 0, 0, "\n\t\n");
    assertEquals("\n\t\n", document.getText());
    assertTrue(marker.isValid(), marker.toString());
    assertEquals(0, marker.getStartOffset());
  }

  @Test
  public void testLazyRangeMarkersWithInvalidOffsetWhenNoDocumentCreatedMustInvalidateThemSelvesOnGcedDocumentReload() throws IOException {
    LazyRangeMarkerFactoryImpl factory = (LazyRangeMarkerFactoryImpl)LazyRangeMarkerFactory.getInstance(getProject());
    // need to be physical file, because LightVirtualFile retains Document hard
    VirtualFile virtualFile = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "   ");
    PsiFile psiFile = Objects.requireNonNull(getPsiManager().findFile(virtualFile));
    RangeMarker marker = factory.createRangeMarker(virtualFile, 2);

    assertEquals("   ", psiFile.getText());

    document = FileDocumentManager.getInstance().getDocument(virtualFile);
    assertEquals("   ", document.getText());
    assertTrue(marker.isValid(), marker.toString());
    assertEquals(TextRange.create(2,2), marker.getTextRange());
    
    gcDocument();
    WriteAction.runAndWait(() -> virtualFile.setBinaryContent("".getBytes(StandardCharsets.UTF_8))); // shrink contents to invalidate markers
    Document d2 = FileDocumentManager.getInstance().getDocument(virtualFile);
    assertEquals("", d2.getText());
    assertFalse(marker.isValid());
  }

  @Test
  public void testLazyRangeMarkersWithInvalidOffsetWhenCachedDocumentAlreadyExistsMustRejectInvalidOffsetsRightAway() {
    psiFile = createFile("x.txt", "");

    LazyRangeMarkerFactoryImpl factory = (LazyRangeMarkerFactoryImpl)LazyRangeMarkerFactory.getInstance(getProject());
    VirtualFile virtualFile = psiFile.getVirtualFile();
    document = FileDocumentManager.getInstance().getDocument(virtualFile);

    assertEquals("", psiFile.getText());

    RangeMarker marker = factory.createRangeMarker(virtualFile, 1 /* invalid offset */);
    assertEquals(0, marker.getStartOffset());
    assertTrue(marker.isValid());
  }

  @Test
  public void testNonGreedyMarkersGrowOnAppendingReplace() {
    Document doc = new DocumentImpl("foo");
    RangeMarker marker = doc.createRangeMarker(0, 3);
    assertFalse(marker.isGreedyToLeft());
    assertFalse(marker.isGreedyToRight());

    replaceString(doc, 0, 3, "foobar");
    assertValidMarker(marker, 0, 6);

    replaceString(doc, 0, 3, "goofoo");
    assertValidMarker(marker, 0, 9);
  }

  @Test
  public void testMoveTextDoesntCrash_Stress() {
    AtomicReference<List<Integer>> minOffsets = new AtomicReference<>();
    AtomicInteger failPrinted = new AtomicInteger();
    String text = StringUtil.repeat("blah", 1000);
    IntStream.range(0, 1_000).parallel().forEach(_ -> {
      DocumentEx doc = new DocumentImpl(text, true);
      List<Integer> offsets = new ArrayList<>();

      try {
        List<Integer> oldOffsets = minOffsets.get();
        int n = oldOffsets == null ? 261 : oldOffsets.size()/4;
        //if (iter%1000==0) System.out.println(iter +" (length="+n+")");

        List<RangeMarker> markers = new ArrayList<>();
        for (int i = 0; i < n; i++) {
          int limit = doc.getTextLength() + 1;
          int offset = raaand(limit);
          int startOffset = 1+raaand(limit - 3);
          int endOffset = startOffset + 1 + raaand(limit - startOffset - 2);
          int targetOffset = raaand(limit - (endOffset - startOffset + 1));
          if (targetOffset >= startOffset) targetOffset += endOffset - startOffset+1;

          offsets.add(offset);
          offsets.add(startOffset);
          offsets.add(endOffset);
          offsets.add(targetOffset);
          RangeMarker marker = doc.createRangeMarker(offset, offset);
          markers.add(marker);
          doc.moveText(startOffset, endOffset, targetOffset);
          assertTrue(marker.isValid(), marker.toString());
          for (RangeMarker rm : markers) {
            assertTrue(rm.isValid());
          }
        }
      }
      catch (AssertionError e) {
        List<Integer> updated = minOffsets.updateAndGet(oldMarkers -> oldMarkers == null || offsets.size() < oldMarkers.size() ? offsets : oldMarkers);
        if (updated == offsets && failPrinted.getAndIncrement() < 10) {
          System.err.println("Aha: " + offsets.size() + " " + e+"\n"+minOffsets);
        }
      }
    });
    if (minOffsets.get() != null) {
      System.err.println("Moves and offsets ("+minOffsets.get().size()+"): " + minOffsets);
      fail();
    }
  }

  private static int raaand(int limit) {
    return limit == 0 ? 0 : ThreadLocalRandom.current().nextInt(limit);
  }

  @Test
  public void testWeirdMoveText1() {
    int[] movesAndOffsets = {3375, 520, 1159, 2314, 3445, 1548, 2840, 3667, 333, 2517, 3072, 686, 174, 1703, 2848, 3575, 3380, 782, 2699, 2977, 3162, 903, 2979, 226, 2381, 131, 2996, 3944, 1722, 649, 1429, 2916, 383, 2945, 3273, 383, 500, 415, 1003, 1427, 824, 1400, 1474, 3291, 3386, 2408, 2979, 724, 2536, 242, 1423, 1934, 2562, 1451, 1934, 42, 1247, 3378, 3458, 1839, 3282, 180, 1523, 2905, 2067, 1631, 2476, 2536, 102, 502, 2361, 217, 863, 2898, 3836, 1669, 166, 3023, 3034, 2631, 2682, 3877, 3891, 88, 1708, 199, 957, 2563, 3608, 345, 2002, 3037, 1099, 55, 132, 3972, 3877, 3158, 3757, 3830, 3318, 500, 1136, 1729, 2198, 1742, 2851, 219, 1381, 66, 2743, 2990, 1549, 1466, 3407, 3945, 658, 2968, 3756, 1199, 1278, 1581, 2556, 2654, 2999, 603, 2765, 25, 1942, 1143, 3167, 1060, 1003, 671, 975, 3487, 2876, 104, 388, 1715, 3022, 670, 1685, 3834, 1595, 701, 2077, 3565, 1072, 2746, 3872, 1479, 1514, 166, 1226, 3743, 2557, 2887, 3477, 899, 3963, 1840, 3177, 500, 2947, 75, 2249, 2495, 1207, 3817, 3923, 1236, 3317, 513, 1566, 2376, 678, 1109, 2081, 104, 865, 2120, 3331, 588, 265, 1458, 3843, 312, 3813, 709, 934, 1754, 3914, 1769, 2724, 432, 371, 410, 994, 383, 747, 564, 2239, 3072, 3770, 761, 2889, 3748, 2845, 673, 803, 1127, 3538, 233, 1525, 3843, 680, 685, 1618, 2816, 150, 3155, 3972, 1316, 3992, 697, 2771, 3572, 3930, 1285, 1914, 2748, 1480, 1362, 3120, 435, 2250, 2175, 3214, 37, 1431, 765, 1807, 3032, 2566, 1388, 3415, 989, 1078, 2498, 3482, 710, 2780, 613, 914, 449, 3955, 95, 3197, 3491};
    doTextMoves(movesAndOffsets);
  }
  @Test
  public void testWeirdMoveText2() {
    int[] movesAndOffsets = {686, 2802, 3005, 2522, 781, 2766, 3857, 827, 2343, 1686, 2001, 3625, 1193, 472, 3300, 3537, 421, 2255, 2826, 3423, 3650, 2040, 2706, 1877, 2331, 1033, 3226, 134, 115, 3776, 3837, 2422, 1916, 3478, 3863, 54, 3365, 1245, 2089, 779, 3778, 1483, 1723, 1245, 1496, 662, 1091, 427, 1580, 2763, 3723, 1778, 3736, 2016, 3854, 966, 863, 291, 582, 2933, 156, 1612, 3241, 1351, 559, 1121, 2315, 831, 2450, 1488, 3620, 1444, 606, 590, 3012, 3724, 2555, 3635, 3905, 1221, 3268, 2925, 3603, 221, 2667, 2821, 3176, 2770, 3992, 1782, 2125, 3450, 3690, 3356, 3608, 1244, 3900, 770, 1596, 503, 1213, 3642, 3959, 1905, 2711, 3827, 3999, 1934, 2215, 1391, 1882, 2298, 2637, 3201, 3395, 1565, 3542, 2745, 2992, 2708, 2278, 352, 2875, 3636, 574, 710, 1443, 2808, 1516, 2351, 3069, 520, 833, 2271, 2671, 3451, 2679, 3692, 3712, 1838, 1767, 1782, 3447, 3768, 1494, 1288, 1649, 1677, 1335, 127, 1697, 3297, 1445, 3564, 3691, 3032, 2155, 82, 717, 2360, 1314, 316, 3024, 3268, 2293, 283, 3825, 3968, 1708, 1411, 1471, 159, 925, 3245, 3492, 2623, 2164, 586, 3208, 3940, 3761, 1763, 2531, 837, 523, 3202, 3282, 44, 1770, 1527, 3101, 558, 2776, 1352, 1560, 1230, 3998, 3570, 3696, 3222, 1989, 567, 1919, 2735, 2934, 3357, 3594, 3710, 1289, 3452, 3781, 1765, 1127, 1482, 1961, 1154, 487, 3740, 3977, 2453, 3305, 3266, 3921, 2943, 3509, 637, 3081, 3514, 50, 3035, 3678, 3866, 3024, 1789, 2211, 2779, 3950, 2330, 2687, 2267, 1738, 2599, 2644, 2074, 3812, 3540, 3609, 2484, 2616, 1443, 3211, 408, 2718, 1909, 2136, 1073, 1808, 102, 3239, 55, 3239, 3492, 3525, 1099};
    doTextMoves(movesAndOffsets);
  }

  private static void doTextMoves(int[] movesAndOffsets) {
    DocumentEx doc = new DocumentImpl(StringUtil.repeat("blah", 1000));
    List<RangeMarker> markers = new ArrayList<>();
    for (int i = 0; i < movesAndOffsets.length; i+=4) {
      int offset = movesAndOffsets[i];
      int startOffset=movesAndOffsets[i+1];
      int endOffset=movesAndOffsets[i+2];
      int targetOffset=movesAndOffsets[i+3];
      RangeMarker marker = doc.createRangeMarker(offset, offset);
      markers.add(marker);

      moveText(doc, startOffset, endOffset, targetOffset);
      assertTrue(marker.isValid(), marker.toString());
      for (RangeMarker rm : markers) {
        assertTrue(rm.isValid());
      }
    }
  }

  @PerformanceUnitTest
  @Test
  public void testGetStartEndOffsetPerformance() {
    doTestGetStartEndOffsetPerformance(4_000);
  }

  @PerformanceUnitTest
  @Test
  public void testGetStartEndOffsetWithUniqueRangesPerformance() {
    doTestGetStartEndOffsetPerformance(100_000);
  }

  private void doTestGetStartEndOffsetPerformance(int documentLength) {
    Document doc = new DocumentImpl(StringUtil.repeat("blah", documentLength / 4));
    int N = 100_000;
    RangeMarker[] markers = new RangeMarker[N];
    for (int i = 0; i < N; i++) {
      int start = i % doc.getTextLength();
      int end = start + 1;
      RangeMarker marker = doc.createRangeMarker(start, end);
      markers[i] = marker;
    }
    insertString(doc, 0, " ");
    for (RangeMarker rm : markers) {
      assertTrue(rm.isValid());
    }
    Benchmark.newBenchmark(classPlusTestName(), ()->{
      for (int i=0; i<1000; i++) {
        int length = 0;
        for (RangeMarker rm : markers) {
          length += rm.getEndOffset() - rm.getStartOffset();
        }
        assertEquals(markers.length, length);
      }
    }).runAsStressTest().start();
    deleteString(doc, 0, 1);
  }

  @PerformanceUnitTest
  @Test
  public void testGetOffsetAfterStructuralModificationPerformance() {
    Document doc = new DocumentImpl(StringUtil.repeat("blah", 1000));
    List<RangeMarker> markers = new ArrayList<>();
    int N = 100_000;
    for (int i = 0; i < N; i++) {
      int start = i % doc.getTextLength();
      int end = start + 1;
      RangeMarker marker = doc.createRangeMarker(start, end);
      markers.add(marker);
    }
    Benchmark.newBenchmark(classPlusTestName(), ()->{
      insertString(doc, 0, " ");
      for (int i=0; i<100; i++) {
        for (int j = 0; j < markers.size(); j++) {
          RangeMarker rm = markers.get(j);
          rm.setGreedyToLeft(!rm.isGreedyToLeft());
          int length = rm.getEndOffset() - rm.getStartOffset();
          assertEquals(1, length);
          assertTrue(rm.isValid());
        }
      }
      deleteString(doc, 0, 1);
    }).runAsStressTest().start();
  }

  @PerformanceUnitTest
  @Test
  public void testDocModificationPerformance() {
    Document doc = new DocumentImpl(StringUtil.repeat("blah", 1000));
    List<RangeMarker> markers = new ArrayList<>();
    int N = 100_000;
    for (int i = 0; i < N; i++) {
      int start = i % doc.getTextLength();
      int end = start + 1;
      RangeMarker marker = doc.createRangeMarker(start, end);
      markers.add(marker);
    }
    FileEditorManager.getInstance(getProject()); // warmup
    Benchmark.newBenchmark(classPlusTestName(), ()->{
      for (int i=0; i<15000; i++) {
        insertString(doc, 0, " ");
        deleteString(doc, 0, 1);
      }
    }).runAsStressTest().start();
    for (RangeMarker rm : markers) {
      assertTrue(rm.isValid());
    }
  }

  @PerformanceUnitTest
  @Test
  public void testReplaceMostOfDocumentWithManyMarkersPerformance() {
    int N = 80_000;
    // a line for each marker
    String text = StringUtil.repeat("abcdefghij\n", N);
    Ref<Document> doc = new Ref<>();
    List<RangeMarker> markers = new ArrayList<>(N);
    Benchmark.newBenchmark(classPlusTestName(), () -> {
      replaceString(doc.get(), text.length() / 4, text.length(), "replacement\n");
    }).setup(() -> {
      markers.forEach(marker -> marker.dispose());
      markers.clear();
      doc.set(new DocumentImpl(text));
      for (int i = 0; i < N; i++) {
        int offset = i * (text.length() / N);
        markers.add(doc.get().createRangeMarker(offset, offset + 5));
      }
    }).runAsStressTest().start();
    assertEquals(N / 4, markers.stream().filter(marker -> marker.isValid()).count());
  }

  @PerformanceUnitTest
  @Test
  public void testRMInsertDisposePerformance() {
    Document doc = new DocumentImpl(StringUtil.repeat("blah", 1000));
    int N = 1_000_000;
    List<RangeMarker> markers = new ArrayList<>(N);
    Benchmark.newBenchmark(classPlusTestName(), ()->{
      for (int i = 0; i < N; i++) {
        int start = i % doc.getTextLength();
        int end = start + 1;
        RangeMarker marker = doc.createRangeMarker(start, end);
        markers.add(marker);
      }
      for (RangeMarker marker : markers) {
        marker.dispose();
      }
      markers.clear();
    }).runAsStressTest().start();
  }

  @PerformanceUnitTest
  @Test
  public void testProcessOverlappingPerformance() {
    DocumentEx doc = new DocumentImpl(StringUtil.repeat("blah", 1000));
    int N = 100_000;
    List<RangeMarker> markers = new ArrayList<>(N);
    for (int i = 0; i < N; i++) {
      int start = i % doc.getTextLength();
      int end = start + 1;
      RangeMarker marker = doc.createRangeMarker(start, end);
      markers.add(marker);
    }
    Benchmark.newBenchmark(classPlusTestName(), ()->{
      for (int it = 0; it < 2_000; it++) {
        for (int i = 1; i < doc.getTextLength() - 1; i++) {
          boolean result = doc.processRangeMarkersOverlappingWith(i, i + 1, _ -> false);
          assertFalse(result);
        }
      }
    }).runAsStressTest().start();
    assertThat(markers).isNotEmpty();
  }

  /// we run the tests here twice: as [RangeMarkerTest] and [com.intellij.openapi.editor.impl.marker.PRangeMarkerTest]
  /// so we have to distinguish artifact names
  private @NotNull String classPlusTestName() {
    return this.getClass().getSimpleName() + "." + getTestName();
  }

  @Test
  public void testRangeMarkerContinuesToReceiveEventsFromDocumentAfterItsBeingGcedAndRecreatedAgain() {
    // need to be physical file
    VirtualFile vf = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "blah");
    PsiFile psiFile = Objects.requireNonNull(getPsiManager().findFile(vf));
    RangeMarker[] marker = {createMarker(psiFile, 0, 4)};
    RangeMarker[] persistentMarker = {document.createRangeMarker(0, 4, true)};
    int docHash0 = System.identityHashCode(document);
    gcDocument();
    assertTrue(marker[0].isValid());
    assertTrue(persistentMarker[0].isValid());

    document = Objects.requireNonNull(PsiDocumentManager.getInstance(getProject()).getDocument(psiFile));
    int docHash1 = System.identityHashCode(document);
    assertNotSame(docHash0, docHash1);

    WriteCommandAction.runWriteCommandAction(getProject(), ()->document.insertString(2,"000"));
    assertTrue(marker[0].isValid());
    assertEquals("bl000ah", marker[0].getTextRange().substring(document.getText()));
    assertTrue(persistentMarker[0].isValid());
    assertEquals("bl000ah", persistentMarker[0].getTextRange().substring(document.getText()));
    gcDocument();
    checkRMTreesAreGCedWhenNoReachableRangeMarkersLeft(vf, marker, persistentMarker);
  }

  private void gcDocument() {
    EDT.assertIsEdt();
    FileDocumentManager.getInstance().saveAllDocuments();
    assertNotNull(document);
    Reference<Document> ref = new WeakReference<>(document);
    psiFile = null;
    fileNode = null;
    document = null;
    TestTimeOut t = TestTimeOut.setTimeout(100, TimeUnit.SECONDS);
    GCUtil.tryGcSoftlyReachableObjects(() -> {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      return ref.get() == null || t.isTimedOut();
    });
    Document d = ref.get();
    if (t.isTimedOut() && d != null) {
      int hashCode = System.identityHashCode(d);
      Class<?> aClass = d.getClass();
      //Help GC, even in interpreter mode
      //noinspection UnusedAssignment
      d = null;
      LeakHunter.checkLeak(LeakHunter.allRoots(), aClass, leakedDoc -> System.identityHashCode(leakedDoc) == hashCode);
      fail("Unable to gc the document");
    }
  }

  @Test
  public void testRangeMarkerUpdatesItselfEvenWhenDocumentIsGCedAndVirtualFileChanges() throws IOException {
    // need to be physical file
    VirtualFile vf = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "blah");
    PsiFile psiFile = Objects.requireNonNull(getPsiManager().findFile(vf));
    RangeMarker[] marker = {createMarker(psiFile, 1, 3)};
    RangeMarker[] persistentMarker = {document.createRangeMarker(1, 3, true)};
    int docHash0 = System.identityHashCode(document);
    gcDocument();
    assertTrue(marker[0].isValid());
    assertTrue(persistentMarker[0].isValid());

    String newText = "0123blah";
    WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<Object, IOException>)()->{
      vf.setBinaryContent(newText.getBytes(StandardCharsets.UTF_8));
      return null;
    });

    document = Objects.requireNonNull(PsiDocumentManager.getInstance(getProject()).getDocument(psiFile));
    int docHash1 = System.identityHashCode(document);
    assertNotSame(docHash0, docHash1);
    assertEquals(newText, document.getText());

    assertTrue(marker[0].isValid());
    assertEquals("la", marker[0].getTextRange().substring(document.getText()));
    assertTrue(persistentMarker[0].isValid());
    assertEquals("la", persistentMarker[0].getTextRange().substring(document.getText()));
    gcDocument();
    checkRMTreesAreGCedWhenNoReachableRangeMarkersLeft(vf, marker, persistentMarker);
  }

  @Test
  public void testSnapshotRangeMarkerAloneUpdatesItselfWhenDocumentIsGCedAndVirtualFileChanges() throws IOException {
    VirtualFile vf = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "blah");
    PsiFile psiFile = Objects.requireNonNull(getPsiManager().findFile(vf));
    RangeMarker marker = createMarker(psiFile, 1, 3);
    int oldDocumentHash = System.identityHashCode(document);

    gcDocument();
    assertNull(FileDocumentManager.getInstance().getCachedDocument(vf));
    assertTrue(marker.isValid());
    assertNull(FileDocumentManager.getInstance().getCachedDocument(vf));

    String newText = "0123blah";
    WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<Object, IOException>)() -> {
      vf.setBinaryContent(newText.getBytes(StandardCharsets.UTF_8));
      return null;
    });

    document = Objects.requireNonNull(PsiDocumentManager.getInstance(getProject()).getDocument(psiFile));
    assertNotSame(oldDocumentHash, System.identityHashCode(document));
    assertEquals(newText, document.getText());
    assertTrue(marker.isValid());
    assertEquals("la", marker.getTextRange().substring(document.getText()));

    gcDocument();
    assertNull(FileDocumentManager.getInstance().getCachedDocument(vf));
    assertTrue(marker.isValid());
    assertEquals(new TextRange(5, 7), marker.getTextRange());
    assertNull(FileDocumentManager.getInstance().getCachedDocument(vf));
  }

  @Test
  public void testLazyPersistentRangeMarkerCreatedFromLineColumnMustRestoreItselfWhenDocumentIsLoaded() {
    // need to be physical file
    VirtualFile vf = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "blah\nblah2\nblah3");
    RangeMarker marker = LazyRangeMarkerFactory.getInstance(getProject()).createRangeMarker(vf, 1, 2, true);
    assertNull(FileDocumentManager.getInstance().getCachedDocument(vf));

    document = FileDocumentManager.getInstance().getDocument(vf);
    assertNotNull(document);

    assertTrue(marker.isValid());
    assertEquals(7, marker.getStartOffset());
    assertEquals(7, marker.getEndOffset());
  }

  @Test
  public void testLazyPersistentRangeMarkerMustRestoreItselfWhenDocumentIsCollectedAndThenLoadedBack() {
    // need to be physical file
    VirtualFile vf = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "blah\nblah2\nblah3");
    //RangeMarker marker = LazyRangeMarkerFactory.getInstance(getProject()).createRangeMarker(vf, 1, 2, true);
    RangeMarker marker = RMTreeReference.createRangeMarkerForVirtualFile(vf, 0, 1, 2, 1, 2, true);
    assertNull(FileDocumentManager.getInstance().getCachedDocument(vf));

    document = FileDocumentManager.getInstance().getDocument(vf);
    assertNotNull(document);

    assertTrue(marker.isValid());
    assertEquals(7, marker.getStartOffset());
    assertEquals(7, marker.getEndOffset());

    gcDocument();
    assertNull(FileDocumentManager.getInstance().getCachedDocument(vf));

    document = FileDocumentManager.getInstance().getDocument(vf);
    assertNotNull(document);

    assertTrue(marker.isValid());
    assertEquals(7, marker.getStartOffset());
    assertEquals(7, marker.getEndOffset());
  }

  private static void checkRMTreesAreGCedWhenNoReachableRangeMarkersLeft(@NotNull VirtualFile vf,
                                                                         RangeMarker @NotNull [] marker,
                                                                         RangeMarker @NotNull [] persistentMarker) {
    Reference<RangeMarker> markerRef = new WeakReference<>(marker[0]);
    Reference<RangeMarker> persistentMarkerRef = new WeakReference<>(persistentMarker[0]);
    marker[0] = null;
    persistentMarker[0] = null;
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    new TestDaemonCodeAnalyzerImpl(getProject()).waitForUpdateFileStatusBackgroundQueueInTests();
    while (markerRef.get() != null || persistentMarkerRef.get() != null) {
      GCUtil.tryGcSoftlyReachableObjects();
      UIUtil.dispatchAllInvocationEvents();
    }

    RMTreeReference.processQueue();

    UIUtil.dispatchAllInvocationEvents();

    assertFalse(RMTreeReference.areRangeMarkersRetainedFor0(vf));
  }

  @Test
  public void testDocumentGcedThenRecreatedThenNewRangeMarkerCreatedThenDocumentGcedThenRecreated() {
    // need to be physical file
    VirtualFile vf = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "blah");
    PsiFile psiFile = Objects.requireNonNull(getPsiManager().findFile(vf));
    document = documentManager.getDocument(psiFile);
    int docHash0 = System.identityHashCode(document);
    RangeMarker[] oldmarker = {createMarker(psiFile, 1, 3)};
    gcDocument();

    // 1st resurrection
    RangeMarker[] marker = {createMarker(psiFile, 1, 3)};
    RangeMarker[] persistentMarker = {document.createRangeMarker(1, 3, true)};
    assertTrue(marker[0].isValid());
    assertEquals("la", marker[0].getTextRange().substring(document.getText()));
    assertTrue(persistentMarker[0].isValid());
    assertEquals("la", persistentMarker[0].getTextRange().substring(document.getText()));
    int docHash1 = System.identityHashCode(document);
    assertNotSame(docHash0, docHash1);
    assertTrue(oldmarker[0].isValid());
    gcDocument();

    // 2nd resurrection
    document = Objects.requireNonNull(PsiDocumentManager.getInstance(getProject()).getDocument(psiFile));
    int docHash2 = System.identityHashCode(document);
    assertNotSame(docHash0, docHash1);
    assertNotSame(docHash0, docHash2);
    Set<RangeMarker> collectedMarkers = new HashSet<>();
    ((DocumentEx)document).processRangeMarkers(new CommonProcessors.CollectProcessor<>(collectedMarkers));
    assertThat(collectedMarkers).containsExactlyInAnyOrder(marker[0], persistentMarker[0], oldmarker[0]);
    collectedMarkers.clear();
    assertTrue(oldmarker[0].isValid());

    WriteCommandAction.runWriteCommandAction(getProject(), ()->document.insertString(2,"000"));

    assertTrue(marker[0].isValid());
    assertEquals("l000a", marker[0].getTextRange().substring(document.getText()));
    assertTrue(persistentMarker[0].isValid());
    assertEquals("l000a", persistentMarker[0].getTextRange().substring(document.getText()));
    assertTrue(oldmarker[0].isValid());
    oldmarker[0] = null;
    gcDocument();
    checkRMTreesAreGCedWhenNoReachableRangeMarkersLeft(vf, marker, persistentMarker);
  }

  @Test
  public void testRangeMarkerMustNotCreatePotentiallyExpensiveDocumentOnDispose() {
    // need to be physical file
    VirtualFile vf = VfsTestUtil.createFile(getSourceRoot(), "x.txt", "blah");
    RangeMarker m = LazyRangeMarkerFactory.getInstance(getProject()).createRangeMarker(vf, 1);
    assertNull(FileDocumentManager.getInstance().getCachedDocument(vf));

    getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(PsiDocumentListener.TOPIC, (doc, _, _) -> {
      if (vf.equals(FileDocumentManager.getInstance().getFile(doc))) {
        fail("document created");
      }
    });

    m.dispose();
  }

  @Test
  public void testGetTextRangeMustBeAtomic_Stress() throws ExecutionException, InterruptedException {
    int len = 1000;
    Document document = EditorFactory.getInstance().createDocument(" ".repeat(len));
    RangeMarker marker = document.createRangeMarker(10, 11);

    TestTimeOut t = TestTimeOut.setTimeout(10, TimeUnit.SECONDS);
    Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
      while (!t.isTimedOut()) {
        TextRange range = marker.getTextRange();
        assertEquals(1, range.getLength(), range.toString());
      }
    });
    while (!t.isTimedOut()) {
      insertString(document, 0, "x");
      Thread.yield();
      deleteString(document, 0, 1);
    }
    future.get();
    Reference.reachabilityFence(document);
  }

  @Test
  public void testRangeMarkerMustPreserveItsOffsetsSomeTimeAfterDeath() {
    checkCreateRemove(
      () -> createMarker("xxxxx", 1, 3),
      marker -> marker.dispose());

    checkCreateRemove(
      () -> createMarker("xxxxx", 2, 3),
      marker -> ((DocumentEx)marker.getDocument()).removeRangeMarker((RangeMarkerEx)marker));

    checkCreateRemove(
      () -> (RangeMarkerEx)DocumentMarkupModel.forDocument(document, getProject(), true).addRangeHighlighter(2, 4, 0, null, HighlighterTargetArea.EXACT_RANGE),
      highlighter -> highlighter.dispose());

    checkCreateRemove(
      () -> (RangeMarkerEx)DocumentMarkupModel.forDocument(document, getProject(), true).addRangeHighlighter(2, 4, 0, null, HighlighterTargetArea.EXACT_RANGE),
      highlighter -> DocumentMarkupModel.forDocument(document, getProject(), true).removeHighlighter((RangeHighlighter)highlighter));

    checkCreateRemove(
      () -> {
        VirtualFile virtualFile = createFile("x.txt", "xxx").getVirtualFile();
        return (RangeMarkerEx)LazyRangeMarkerFactory.getInstance(getProject()).createRangeMarker(virtualFile, 2);
      },
      marker1 -> marker1.dispose());
    
    checkCreateRemove(
      () -> {
        VirtualFile virtualFile = createFile("x.txt", "xxx").getVirtualFile();
        return (RangeMarkerEx)LazyRangeMarkerFactory.getInstance(getProject()).createRangeMarker(virtualFile, 2);
      },
      marker -> {
        gcDocument();
        marker.dispose();
      });
  }

  private static void checkCreateRemove(@NotNull Supplier<? extends RangeMarkerEx> creator, @NotNull Consumer<? super RangeMarker> remover) {
    RangeMarkerEx marker = creator.get();
    assertTrue(marker.isValid());
    TextRange initialRange = marker.getTextRange();
    insertString(marker.getDocument(), 0, "x");
    TextRange range = marker.getTextRange();
    assertEquals(initialRange.shiftRight(1), range);
    remover.accept(marker);
    assertFalse(marker.isValid());
    assertEquals(range.getStartOffset(), marker.getStartOffset());
    assertEquals(range.getEndOffset(), marker.getEndOffset());
    assertEquals(range, marker.getTextRange());
    assertEquals(TextRangeScalarUtil.toScalarRange(range), marker.getScalarRange());
  }

  @Test
  public void testInvalidOffsetMustThrow() {
    assertThrows(IllegalArgumentException.class, () -> createMarker("xxxx", 2, 1));
    assertThrows(IllegalArgumentException.class, () -> createMarker("xxxx", -1, 1));
    assertThrows(IllegalArgumentException.class, () -> createMarker("xxxx", 1, 5));
  }

  @Test
  public void testRangeMarkerImplThrowsWhenSnapshotEngineIsEnabled() {
    DocumentEx document = (DocumentEx)EditorFactory.getInstance().createDocument("");
    if (RangeMarkers.Holder.USE_PMARKER_IMPLEMENTATION) {
      assertThrows(AssertionError.class, () -> new RangeMarkerImpl(document, 0, 0, true, false));
    }
    else {
      RangeMarkerImpl marker = new RangeMarkerImpl(document, 0, 0, true, false);
      assertTrue(marker.isValid());
      marker.dispose();
    }
  }

  @Test
  public void testUnderlyingTextDeletionMustLeadToInvalidation() {
    RangeMarker marker = createMarker("12345", 1, 3);
    deleteString(document, 0, 4);
    assertFalse(marker.isValid());
  }

  @Test
  public void testReplaceNotGreedy() {
    RangeMarker marker = createMarker(" ".repeat(10), 1, 3);
    replaceString(document, 0, 2, "xxx");
    assertEquals(TextRange.create(3,4), marker.getTextRange());
  }
  
  @Test
  public void testReplaceBeforeGreedy() {
    RangeMarker marker = createMarker(" ".repeat(10), 1, 3);
    marker.setGreedyToLeft(true);
    replaceString(document, 0, 1, "xxx");
    assertTrue(marker.isValid());
    assertEquals(TextRange.create(3,5), marker.getTextRange());
  }
}
