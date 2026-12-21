// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.util.TextRange;
import com.intellij.pom.tree.events.impl.TreeChangeEventImpl;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiErrorElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiRecursiveElementVisitor;
import com.intellij.psi.impl.BlockSupportImpl;
import com.intellij.psi.impl.NodeReparse;
import com.intellij.psi.impl.ChangedPsiRangeUtil;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.psi.impl.DiffLog;
import com.intellij.psi.impl.RangeReparseVerifier;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.tree.LeafElement;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.util.containers.ContainerUtil;
import junit.framework.TestCase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

import static org.junit.Assert.fail;

public final class ParsingTestUtil {
  private static final String SEPARATOR = "---------------";
  private static final String NL_SEPARATOR_NL = "\n" + SEPARATOR + "\n";

  private ParsingTestUtil() {
  }

  /**
   * Ensures that none of psi subtrees contains {@link PsiErrorElement} or fails
   */
  public static void assertNoPsiErrorElementsInAllSubTrees(@NotNull PsiFile file) {
    for (PsiFile subTree : file.getViewProvider().getAllFiles()) {
      assertNoPsiErrorElements(subTree);
    }
  }

  /**
   * Ensures that {@code file} contains no {@link PsiErrorElement} or fails
   *
   * @see #assertNoPsiErrorElementsInAllSubTrees(PsiFile)
   */
  public static void assertNoPsiErrorElements(@NotNull PsiFile file) {
    List<String> errors = new ArrayList<>();
    file.accept(new PsiRecursiveElementVisitor() {
      @Override
      public void visitErrorElement(@NotNull PsiErrorElement element) {
        errors.add(element.getTextOffset() + ": " + element.getErrorDescription());
        super.visitErrorElement(element);
      }
    });
    if (!errors.isEmpty()) {
      fail("Found PsiElement errors at offsets:\n" + String.join("\n", errors));
    }
  }

  /**
   * Visits all PSI elements of {@code file}, so that the parser builds the full tree.
   */
  public static void ensureParsed(@NotNull PsiFile file) {
    file.accept(new PsiElementVisitor() {
      @Override
      public void visitElement(@NotNull PsiElement element) {
        element.acceptChildren(this);
      }
    });
  }

  /**
   * Checks the safe points of each node of {@link com.intellij.psi.tree.IReparseableChildrenElementType} in {@code file} against its parser,
   * see {@link RangeReparseVerifier#checkSafePoints}. Fails on the first problem.
   * The parser tests run it on each test file, so a change of a grammar that makes a safe point wrong fails in the same commit.
   */
  public static void checkSafePoints(@NotNull PsiFile file) {
    String problem = findSafePointProblem(file);
    if (problem != null) {
      fail(problem);
    }
  }

  /**
   * Returns the description of the first problem of {@link RangeReparseVerifier#checkSafePoints} in the tree of {@code file}, or null.
   * The walk keeps its own stack, so a deep tree does not overflow the thread stack.
   */
  public static @Nullable String findSafePointProblem(@NotNull PsiFile file) {
    Deque<ASTNode> nodes = new ArrayDeque<>();
    nodes.push(file.getNode());
    while (!nodes.isEmpty()) {
      ASTNode node = nodes.pop();
      String problem = RangeReparseVerifier.checkSafePoints(node);
      if (problem != null) {
        return problem;
      }
      for (ASTNode child = node.getLastChildNode(); child != null; child = child.getTreePrev()) {
        if (!(child instanceof LeafElement)) {
          nodes.push(child);
        }
      }
    }
    return null;
  }

  /**
   * Reparses the full text of {@code file}. Fails if the PSI tree changes or if the reparse fires PSI events.
   */
  public static void ensureCorrectReparse(@NotNull PsiFile file) {
    ensureCorrectReparse(file, true);
  }

  static void ensureCorrectReparse(@NotNull PsiFile file, boolean isCheckNoPsiEventsOnReparse) {
    final String psiToStringDefault = DebugUtil.psiToString(file, true, false);

    TreeChangeEventImpl event = InternalPsiVersioning.runModificationOfVersionedPsi(() -> {
      return DebugUtil.performPsiModification("ensureCorrectReparse", () -> {
        String fileText = file.getText();
        DiffLog diffLog = new BlockSupportImpl().reparseRange(
          file, file.getNode(), TextRange.allOf(fileText), fileText, new EmptyProgressIndicator(), fileText
        );
        return diffLog.performActualPsiChange(file);
      });
    });

    TestCase.assertEquals(psiToStringDefault, DebugUtil.psiToString(file, true, false));

    // this if-check is only for compatibility reasons! Please fix your parser instead of employing the flag!
    if (isCheckNoPsiEventsOnReparse) {
      UsefulTestCase.assertEmpty(event.getChangedElements());
    }
  }

  /**
   * @return string with all subtrees of the {@code psiFile} serialized with spaces and without ranges
   */
  public static @NotNull String psiFileToString(@NotNull PsiFile psiFile) {
    StringBuilder result = new StringBuilder();
    for (PsiFile subTree : psiFile.getViewProvider().getAllFiles()) {
      result.append("Language: ").append(subTree.getLanguage()).append("\n").append(DebugUtil.psiToString(subTree, true, false));
    }
    return result.toString();
  }

  /**
   * Checks if {@code psiFile} updated with {@code newFileText} can be partially parsed. Stores re-parsing result for all subtrees of the file.
   * Asserts that incremental parsing is consistent with full reparse with the updated text.
   */
  public static void testIncrementalParsing(@NotNull PsiFile psiFile,
                                            @NotNull CharSequence newFileText,
                                            @NotNull String answersFilePath,
                                            boolean checkInitialTreeForErrors,
                                            boolean checkFinalTreeForErrors) {
    if (checkInitialTreeForErrors) {
      assertNoPsiErrorElements(psiFile);
    }
    var project = psiFile.getProject();
    var psiDocumentManager = PsiDocumentManager.getInstance(project);
    var fileDocument = psiDocumentManager.getDocument(psiFile);
    TestCase.assertNotNull(fileDocument);
    psiDocumentManager.commitDocument(fileDocument);

    var originalText = fileDocument.getCharsSequence();
    StringBuilder result = new StringBuilder("Original text:")
      .append(NL_SEPARATOR_NL)
      .append(originalText)
      .append(NL_SEPARATOR_NL);

    var allFiles = psiFile.getViewProvider().getAllFiles();

    for (PsiFile subTree : ContainerUtil.sorted(allFiles, Comparator.comparing(it -> it.getLanguage().getID()))) {
      UsefulTestCase.assertInstanceOf(subTree, PsiFileImpl.class);
      var subTreeFile = (PsiFileImpl)subTree;
      TextRange changedRange =
        ChangedPsiRangeUtil.getChangedPsiRange(subTreeFile, Objects.requireNonNull(subTreeFile.getTreeElement()), newFileText);
      TestCase.assertNotNull("No changes found", changedRange);
      NodeReparse.Replaced reparseableRoots = ReadAction.computeBlocking(
        () -> BlockSupportImpl.reparseIncrementally(subTreeFile, subTree.getNode(), changedRange, newFileText)
      );
      result.append("Subtree: ").append(subTree.getLanguage()).append(NL_SEPARATOR_NL);
      serializeReparseableRoots(reparseableRoots, result, newFileText);
      result.append(NL_SEPARATOR_NL);
    }

    ApplicationManager.getApplication().invokeAndWait(() -> {
      WriteAction.run(() -> {
        fileDocument.setText(newFileText);
        psiDocumentManager.commitDocument(fileDocument);
      });
    });
    var psiBeforeCommit = psiFileToString(psiFile);
    WriteCommandAction.runWriteCommandAction(project, () -> {
      fileDocument.setText("");
      psiDocumentManager.commitDocument(fileDocument);
      fileDocument.setText(newFileText);
      psiDocumentManager.commitDocument(fileDocument);
    });

    TestCase.assertEquals("Reparsing error", psiFileToString(psiFile), psiBeforeCommit);
    if (checkFinalTreeForErrors) {
      assertNoPsiErrorElementsInAllSubTrees(psiFile);
    }
    UsefulTestCase.assertSameLinesWithFile(answersFilePath, result.toString(), false);
  }

  private static void serializeReparseableRoots(@Nullable NodeReparse.Replaced reparseableRoots,
                                                @NotNull StringBuilder result,
                                                @NotNull CharSequence newText) {
    TextRange reparsedRange;
    if (reparseableRoots == null) {
      reparsedRange = TextRange.create(0, newText.length());
    }
    else if (reparseableRoots instanceof NodeReparse.RangeReplaced range) {
      // A range reparse replaces the old children of the range, up to the old safe point of the stop, with the new children.
      int length = 0;
      for (ASTNode child = range.getFirstNewChild(); child != null; child = child.getTreeNext()) {
        length += child.getTextLength();
        if (child == range.getLastNewChild()) break;
      }
      reparsedRange = TextRange.from(range.getFirstOldChild().getStartOffset(), length);
    }
    else {
      reparsedRange = TextRange.from(reparseableRoots.getOldNode().getStartOffset(), reparseableRoots.getNewNode().getTextLength());
    }
    result.append(newText, 0, reparsedRange.getStartOffset());
    result.append("<reparse>");
    result.append(newText, reparsedRange.getStartOffset(), reparsedRange.getEndOffset());
    result.append("</reparse>");
    result.append(newText, reparsedRange.getEndOffset(), newText.length());
  }
}
