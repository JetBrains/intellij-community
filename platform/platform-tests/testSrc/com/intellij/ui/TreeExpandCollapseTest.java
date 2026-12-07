// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui;

import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.EdtTestUtilKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.ui.tree.TreeTestUtil;
import com.intellij.util.ui.tree.TreeUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeModel;
import javax.swing.tree.TreePath;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class TreeExpandCollapseTest {
  private final DefaultMutableTreeNode myRoot = new DefaultMutableTreeNode();
  private final DefaultTreeModel myTreeModel = new DefaultTreeModel(myRoot);
  private JTree myTree;
  private final DefaultMutableTreeNode myChildA = new DefaultMutableTreeNode();
  private final DefaultMutableTreeNode myChild2 = new DefaultMutableTreeNode();
  private TreePath myChildAPath;
  private TreePath myChild2Path;
  private final DefaultMutableTreeNode myChildB = new DefaultMutableTreeNode();
  private TreePath myChildBPath;

  private static @NotNull JTree createTree(@NotNull TreeModel model) {
    @SuppressWarnings("UndesirableClassUsage")
    JTree tree = new JTree(model);
    TreeTestUtil.assertTreeUI(tree);
    tree.setRootVisible(true);
    return tree;
  }

  @BeforeEach
  public void setUp() {
    EdtTestUtil.runInEdtAndWait(() -> {
      myTree = createTree(myTreeModel);
      myTreeModel.insertNodeInto(myChildA, myRoot, 0);
      myTreeModel.insertNodeInto(myChildB, myRoot, 1);
      myTreeModel.insertNodeInto(myChild2, myChildA, 0);
      myTreeModel.insertNodeInto(new DefaultMutableTreeNode(), myChild2, 0);
      myTreeModel.insertNodeInto(new DefaultMutableTreeNode(), myChildB, 0);
    });
    myChildAPath = TreeUtil.getPathFromRoot(myChildA);
    myChild2Path = TreeUtil.getPathFromRoot(myChild2);
    myChildBPath = TreeUtil.getPathFromRoot(myChildB);
  }

  @Test
  public void testCollapse() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      myTree.expandPath(myChildAPath);
      myTree.expandPath(myChild2Path);
      checkExpanded(myChild2Path);
      myTree.setSelectionPath(myChild2Path);
      TreeExpandCollapse.collapse(myTree);
      checkCollapsed(myChild2Path);
      checkExpanded(myChildAPath);
      return null;
    });
  }

  @Test
  public void testCollapseWithoutSelection() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      myTree.clearSelection();
      TreeExpandCollapse.collapse(myTree);
      return null;
    });
  }

  @Test
  public void testExpandWithoutSelection() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      myTree.clearSelection();
      TreeExpandCollapse.expand(myTree);
      return null;
    });
  }

  @Test
  public void testExpand() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      TreePath rootPath = collapseRoot();
      myTree.setSelectionPath(rootPath);
      TreeExpandCollapse.expand(myTree);
      checkExpanded(rootPath);
      checkCollapsed(myChildAPath);
      return null;
    });
  }

  @Test
  public void testTotalFiniteExpand() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      TreePath rootPath = collapseRoot();
      myTree.setSelectionPath(rootPath);
      TreeExpandCollapse.expandAll(myTree);
      checkExpanded(rootPath);
      checkExpanded(myChildAPath);
      checkExpanded(myChild2Path);
      return null;
    });
  }

  @Test
  public void testInfiniteExpand() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      InfiniteTreeModel model = new InfiniteTreeModel();
      myTree = createTree(model);
      TreePath rootPath = new TreePath(model.getRoot());
      myTree.setSelectionPath(rootPath);
      myTree.collapsePath(rootPath);
      TreeExpandCollapse.expandAll(myTree);
      checkExpanded(rootPath);
      TreeExpandCollapse.expandAll(myTree);
      return null;
    });
  }

  @Test
  public void testSubsequentExpand() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      InfiniteTreeModel model = new InfiniteTreeModel();
      myTree = createTree(model);
      TreeExpandCollapse.expandAll(myTree);
      TreePath path = new TreePath(model.getRoot());
      while (myTree.isExpanded(path)) {
        path = path.pathByAddingChild(model.getChild(path.getLastPathComponent(), 0));
      }
      checkCollapsed(path);
      TreeExpandCollapse.expandAll(myTree);
      checkExpanded(path);
      return null;
    });
  }

  @Test
  public void testTotalExpandWithoutSelection() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      collapseRoot();
      myTree.clearSelection();
      TreeExpandCollapse.expand(myTree);
      checkCollapsed(new TreePath(myRoot));
      checkCollapsed(myChildAPath);
      checkCollapsed(myChildBPath);
      return null;
    });
  }

  @Test
  public void testTotalExpandWithSelection() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      myTree.expandPath(new TreePath(myRoot));
      myTree.collapsePath(myChildAPath);
      myTree.collapsePath(myChildBPath);
      myTree.setSelectionPath(myChildAPath);
      TreeExpandCollapse.expandAll(myTree);
      checkExpanded(myChildAPath);
      checkCollapsed(myChildBPath);
      return null;
    });
  }

  @Test
  public void testExpandAllWithManyLeafs() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      collapseRoot();
      addChildren(500, myChild2);
      addChildren(500, myChildA);
      addChildren(500, myChildB);
      myTree.setSelectionPath(new TreePath(myRoot));
      TreeExpandCollapse.expandAll(myTree);
      checkExpanded(new TreePath(myRoot));
      checkExpanded(myChildAPath);
      checkExpanded(myChildBPath);
      checkExpanded(myChild2Path);
      return null;
    });
  }

  @Test
  public void testExpandManyNotLeafs() {
    EdtTestUtilKt.runInEdtAndWait(() -> {
      collapseRoot();
      TreePath[] treePaths = new TreePath[20];
      for (int i = 0; i < treePaths.length; i++) {
        DefaultMutableTreeNode child = new DefaultMutableTreeNode();
        myTreeModel.insertNodeInto(child, myChild2, 0);
        addChildren(20, child);
        treePaths[i] = myChild2Path.pathByAddingChild(child);
      }
      TreeExpandCollapse.expandAll(myTree);
      for (TreePath treePath : treePaths) {
        checkExpanded(treePath);
      }
      return null;
    });
  }

  private void addChildren(int childCount, DefaultMutableTreeNode node) {
    for (int i = 0; i < childCount; i++) {
      myTreeModel.insertNodeInto(new DefaultMutableTreeNode(), node, 0);
    }
  }

  private TreePath collapseRoot() {
    TreePath rootPath = new TreePath(myRoot);
    myTree.collapsePath(rootPath);
    myTree.setSelectionPath(rootPath);
    checkCollapsed(rootPath);
    return rootPath;
  }

  private void checkCollapsed(TreePath path) {
    assertFalse(myTree.isExpanded(path));
  }

  private void checkExpanded(TreePath path) {
    assertTrue(myTree.isExpanded(path));
  }

  static class InfiniteTreeModel extends BasicTreeModel {
    @Override
    public Object getRoot() {return new Integer(1); }

    @Override
    public Object getChild(Object parent, int index) {
      return new Integer(intValueOf(parent) + index + 1);
    }

    private int intValueOf(Object parent) {
      Integer i = (Integer) parent;
      int intValue = i.intValue();
      return intValue;
    }

    @Override
    public int getChildCount(Object parent) {return Math.min(3, intValueOf(parent)); }

    @Override
    public int getIndexOfChild(Object parent, Object child) {return intValueOf(child) - intValueOf(parent) - 1; }
  }
}
