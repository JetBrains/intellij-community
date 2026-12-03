// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs.changes.committed;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.Convertor;
import com.intellij.util.treeWithCheckedNodes.SelectionManager;
import com.intellij.util.treeWithCheckedNodes.TreeNodeState;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.tree.DefaultMutableTreeNode;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class SelectionManagerTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private FileStructure myFs;
  private SelectionManager myCm;

  @BeforeEach
  void setUp() throws IOException {
    myFs = WriteAction.computeAndWait(() -> new FileStructure(projectFixture.get()));
    myCm = new SelectionManager(2, 10, MyConvertor.getInstance());
  }

  @Test
  public void testSimple() {
    assertClear();
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    afterMiddle1();
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    assertClear();
  }

  @Test
  public void testSimpleRemove() {
    assertClear();
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    afterMiddle1();
    myCm.removeSelection(myFs.myMiddle1);
    assertClear();
  }

  @Test
  public void testCannotChangeChild() {
    assertClear();
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    afterMiddle1();
    myCm.toggleSelection(myFs.getNode(myFs.myInner11));
    afterMiddle1();
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    assertClear();

    // and still can change child now
    myCm.toggleSelection(myFs.getNode(myFs.myInner11));
    afterInner11();
    // back to clear
    myCm.toggleSelection(myFs.getNode(myFs.myInner11));
    assertClear();
  }

  private void assertClear() {
    assertNodeState(myFs.myParent, TreeNodeState.CLEAR, true);
  }

  private void afterMiddle1() {
    assertNodeState(myFs.myParent, TreeNodeState.HAVE_SELECTED_BELOW, false);
    assertNodeState(myFs.myMiddle2, TreeNodeState.CLEAR, true);
    assertNodeState(myFs.myMiddle1, TreeNodeState.SELECTED, false);
    assertNodeState(myFs.myInner11, TreeNodeState.HAVE_SELECTED_ABOVE, true);
    assertNodeState(myFs.myInner12, TreeNodeState.HAVE_SELECTED_ABOVE, true);
  }

  private void afterInner11() {
    assertNodeState(myFs.myParent, TreeNodeState.HAVE_SELECTED_BELOW, false);
    assertNodeState(myFs.myMiddle2, TreeNodeState.CLEAR, true);
    assertNodeState(myFs.myMiddle1, TreeNodeState.HAVE_SELECTED_BELOW, false);
    assertNodeState(myFs.myInner12, TreeNodeState.CLEAR, true);

    assertNodeState(myFs.myInner11, TreeNodeState.SELECTED, false);
    assertNodeState(myFs.myLeaf1, TreeNodeState.HAVE_SELECTED_ABOVE, false);
    assertNodeState(myFs.myLeaf2, TreeNodeState.HAVE_SELECTED_ABOVE, false);
  }

  @Test
  public void testLimit() {
    assertClear();

    myCm.toggleSelection(myFs.getNode(myFs.myInner11));
    myCm.toggleSelection(myFs.getNode(myFs.myInner12));

    Runnable afterTwoMiddle = () -> {
      assertNodeState(myFs.myParent, TreeNodeState.HAVE_SELECTED_BELOW, false);
      assertNodeState(myFs.myMiddle2, TreeNodeState.CLEAR, true);
      assertNodeState(myFs.myMiddle1, TreeNodeState.HAVE_SELECTED_BELOW, false);

      assertNodeState(myFs.myInner12, TreeNodeState.SELECTED, true);

      assertNodeState(myFs.myInner11, TreeNodeState.SELECTED, false);
      assertNodeState(myFs.myLeaf1, TreeNodeState.HAVE_SELECTED_ABOVE, false);
      assertNodeState(myFs.myLeaf2, TreeNodeState.HAVE_SELECTED_ABOVE, false);
    };
    afterTwoMiddle.run();

    // try third
    myCm.toggleSelection(myFs.getNode(myFs.myInner21));
    // get same
    afterTwoMiddle.run();

    // take parent
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    afterMiddle1();
    // clear
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    assertClear();
  }

  @Test
  public void testCanExpand() {
    assertClear();
    myCm.toggleSelection(myFs.getNode(myFs.myInner11));
    afterInner11();
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    afterMiddle1();
    myCm.toggleSelection(myFs.getNode(myFs.myMiddle1));
    assertClear();
  }

  @Test
  public void testTwoTrees() {
    final Map<VirtualFile, DefaultMutableTreeNode> middle1map = FileStructure.createNodeMap(myFs.myMiddle1);
    assertClear();
    myCm.toggleSelection(middle1map.get(myFs.myInner11));
    afterInner11(); // though selected in smaller subtree
    myCm.toggleSelection(middle1map.get(myFs.myInner11));
    assertClear();

    myCm.toggleSelection(middle1map.get(myFs.myInner11));
    afterInner11(); // though selected in smaller subtree
    myCm.toggleSelection(middle1map.get(myFs.myMiddle1));
    afterMiddle1(); // though selected in smaller subtree
  }


  private void assertNodeState(@NotNull final VirtualFile vf, final TreeNodeState state, final boolean recursively) {
    assertNotNull(myFs.getNode(vf));
    assertEquals(state, myCm.getState(myFs.getNode(vf)));
    // not deep, ok recursion
    if (recursively) {
      for (VirtualFile child : vf.getChildren()) {
        assertNodeState(child, state, true);
      }
    }
  }

  private static final class FileStructure {
    private final VirtualFile myParent;
    private final VirtualFile myMiddle1;
    private final VirtualFile myMiddle2;
    private final VirtualFile myInner11;
    private final VirtualFile myInner12;
    private final VirtualFile myInner21;
    private final VirtualFile myLeaf1;
    private final VirtualFile myLeaf2;

    private final Map<VirtualFile, DefaultMutableTreeNode> myMap;

    private FileStructure(Project project) throws IOException {
      final VirtualFile baseDir = PlatformTestUtil.getOrCreateProjectBaseDir(project);

      myParent = baseDir.createChildDirectory(this, "parent");
      myMiddle1 = myParent.createChildDirectory(this, "middle1");
      myMiddle2 = myParent.createChildDirectory(this, "middle2");

      myInner11 = myMiddle1.createChildDirectory(this, "inner11");
      myInner12 = myMiddle1.createChildDirectory(this, "inner12");
      myInner21 = myMiddle2.createChildDirectory(this, "inner21");

      myLeaf1 = myInner11.createChildDirectory(this, "leaf1");
      myLeaf2 = myInner11.createChildDirectory(this, "leaf2");

      myMap = createNodeMap(myParent);
    }

    public DefaultMutableTreeNode getNode(final VirtualFile vf) {
      return myMap.get(vf);
    }

    static Map<VirtualFile, DefaultMutableTreeNode> createNodeMap(final VirtualFile parentFile) {
      Map<VirtualFile, DefaultMutableTreeNode> result = new HashMap<>();
      final LinkedList<VirtualFile> queue = new LinkedList<>();
      queue.add(parentFile);
      // for fictive node
      DefaultMutableTreeNode parentNode = new DefaultMutableTreeNode(null);
      while (! queue.isEmpty()) {
        final VirtualFile file = queue.removeFirst();
        final DefaultMutableTreeNode node = new DefaultMutableTreeNode(file);
        result.put(file, node);

        final DefaultMutableTreeNode parent = result.get(file.getParent());
        parentChild(parent == null ? parentNode : parent, node);

        queue.addAll(Arrays.asList(file.getChildren()));
      }
      return result;
    }

    private static void parentChild(final DefaultMutableTreeNode parent, final DefaultMutableTreeNode child) {
      parent.add(child);
      child.setParent(parent);
    }
  }

  private static class MyConvertor implements Convertor<DefaultMutableTreeNode, VirtualFile> {
    private final static MyConvertor ourInstance = new MyConvertor();

    public static MyConvertor getInstance() {
      return ourInstance;
    }

    @Override
    public VirtualFile convert(DefaultMutableTreeNode o) {
      final Object userObject = o.getUserObject();
      return userObject instanceof VirtualFile ? (VirtualFile) userObject : null;
    }
  }
}
