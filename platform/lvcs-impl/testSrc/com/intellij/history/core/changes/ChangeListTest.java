/*
 * Copyright 2000-2009 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.intellij.history.core.changes;

import com.intellij.history.core.ChangeFactory;
import com.intellij.history.core.LocalHistoryFacade;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.history.core.LocalHistoryTestUtil.array;
import static com.intellij.history.core.LocalHistoryTestUtil.assertElementsEqual;
import static com.intellij.history.core.LocalHistoryTestUtil.createInMemoryFacade;
import static com.intellij.history.core.LocalHistoryTestUtil.setCurrentTimestamp;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ChangeListTest {
  private final ChangeFactory factory = new ChangeFactory();
  private final LocalHistoryFacade facade = createInMemoryFacade();
  private final RootEntry r = new RootEntry();

  @Test
  public void testRevertionUpToInclusively() {
    factory.addChangeSet(facade, "1", factory.createFile(r, "file1"));
    factory.addChangeSet(facade, "2", factory.createFile(r, "file2"));

    RootEntry copy = r.copy();
    facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(0).getId(), "", true, true);
    assertTrue(copy.hasEntry("file1"));
    assertFalse(copy.hasEntry("file2"));

    copy = r.copy();
    facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(1).getId(), "", true, true);
    assertFalse(copy.hasEntry("file1"));
    assertFalse(copy.hasEntry("file2"));
  }

  @Test
  public void testRevertionUpToExclusively() {
    factory.addChangeSet(facade, "1", factory.createFile(r, "file1"));
    factory.addChangeSet(facade, "2", factory.createFile(r, "file2"));

    RootEntry copy = r.copy();
    facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(0).getId(), "", false, true);
    assertTrue(copy.hasEntry("file1"));
    assertTrue(copy.hasEntry("file2"));

    copy = r.copy();
    facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(1).getId(), "", false, true);
    assertTrue(copy.hasEntry("file1"));
    assertFalse(copy.hasEntry("file2"));
  }

  @Test
  public void testRevertionUpToWithTrackingPath() {
    factory.add(facade, factory.createFile(r, "file1"));
    factory.add(facade, factory.createFile(r, "file2"));
    factory.add(facade, factory.rename(r, "file2", "file3"));

    RootEntry copy = r.copy();
    assertEquals("file3", facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(0).getId(),
                                                     "file3", false, true));
    assertTrue(copy.hasEntry("file1"));
    assertFalse(copy.hasEntry("file2"));
    assertTrue(copy.hasEntry("file3"));

    copy = r.copy();
    assertEquals("file2", facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(1).getId(),
                                                     "file3", false, true));
    assertTrue(copy.hasEntry("file1"));
    assertTrue(copy.hasEntry("file2"));
    assertFalse(copy.hasEntry("file3"));

    copy = r.copy();
    assertEquals("file2", facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(1).getId(),
                                                     "file3", true, true));
    assertTrue(copy.hasEntry("file1"));
    assertFalse(copy.hasEntry("file2"));
    assertFalse(copy.hasEntry("file3"));
  }

  @Test
  public void testRevertionUpToWithTrackingPathWithDeletionAndMovements() {
    factory.add(facade, factory.createDirectory(r, "root"));
    factory.add(facade, factory.createDirectory(r, "root/dir1"));
    factory.add(facade, factory.rename(r, "root/dir1", "dir2"));
    factory.add(facade, factory.delete(r, "root/dir2"));
    factory.add(facade, factory.createDirectory(r, "root/dir2"));
    factory.add(facade, factory.rename(r, "root", "root2"));

    RootEntry copy = r.copy();
    assertEquals("root/dir2", facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(3).getId(),
                                                         "root2/dir2", false, true));
    assertTrue(copy.hasEntry("root/dir2"));
    assertFalse(copy.hasEntry("root/dir1"));
    assertFalse(copy.hasEntry("root1"));

    copy = r.copy();
    assertEquals("root/dir1", facade.revertUpToChangeSet(copy, facade.getChangeListInTests().getChangesInTests().get(3).getId(),
                                                         "root2/dir2", true, true));
    assertTrue(copy.hasEntry("root/dir1"));
    assertFalse(copy.hasEntry("root/dir2"));
    assertFalse(copy.hasEntry("root1"));
  }

  @Test
  public void testChangeSet() {
    facade.beginChangeSet();
    StructuralChange c1 = factory.add(facade, factory.createFile(r, "f1"));
    StructuralChange c2 = factory.add(facade, factory.createFile(r, "f2"));
    facade.endChangeSet("changeSet");

    List<ChangeSet> cc = facade.getChangeListInTests().getChangesInTests();
    assertEquals(1, cc.size());
    assertEquals("changeSet", cc.get(0).getName());
    assertEquals(ChangeSet.class, cc.get(0).getClass());
    assertElementsEqual(array(c1, c2), cc.get(0).getChanges());
  }

  @Test
  public void testForcesBegin() {
    facade.beginChangeSet();
    factory.add(facade, factory.createFile(r, "f1"));
    facade.beginChangeSet();
    factory.add(facade, factory.createFile(r, "f2"));
    facade.forceBeginChangeSet();
    factory.add(facade, factory.createFile(r, "f3"));
    facade.endChangeSet("a");
    factory.add(facade, factory.createFile(r, "f4"));
    facade.endChangeSet("b");
    factory.add(facade, factory.createFile(r, "f5"));
    facade.endChangeSet("c");

    List<ChangeSet> cc = facade.getChangeListInTests().getChangesInTests();
    assertEquals(2, cc.size());
    assertEquals("c", cc.get(0).getName());
    assertEquals(3, cc.get(0).getChanges().size());
    assertEquals(null, cc.get(1).getName());
    assertEquals(2, cc.get(1).getChanges().size());
  }

  @Test
  public void testChangeSetTimestamp() {
    setCurrentTimestamp(123);
    facade.beginChangeSet();
    factory.add(facade, factory.createFile(r, "f"));
    setCurrentTimestamp(456);
    facade.endChangeSet(null);

    assertEquals(123, facade.getChangeListInTests().getChangesInTests().get(0).getTimestamp());
  }

  @Test
  public void testSkippingEmptyChangeSets() {
    facade.beginChangeSet();
    facade.endChangeSet(null);
    assertTrue(facade.getChangeListInTests().getChangesInTests().isEmpty());
  }

  @Test
  public void testSkippingInnerChangeSets() {

    facade.beginChangeSet();
    Change c1 = factory.add(facade, factory.createFile(r, "f1"));
    facade.beginChangeSet();
    Change c2 = factory.add(facade, factory.createFile(r, "f2"));
    facade.endChangeSet("inner");
    facade.endChangeSet("outer");

    List<ChangeSet> cc = facade.getChangeListInTests().getChangesInTests();
    assertEquals(1, cc.size());
    assertEquals("outer", cc.get(0).getName());
    assertEquals(ChangeSet.class, cc.get(0).getClass());
    assertElementsEqual(array(c1, c2), cc.get(0).getChanges());
  }
}
