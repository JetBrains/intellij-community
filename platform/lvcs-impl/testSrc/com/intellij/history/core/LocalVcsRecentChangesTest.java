// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.history.core;

import com.intellij.history.core.tree.Entry;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.history.integration.ui.models.RecentChange;
import com.intellij.history.integration.ui.models.RecentChangeKt;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.history.core.LocalHistoryTestUtil.createInMemoryFacade;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class LocalVcsRecentChangesTest {
  private final ChangeFactory factory = new ChangeFactory();

  LocalHistoryFacade vcs = createInMemoryFacade();
  RootEntry root = new RootEntry();

  @Test
  public void testRecentChanges() {
    vcs.beginChangeSet();
    factory.add(vcs, factory.createFile(root, "f1"));
    vcs.endChangeSet("a");

    vcs.beginChangeSet();
    factory.add(vcs, factory.createFile(root, "f2"));
    vcs.endChangeSet("b");

    List<RecentChange> cc = RecentChangeKt.getRecentChanges(vcs, root);
    assertRecentChanges(cc, "b", "a");

    RecentChange c0 = cc.get(0);
    RecentChange c1 = cc.get(1);

    assertNotNull(findEntryAfter(c0, "f1"));
    assertNotNull(findEntryAfter(c0, "f2"));
    assertNotNull(findEntryBefore(c0, "f1"));
    assertNull(findEntryBefore(c0, "f2"));

    assertNotNull(findEntryAfter(c1, "f1"));
    assertNull(findEntryAfter(c1, "f2"));
    assertNull(findEntryBefore(c1, "f1"));
    assertNull(findEntryBefore(c1, "f2"));
  }

  @Test
  public void testDoesNotIncludeUnnamedChanges() {
    vcs.beginChangeSet();
    factory.add(vcs, factory.createFile(root, "f1"));
    vcs.endChangeSet("a");

    factory.add(vcs, factory.createFile(root, "f2"));

    vcs.beginChangeSet();
    factory.add(vcs, factory.createFile(root, "f3"));
    vcs.endChangeSet("b");

    List<RecentChange> cc = RecentChangeKt.getRecentChanges(vcs, root);
    assertRecentChanges(cc, "b", "a");

    RecentChange c0 = cc.get(0);
    RecentChange c1 = cc.get(1);

    assertNotNull(findEntryAfter(c0, "f1"));
    assertNotNull(findEntryAfter(c0, "f2"));
    assertNotNull(findEntryAfter(c0, "f3"));
    assertNotNull(findEntryBefore(c0, "f1"));
    assertNotNull(findEntryBefore(c0, "f2"));
    assertNull(findEntryBefore(c0, "f3"));

    assertNotNull(findEntryAfter(c1, "f1"));
    assertNull(findEntryAfter(c1, "f2"));
    assertNull(findEntryAfter(c1, "f3"));
    assertNull(findEntryBefore(c1, "f1"));
    assertNull(findEntryBefore(c1, "f2"));
    assertNull(findEntryBefore(c1, "f3"));
  }

  @Test
  public void testDoesNotIncludeLocalFileChanges() {
    vcs.beginChangeSet();
    factory.add(vcs, factory.createFile(root, "f1"));
    vcs.endChangeSet("a");

    vcs.beginChangeSet();
    factory.add(vcs, factory.createFile(root, "f2"));
    factory.add(vcs, factory.changeContent(root, "f1", null));
    vcs.endChangeSet("b");

    vcs.beginChangeSet();
    factory.add(vcs, factory.changeContent(root, "f2", null));
    vcs.endChangeSet("c");

    List<RecentChange> cc = RecentChangeKt.getRecentChanges(vcs, root);
    assertEquals(2, cc.size());
    assertEquals("b", cc.get(0).getChangeName());
    assertEquals("a", cc.get(1).getChangeName());
  }

  @Test
  public void testIncludeChangeSetsWithFileContentChangesOnly() {
    vcs.beginChangeSet();
    factory.add(vcs, factory.createFile(root, "f1"));
    factory.add(vcs, factory.createFile(root, "f2"));
    vcs.endChangeSet("a");

    vcs.beginChangeSet();
    factory.add(vcs, factory.changeContent(root, "f1", null));
    factory.add(vcs, factory.changeContent(root, "f2", null));
    vcs.endChangeSet("b");

    List<RecentChange> cc = RecentChangeKt.getRecentChanges(vcs, root);
    assertEquals(2, cc.size());
    assertEquals("b", cc.get(0).getChangeName());
    assertEquals("a", cc.get(1).getChangeName());
  }

  @Test
  public void testDoesNotIncludeLabels() {
    vcs.beginChangeSet();
    factory.add(vcs, factory.createFile(root, "f"));
    vcs.endChangeSet("change");
    vcs.putUserLabel("label", "project");

    List<RecentChange> cc = RecentChangeKt.getRecentChanges(vcs, root);
    assertEquals(1, cc.size());
    assertEquals("change", cc.get(0).getChangeName());
  }

  @Test
  public void testIncludeOnlyLastValuable20Changes() {
    for (int i = 0; i < 40; i++) {
      vcs.beginChangeSet();
      factory.add(vcs, factory.createFile(root, "f" + i));
      vcs.endChangeSet(String.valueOf(i));

      vcs.beginChangeSet();
      factory.add(vcs, factory.changeContent(root, "f" + i, null));
      vcs.endChangeSet(i + "_");
    }

    List<RecentChange> cc = RecentChangeKt.getRecentChanges(vcs, root);
    assertEquals(20, cc.size());

    for (int i = 0; i < 20; i++) {
      assertEquals(String.valueOf(39 - i), cc.get(i).getChangeName());
    }
  }

  private void assertRecentChanges(List<RecentChange> cc, String... names) {
    assertEquals(names.length, cc.size());
    for (int i = 0; i < names.length; i++) {
      assertEquals(names[i], cc.get(i).getChangeName());
    }
  }

  private Entry findEntryAfter(RecentChange c, String path) {
    return c.getRevisionAfter().findEntry().findEntry(path);
  }

  private Entry findEntryBefore(RecentChange c, String path) {
    return c.getRevisionBefore().findEntry().findEntry(path);
  }
}
