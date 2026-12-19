// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.util.Ref;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * An {@link ASTStructure} that shows only the children {@code first..last} of its root.
 * The text of the root is the text of these children.
 * A null {@code first} means an empty range at the start of the root.
 * The other nodes are as in {@link ASTStructure}.
 * The range reparse of {@link com.intellij.psi.tree.IReparseableChildrenElementType} compares two of these structures.
 */
@ApiStatus.Internal
public class ASTChildRangeStructure extends ASTStructure {
  private final ASTNode myRoot;
  private final @Nullable ASTNode myFirst;
  private final @Nullable ASTNode myLast;

  public ASTChildRangeStructure(@NotNull ASTNode root, @Nullable ASTNode first, @Nullable ASTNode last) {
    super(root);
    assert (first == null) == (last == null) : first + ".." + last;
    myRoot = root;
    myFirst = first;
    myLast = last;
  }

  @Override
  public int getChildren(@NotNull ASTNode astNode, @NotNull Ref<ASTNode[]> into) {
    if (astNode != myRoot) {
      return super.getChildren(astNode, into);
    }
    if (myFirst == null) {
      return 0;
    }
    ASTNode[] store = into.get();
    if (store == null) {
      store = new ASTNode[10];
      into.set(store);
    }
    int count = 0;
    ASTNode child = myFirst;
    while (true) {
      if (count >= store.length) {
        store = Arrays.copyOf(store, count * 3 / 2);
        into.set(store);
      }
      store[count++] = child;
      if (child == myLast) {
        return count;
      }
      child = child.getTreeNext();
      if (child == null) {
        throw new IllegalStateException("The last child of the range is not after the first child: " + myLast);
      }
    }
  }

  @Override
  public @NotNull CharSequence toString(@NotNull ASTNode node) {
    if (node != myRoot) {
      return super.toString(node);
    }
    int rootStart = node.getStartOffset();
    return node.getChars().subSequence(getStartOffset(node) - rootStart, getEndOffset(node) - rootStart);
  }

  @Override
  public int getStartOffset(@NotNull ASTNode node) {
    return super.getStartOffset(node == myRoot && myFirst != null ? myFirst : node);
  }

  @Override
  public int getEndOffset(@NotNull ASTNode node) {
    if (node != myRoot) {
      return super.getEndOffset(node);
    }
    return myLast == null ? super.getStartOffset(node) : super.getEndOffset(myLast);
  }

  @Override
  public int getTextLength(@NotNull ASTNode node) {
    return node == myRoot ? getEndOffset(node) - getStartOffset(node) : super.getTextLength(node);
  }
}
