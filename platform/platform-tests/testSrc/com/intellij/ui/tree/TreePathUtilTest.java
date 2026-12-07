// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui.tree;

import com.intellij.util.ui.tree.TreeUtil;
import org.junit.jupiter.api.Test;

import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;

import static com.intellij.ui.tree.TreeTestUtil.node;
import static java.util.Arrays.asList;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.fail;

public class TreePathUtilTest {
  @Test
  public void createTreePath() {
    Object root = new Object();
    TreePath parent = TreePathUtil.createTreePath(null, root);
    assertNotNull(parent);
    assertNull(parent.getParentPath());
    assertSame(root, parent.getLastPathComponent());

    Object node = new Object();
    TreePath path = TreePathUtil.createTreePath(parent, node);
    assertNotNull(path);
    assertNotNull(path.getParentPath());
    assertNotSame(path, parent);
    assertSame(parent, path.getParentPath());
    assertSame(node, path.getLastPathComponent());
  }

  @Test
  public void convertTreePathToStrings() {
    String[] strings = TreePathUtil.convertTreePathToStrings(new TreePath(new Object[]{2, 1, 0}));
    assertNotNull(strings);
    assertEquals(3, strings.length);
    assertEquals("2", strings[0]);
    assertEquals("1", strings[1]);
    assertEquals("0", strings[2]);
  }

  @Test
  public void convertTreePathToArrayWrongConverter() {
    assertNull(TreePathUtil.convertTreePathToArray(new TreePath(new Object[]{2, 1, 0}), component -> null));
  }

  @Test
  public void convertTreePathToArrayWrongPathCount() {
    assertNull(TreePathUtil.convertTreePathToArray(new TreePath() {
    }));
  }

  @Test
  public void convertTreePathToArrayWrongPathComponent() {
    assertNull(TreePathUtil.convertTreePathToArray(new TreePath(new Object[]{2, 1, 0}) {
      @Override
      public Object getLastPathComponent() {
        return null;
      }
    }));
  }

  @Test
  public void convertTreePathToArrayDeep() {
    convertTreePathToArrayDeep(1);
    convertTreePathToArrayDeep(10);
    convertTreePathToArrayDeep(100);
    convertTreePathToArrayDeep(1000);
    convertTreePathToArrayDeep(10000);
    convertTreePathToArrayDeep(100000);
    convertTreePathToArrayDeep(1000000);
  }

  private static void convertTreePathToArrayDeep(int count) {
    TreePath path = null;
    for (int i = 0; i < count; i++) path = TreePathUtil.createTreePath(path, i);
    assertEquals(count, path.getPathCount());
    assertEquals(count - 1, path.getLastPathComponent());
    Object[] array = TreePathUtil.convertTreePathToArray(path);
    assertEquals(count, array.length);
    try {
      assertArrayEquals(array, path.getPath());
    }
    catch (StackOverflowError error) {
      System.out.println("StackOverflow - getPath: " + count);
    }
  }

  @Test
  public void convertCollectionToTreePath() {
    assertTreePath210(TreePathUtil.convertCollectionToTreePath(asList("2", "1", "0")));
  }

  @Test
  public void convertCollectionToTreePathConverter() {
    assertTreePath210(TreePathUtil.convertCollectionToTreePath(asList(2, 1, 0), Object::toString));
  }

  @Test
  public void convertArrayToTreePath() {
    assertTreePath210(TreePathUtil.convertArrayToTreePath("2", "1", "0"));
  }

  @Test
  public void convertArrayToTreePathConverter() {
    assertTreePath210(TreePathUtil.convertArrayToTreePath(new Object[]{2, 1, 0}, Object::toString));
  }

  private static void assertTreePath210(TreePath path) {
    assertNotNull(path);
    assertEquals("0", path.getLastPathComponent());
    assertNotNull(path.getParentPath());
    assertEquals("1", path.getParentPath().getLastPathComponent());
    assertNotNull(path.getParentPath().getParentPath());
    assertEquals("2", path.getParentPath().getParentPath().getLastPathComponent());
    assertNull(path.getParentPath().getParentPath().getParentPath());
  }

  @Test
  public void convertArrayToTreePathEmptyArray() {
    assertNull(TreePathUtil.convertArrayToTreePath());
  }

  @Test
  public void convertArrayToTreePathWrongComponent() {
    assertNull(TreePathUtil.convertArrayToTreePath("2", null, "0"));
  }

  @Test
  public void convertArrayToTreePathWrongConverter() {
    assertNull(TreePathUtil.convertArrayToTreePath(new String[]{"2", "1", "0"}, component -> null));
  }

  @Test
  public void convertArrayToTreePathDeep() {
    convertArrayToTreePathDeep(1);
    convertArrayToTreePathDeep(10);
    convertArrayToTreePathDeep(100);
    convertArrayToTreePathDeep(1000);
    convertArrayToTreePathDeep(10000);
    convertArrayToTreePathDeep(100000);
    convertArrayToTreePathDeep(1000000);
  }

  private static void convertArrayToTreePathDeep(int count) {
    Object[] array = new Object[count];
    for (int i = 0; i < count; i++) array[i] = i;
    TreePath path = TreePathUtil.convertArrayToTreePath(array);
    assertEquals(count, path.getPathCount());
    assertEquals(count - 1, path.getLastPathComponent());
    try {
      assertEquals(path, new TreePath(array));
    }
    catch (StackOverflowError error) {
      System.out.println("StackOverflow - new TreePath: " + count);
    }
  }

  @Test
  public void pathToCustomNodeDeep() {
    pathToCustomNodeDeep(1);
    pathToCustomNodeDeep(10);
    pathToCustomNodeDeep(100);
    pathToCustomNodeDeep(1000);
    pathToCustomNodeDeep(10000);
    pathToCustomNodeDeep(100000);
    pathToCustomNodeDeep(1000000);
  }

  private static void pathToCustomNodeDeep(int count) {
    TreePath path = TreePathUtil.pathToCustomNode(count, value -> value > 1 ? value - 1 : null);
    Object[] array = TreePathUtil.convertTreePathToArray(path);
    assertUserObjectPath(count, array);
  }

  private static void assertUserObjectPath(int count, Object... array) {
    assertEquals(count, array.length);
    int expected = 0;
    for (Object value : array) {
      assertEquals(Integer.valueOf(++expected), value);
    }
  }

  @Test
  public void pathToTreeNodeDeep() {
    pathToTreeNodeDeep(1);
    pathToTreeNodeDeep(10);
    pathToTreeNodeDeep(100);
    pathToTreeNodeDeep(1000);
    pathToTreeNodeDeep(10000);
    pathToTreeNodeDeep(100000);
    pathToTreeNodeDeep(1000000);
  }

  private static void pathToTreeNodeDeep(int count) {
    DefaultMutableTreeNode node = node(count);
    makeDeepTreeFromNode(node, count);
    TreePath path = TreePathUtil.pathToTreeNode(node, TreeUtil::getUserObject);
    Object[] array = TreePathUtil.convertTreePathToArray(path);
    assertUserObjectPath(count, array);
    try {
      assertArrayEquals(array, node.getUserObjectPath());
    }
    catch (StackOverflowError error) {
      System.out.println("StackOverflow - DefaultMutableTreeNode.getUserObjectPath: " + count);
    }
  }

  private static void makeDeepTreeFromNode(TreeNode node, int count) {
    while (1 < count) node = node(--count, node);
  }


  @Test
  public void findAncestorFound() {
    TreePath path = TreePathUtil.convertArrayToTreePath("one", "two", "three", "four", "five");
    assertEquals(
      TreePathUtil.convertArrayToTreePath("one", "two"),
      TreePathUtil.findAncestor(path, ancestor -> ancestor.getPathCount() == 2));
  }

  @Test
  public void findAncestorNotFound() {
    TreePath path = TreePathUtil.convertArrayToTreePath("one", "two", "three", "four", "five");
    assertNull(TreePathUtil.findAncestor(path, ancestor -> ancestor.getPathCount() == 10));
  }

  @Test
  public void findAncestorNull() {
    assertNull(TreePathUtil.findAncestor(null, ancestor -> {
      fail();
      return true;
    }));
  }

  @Test
  public void findAncestorSame() {
    TreePath path = TreePathUtil.convertArrayToTreePath("one", "two", "three", "four", "five");
    assertSame(path, TreePathUtil.findAncestor(path, ancestor -> ancestor.getPathCount() == 5));
  }


  @Test
  public void findCommonAncestor() {
    TreePath path = TreePathUtil.convertArrayToTreePath("root", "parent");
    assertEquals(path, TreePathUtil.findCommonAncestor(
      TreePathUtil.convertArrayToTreePath("root", "parent", "one", "child", "one"),
      TreePathUtil.convertArrayToTreePath("root", "parent", "one", "child", "two"),
      TreePathUtil.convertArrayToTreePath("root", "parent", "two", "child", "one"),
      TreePathUtil.convertArrayToTreePath("root", "parent", "two", "child", "two")));
  }

  @Test
  public void findCommonAncestorWithParent() {
    TreePath path = TreePathUtil.convertArrayToTreePath("root", "parent", "child");
    assertEquals(path, TreePathUtil.findCommonAncestor(
      TreePathUtil.convertArrayToTreePath("root", "parent", "child", "one"),
      TreePathUtil.convertArrayToTreePath("root", "parent", "child", "two"),
      path));
  }

  @Test
  public void findCommonAncestorSingle() {
    TreePath path = TreePathUtil.convertArrayToTreePath("root", "parent", "child");
    assertEquals(path, TreePathUtil.findCommonAncestor(path));
  }

  @Test
  public void findCommonAncestorEmpty() {
    assertNull(TreePathUtil.findCommonAncestor());
    assertNull(TreePathUtil.findCommonAncestor((TreePath)null));
  }

  @Test
  public void findCommonAncestorWrong() {
    assertNull(TreePathUtil.findCommonAncestor(
      TreePathUtil.convertArrayToTreePath("one", "root"),
      TreePathUtil.convertArrayToTreePath("two", "root")));
  }
}
