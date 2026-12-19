// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl;

import com.intellij.lang.ASTNode;
import com.intellij.lang.FileASTNode;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.progress.ProgressIndicatorProvider;
import com.intellij.pom.PomManager;
import com.intellij.pom.PomModel;
import com.intellij.pom.event.PomModelEvent;
import com.intellij.pom.impl.PomTransactionBase;
import com.intellij.pom.tree.TreeAspect;
import com.intellij.pom.tree.events.impl.TreeChangeEventImpl;
import com.intellij.psi.AbstractFileViewProvider;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.tree.CompositeElement;
import com.intellij.psi.impl.source.tree.FileElement;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.impl.source.tree.TreeUtil;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.util.diff.DiffTreeChangeBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A utility class for making and managing changes to an Abstract Syntax Tree (AST).
 * This class works like a tool for building and applying updates to the tree structure,
 * using a delayed execution approach to handle the changes efficiently.
 * <p>
 * The class works with AST structures represented by {@link ASTNode}. It supports
 * actions like replacing, deleting, and inserting nodes. Changes are logged and
 * applied in batches to keep things consistent and reduce processing time.
 *
 * <h2>How It Works</h2>
 * Changes are stored as "log entries", which are special objects created from the
 * {@link LogEntry} class. Each type of change (like replacing or deleting a node)
 * has its own subclass of {@code LogEntry} with specific logic for that change. These log
 * entries are saved in a list and only applied later when needed.
 *
 * <h2>Main Features</h2>
 * - Keeps track of all changes made to the AST.
 * - Delays and batches changes for efficient execution.
 * - Handles common AST tasks like replacing, inserting, or deleting nodes.
 * - Ensures the AST stays correct and consistent after updates.
 *
 * <h2>Thread Safety</h2>
 * This class is not thread-safe. It should only be used in a single-threaded environment,
 * like under locks or in the IntelliJ platform's PSI handling thread.
 */
@ApiStatus.Internal
public class DiffLog implements DiffTreeChangeBuilder<ASTNode,ASTNode> {
  private static final Logger LOG = Logger.getInstance(DiffLog.class);

  public DiffLog() { }

  private final List<LogEntry> myEntries = new ArrayList<>();

  private @Nullable CompositeElement myLengthContainer;
  private int myLengthShift;
  private boolean myVerifyLengths;

  /**
   * Declares that each entry changes only the subtree of {@code container}, and that the entries change its text length by {@code lengthShift}.
   * Then {@link #performActualPsiChange} sets the text length of {@code container} and of each of its ancestors to the old length plus {@code lengthShift}.
   * Without this, the next read of the length walks all children of each changed node.
   * With {@code verify}, it compares each length with the sum of the lengths of the children, and it logs an error on a difference.
   */
  void keepLengthsAbove(@NotNull CompositeElement container, int lengthShift, boolean verify) {
    myLengthContainer = container;
    myLengthShift = lengthShift;
    myVerifyLengths = verify;
  }

  public @NotNull TreeChangeEventImpl performActualPsiChange(@NotNull PsiFile file) {
    TreeAspect modelAspect = PomManager.getModel(file.getProject()).getModelAspect(TreeAspect.class);
    TreeChangeEventImpl event = new TreeChangeEventImpl(modelAspect, file.getNode());
    List<CompositeElement> ancestors = myLengthContainer == null ? Collections.emptyList() : ancestorsOf(myLengthContainer);
    int[] oldLengths = new int[ancestors.size()];
    for (int i = 0; i < oldLengths.length; i++) {
      oldLengths[i] = ancestors.get(i).getTextLength();
    }
    for (LogEntry entry : myEntries) {
      entry.doActualPsiChange(file, event);
    }
    file.subtreeChanged();
    for (int i = 0; i < oldLengths.length; i++) {
      ancestors.get(i).setCachedLength(oldLengths[i] + myLengthShift);
    }
    if (myVerifyLengths) {
      verifyLengths(ancestors);
    }
    return event;
  }

  /** The node {@code container} and its ancestors up to the file node, from the inside out. */
  private static @NotNull List<CompositeElement> ancestorsOf(@NotNull CompositeElement container) {
    List<CompositeElement> ancestors = new ArrayList<>();
    for (CompositeElement node = container; node != null; node = node.getTreeParent()) {
      ancestors.add(node);
    }
    return ancestors;
  }

  /** Compares the set length of each node of {@code ancestors} with the sum of the lengths of its children. A difference clears all set lengths. */
  private static void verifyLengths(@NotNull List<CompositeElement> ancestors) {
    for (CompositeElement node : ancestors) {
      int sum = 0;
      for (TreeElement child = node.getFirstChildNode(); child != null; child = child.getTreeNext()) {
        sum += child.getTextLength();
      }
      if (sum != node.getTextLength()) {
        LOG.error("Wrong kept length of " + node + ": " + node.getTextLength() + ", the children give " + sum);
        for (CompositeElement each : ancestors) {
          each.setCachedLength(-1);
        }
        return;
      }
    }
  }

  @Override
  public void nodeReplaced(@NotNull ASTNode oldNode, @NotNull ASTNode newNode) {
    if (oldNode instanceof FileASTNode && newNode instanceof FileASTNode) {
      appendReplaceFileElement((FileASTNode)oldNode, (FileASTNode)newNode);
    }
    else {
      myEntries.add(new ReplaceEntry(oldNode, newNode));
    }
  }

  void appendReplaceElementWithEvents(@NotNull CompositeElement oldRoot, @NotNull CompositeElement newRoot) {
    myEntries.add(new ReplaceElementWithEvents(oldRoot, newRoot));
  }

  void appendReplaceFileElement(@NotNull FileASTNode oldNode, @NotNull FileASTNode newNode) {
    myEntries.add(new ReplaceFileElement(oldNode, newNode));
  }

  @Override
  public void nodeDeleted(@NotNull ASTNode oldParent, @NotNull ASTNode oldNode) {
    myEntries.add(new DeleteEntry(oldParent, oldNode));
  }

  @Override
  public void nodeInserted(@NotNull ASTNode oldParent, @NotNull ASTNode newNode, int pos) {
    myEntries.add(new InsertEntry(oldParent, newNode, pos, null));
  }

  /**
   * Logs an insert of {@code newNode} into {@code oldParent} right after {@code anchor}.
   * A {@code null} anchor inserts {@code newNode} as the first child.
   * The anchor must be a child of {@code oldParent} when the entry applies, for example a node of an earlier insert.
   * Unlike {@link #nodeInserted}, the entry does not walk the children before the position.
   */
  public void nodeInsertedAfter(@NotNull ASTNode oldParent, @NotNull ASTNode newNode, @Nullable ASTNode anchor) {
    myEntries.add(new InsertEntry(oldParent, newNode, -1, anchor));
  }

  /**
   * Logs an insert of {@code newNode} into {@code oldParent} after the child that is {@code pos} children after {@code anchor}.
   * So {@code pos} 0 inserts right after {@code anchor}. A {@code null} anchor counts from the first child, as {@link #nodeInserted} does.
   * The entry walks {@code pos} children only, not the children before {@code anchor}.
   */
  public void nodeInsertedAt(@NotNull ASTNode oldParent, @NotNull ASTNode newNode, @Nullable ASTNode anchor, int pos) {
    myEntries.add(new InsertEntry(oldParent, newNode, pos, anchor));
  }

  private static final class ReplaceEntry extends LogEntry {
    private final ASTNode myOldChild;
    private final ASTNode myNewChild;

    private ReplaceEntry(@NotNull ASTNode oldNode, @NotNull ASTNode newNode) {
      myOldChild = oldNode;
      myNewChild = newNode;
      ensureOldParent();
    }

    @Override
    void doActualPsiChange(@NotNull PsiFile psiFile, @NotNull TreeChangeEventImpl changeEvent) {
      ASTNode parent = ensureOldParent();

      PsiElement psiParent = parent.getPsi();
      PsiElement psiOldChild = psiFile.isPhysical() ? myOldChild.getPsi() : null;
      if (psiParent != null && psiOldChild != null) {
        PsiTreeChangeEventImpl event = new PsiTreeChangeEventImpl(psiFile.getManager());
        event.setParent(psiParent);
        event.setFile(psiFile);
        event.setOldChild(psiOldChild);
        PsiElement psiNewChild = getPsi(myNewChild, psiFile);
        event.setNewChild(psiNewChild);
        if (!InternalPsiVersioning.isInForkedTimeline()) {
          ((PsiManagerEx)psiFile.getManager()).beforeChildReplacement(event);
        }
      }

      if (!(myOldChild instanceof FileElement) || !(myNewChild instanceof FileElement)) {
        changeEvent.addElementaryChange(myOldChild.getTreeParent());
      }
      ((ReparseableASTNode) myOldChild).applyReplaceOnReparse(myNewChild);

      DebugUtil.checkTreeStructure(parent);
    }

    private @NotNull ASTNode ensureOldParent() {
      ASTNode parent = myOldChild.getTreeParent();
      if (parent == null) {
        throw PsiInvalidElementAccessException.createByNode(myOldChild, "new:" + myNewChild);
      }
      return parent;
    }
  }

  private static final class DeleteEntry extends LogEntry {
    private final @NotNull ASTNode myOldParent;
    private final @NotNull ASTNode myOldNode;

    private DeleteEntry(@NotNull ASTNode oldParent, @NotNull ASTNode oldNode) {
      if (oldParent instanceof TreeElement && oldNode instanceof TreeElement && ((TreeElement)oldParent).isVersioned() != ((TreeElement)oldNode).isVersioned()) {
        throw new IllegalStateException("Operation between incompatible elements");
      }
      myOldParent = oldParent;
      myOldNode = oldNode;
    }

    @Override
    void doActualPsiChange(@NotNull PsiFile psiFile, @NotNull TreeChangeEventImpl changeEvent) {
      PsiElement psiParent = myOldParent.getPsi();
      PsiElement psiChild = psiFile.isPhysical() ? myOldNode.getPsi() : null;

      if (psiParent != null && psiChild != null) {
        PsiTreeChangeEventImpl event = new PsiTreeChangeEventImpl(psiFile.getManager());
        event.setParent(psiParent);
        event.setChild(psiChild);
        event.setFile(psiFile);
        if (!InternalPsiVersioning.isInForkedTimeline()) {
          ((PsiManagerEx)psiFile.getManager()).beforeChildRemoval(event);
        }
      }

      changeEvent.addElementaryChange(myOldParent);
      ((ReparseableASTNode) myOldParent).applyDeleteOnReparse(myOldNode);

      DebugUtil.checkTreeStructure(myOldParent);
    }
  }

  private static final class InsertEntry extends LogEntry {
    private final @NotNull ASTNode myOldParent;
    private final @NotNull ASTNode myNewNode;
    /** The number of children after {@link #myAnchor} before the new node, or -1 when the new node goes right after {@link #myAnchor}. */
    private final int myPos;
    private final @Nullable ASTNode myAnchor;

    private InsertEntry(@NotNull ASTNode oldParent, @NotNull ASTNode newNode, int pos, @Nullable ASTNode anchor) {
      assert pos >= -1 : pos;
      myOldParent = oldParent;
      myNewNode = newNode;
      myPos = pos;
      myAnchor = anchor;
    }

    @Override
    void doActualPsiChange(@NotNull PsiFile psiFile, @NotNull TreeChangeEventImpl changeEvent) {
      ASTNode anchor = myAnchor;
      if (myPos >= 0) {
        ASTNode firstChildNode = myOldParent.getFirstChildNode();
        for (int i = 0; i < myPos; i++) {
          anchor = anchor == null ? firstChildNode : anchor.getTreeNext();
        }
      }

      PsiElement psiParent = myOldParent.getPsi();
      PsiElement psiChild = getPsi(myNewNode, psiFile);
      if (psiParent != null && psiChild != null) {
        PsiTreeChangeEventImpl event = new PsiTreeChangeEventImpl(psiFile.getManager());
        event.setParent(psiParent);
        event.setChild(psiChild);
        event.setFile(psiFile);
        if (!InternalPsiVersioning.isInForkedTimeline()) {
          ((PsiManagerEx)psiFile.getManager()).beforeChildAddition(event);
        }
      }

      changeEvent.addElementaryChange(myOldParent);

      ((ReparseableASTNode) myOldParent).applyInsertOnReparse(myNewNode, anchor);

      DebugUtil.checkTreeStructure(myOldParent);
    }
  }

  private static @Nullable PsiElement getPsi(@NotNull ASTNode node, @NotNull PsiFile file) {
    node.putUserData(TreeUtil.CONTAINING_FILE_KEY_AFTER_REPARSE, ((PsiFileImpl)file).getTreeElement());
    PsiElement psiChild = file.isPhysical() ? node.getPsi() : null;
    node.putUserData(TreeUtil.CONTAINING_FILE_KEY_AFTER_REPARSE, null);
    return psiChild;
  }

  private static final class ReplaceFileElement extends LogEntry {
    private final @NotNull FileASTNode myOldNode;
    private final @NotNull FileASTNode myNewNode;

    private ReplaceFileElement(@NotNull FileASTNode oldNode, @NotNull FileASTNode newNode) {
      myOldNode = oldNode;
      myNewNode = newNode;
    }

    @Override
    void doActualPsiChange(@NotNull PsiFile file, @NotNull TreeChangeEventImpl event) {
      event.addElementaryChange(myOldNode);
      ((ReparseableASTNode) myOldNode).applyReplaceFileOnReparse(file, myNewNode);
    }
  }

  private static final class ReplaceElementWithEvents extends LogEntry {
    private final @NotNull CompositeElement myOldRoot;
    private final @NotNull CompositeElement myNewRoot;

    private ReplaceElementWithEvents(@NotNull CompositeElement oldRoot, @NotNull CompositeElement newRoot) {
      // here we can allow having a different versioning relations -- this is a preparatory phase of document commit which gathers the nodes that need to be replaced
      // later in the write part we will versionize `newRoot` and insert it into `oldRoot`
      myOldRoot = oldRoot;
      myNewRoot = newRoot;
      // parse in background to reduce time spent in EDT and to ensure the newRoot light containing file is still valid
      TreeUtil.ensureParsed(myOldRoot.getFirstChildNode());
      TreeUtil.ensureParsed(myNewRoot.getFirstChildNode());
    }

    @Override
    void doActualPsiChange(@NotNull PsiFile file, @NotNull TreeChangeEventImpl event) {
      myOldRoot.replaceAllChildrenToChildrenOf(myNewRoot);
    }
  }

  public void doActualPsiChange(@NotNull PsiFile file) {
    CodeStyleManager.getInstance(file.getProject()).performActionWithFormatterDisabled((Runnable)() -> {
      FileViewProvider viewProvider = file.getViewProvider();
      try (AccessToken ignored = ((AbstractFileViewProvider)viewProvider).getFilePsiLock().lock()) {
        viewProvider.beforeContentsSynchronized();

        Document document = viewProvider.getDocument();
        PsiDocumentManagerEx documentManager = (PsiDocumentManagerEx)PsiDocumentManager.getInstance(file.getProject());
        PsiToDocumentSynchronizer.DocumentChangeTransaction transaction = documentManager.getSynchronizer().getTransaction(document);

        if (transaction == null) {
          PomModel model = PomManager.getModel(file.getProject());

          model.runTransaction(new PomTransactionBase(file) {
            @Override
            public @NotNull PomModelEvent runInner() {
              return new PomModelEvent(model, performActualPsiChange(file));
            }
          });
        }
        else {
          performActualPsiChange(file);
        }
      }
    });
  }

  private abstract static class LogEntry {
    LogEntry() {
      ProgressIndicatorProvider.checkCanceled();
    }

    abstract void doActualPsiChange(@NotNull PsiFile file, @NotNull TreeChangeEventImpl event);
  }
}
