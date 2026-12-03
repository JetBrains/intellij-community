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
import com.intellij.history.core.HistoryPathFilter;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.history.core.LocalHistoryTestUtil.array;
import static com.intellij.history.core.LocalHistoryTestUtil.assertElementsEqual;
import static com.intellij.history.core.LocalHistoryTestUtil.collectChanges;
import static com.intellij.history.core.LocalHistoryTestUtil.createInMemoryFacade;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class ChangeListCollectingChangesTest {
  private final ChangeFactory factory = new ChangeFactory();
  private final LocalHistoryFacade facade = createInMemoryFacade();
  private final RootEntry r = new RootEntry();

  private static final String PROJECT_ID = "project";

  @Test
  public void testChangesForFile() {
    factory.addChangeSet(facade, "1", factory.createFile(r, "file"));
    factory.addChangeSet(facade, "2", factory.changeContent(r, "file", null));

    List<ChangeSet> result = getChangesFor("file");

    assertEquals(2, result.size());

    assertEquals("2", result.get(0).getName());
    assertEquals("1", result.get(1).getName());
  }

  @Test
  public void testSeveralChangesForSameFileInOneChangeSet() {
    factory.addChangeSet(facade, factory.createFile(r, "file"), factory.changeContent(r, "file", null));

    assertEquals(1, getChangesFor("file").size());
  }

  @Test
  public void testChangeSetsWithChangesForAnotherFile() {
    factory.addChangeSet(facade, factory.createFile(r, "file1"), factory.createFile(r, "file2"));

    assertEquals(1, getChangesFor("file1").size());
  }

  @Test
  public void testDoesNotIncludeNonrelativeChangeSet() {
    factory.addChangeSet(facade, "1", factory.createFile(r, "file1"));
    factory.addChangeSet(facade, "2", factory.createFile(r, "file2"));
    factory.addChangeSet(facade, "3", factory.changeContent(r, "file1", null));

    List<ChangeSet> result = getChangesFor("file1");
    assertEquals(2, result.size());

    assertEquals("3", result.get(0).getName());
    assertEquals("1", result.get(1).getName());
  }

  @Test
  public void testChangeSetsForDirectories() {
    factory.add(facade, factory.createDirectory(r, "dir"));
    factory.add(facade, factory.createFile(r, "dir/file"));

    assertEquals(2, getChangesFor("dir").size());
  }

  @Test
  public void testChangeSetsForDirectoriesWithFilesMovedAround() {
    factory.addChangeSet(facade, "1", factory.createDirectory(r, "dir1"), factory.createDirectory(r, "dir2"));
    factory.addChangeSet(facade, "2", factory.createFile(r, "dir1/file"));
    factory.addChangeSet(facade, "3", factory.move(r, "dir1/file", "dir2"));

    List<ChangeSet> cc1 = getChangesFor("dir1");
    List<ChangeSet> cc2 = getChangesFor("dir2");

    assertEquals(3, cc1.size());
    assertEquals("3", cc1.get(0).getName());
    assertEquals("2", cc1.get(1).getName());
    assertEquals("1", cc1.get(2).getName());

    assertEquals(2, cc2.size());
    assertEquals("3", cc2.get(0).getName());
    assertEquals("1", cc2.get(1).getName());
  }

  @Test
  public void testChangeSetsForMovedFiles() {
    factory.addChangeSet(facade, factory.createDirectory(r, "dir1"), factory.createDirectory(r, "dir2"));

    factory.add(facade, factory.createFile(r, "dir1/file"));
    factory.add(facade, factory.move(r, "dir1/file", "dir2"));

    assertEquals(2, getChangesFor("dir2/file").size());
  }

  @Test
  public void testChangingParentChangesItsChildren() {
    factory.add(facade, factory.createDirectory(r, "d"));
    factory.add(facade, factory.createFile(r, "d/file"));

    assertEquals(1, getChangesFor("d/file").size());

    factory.add(facade, factory.rename(r, "d", "dd"));

    assertEquals(2, getChangesFor("dd/file").size());
  }

  @Test
  public void testChangingPreviousParentDoesNotChangeItsChildren() {
    factory.add(facade, factory.createDirectory(r, "d1"));
    factory.add(facade, factory.createDirectory(r, "d2"));
    factory.add(facade, factory.createFile(r, "d1/file"));

    factory.add(facade, factory.move(r, "d1/file", "d2"));
    assertEquals(2, getChangesFor("d2/file").size());

    factory.add(facade, factory.rename(r, "d1", "d11"));
    assertEquals(2, getChangesFor("d2/file").size());
  }

  @Test
  public void testDoesNotIncludePreviousParentChanges() {
    factory.add(facade, factory.createDirectory(r, "dir"));
    factory.add(facade, factory.rename(r, "dir", "dir2"));
    factory.add(facade, factory.createFile(r, "dir2/file"));

    assertEquals(1, getChangesFor("dir2/file").size());
  }

  @Test
  public void testDoesNotIncludePreviousChangesForNewParent() {
    factory.add(facade, factory.createDirectory(r, "dir1"));
    factory.add(facade, factory.createFile(r, "dir1/file"));
    factory.add(facade, factory.createDirectory(r, "dir2"));
    factory.add(facade, factory.rename(r, "dir2", "dir3"));
    factory.add(facade, factory.move(r, "dir1/file", "dir3"));

    assertEquals(2, getChangesFor("dir3/file").size());
  }

  @Test
  public void testDoesNotIncludePreviousLabels() {
    facade.putUserLabel("label", PROJECT_ID);
    factory.add(facade, factory.createFile(r, "file"));
    assertEquals(1, getChangesFor("file").size());
  }

  @Test
  public void testChangesForComplexMovingCase() {
    factory.addChangeSet(facade, factory.createDirectory(r, "d1"),
                 factory.createFile(r, "d1/file"),
                 factory.createDirectory(r, "d1/d11"),
                 factory.createDirectory(r, "d1/d12"),
                 factory.createDirectory(r, "d2"));
    factory.add(facade, factory.move(r, "d1/file", "d1/d11"));
    factory.add(facade, factory.move(r, "d1/d11/file", "d1/d12"));

    assertEquals(3, getChangesFor("d1").size());
    assertEquals(3, getChangesFor("d1/d12/file").size());
    assertEquals(3, getChangesFor("d1/d11").size());
    assertEquals(2, getChangesFor("d1/d12").size());
    assertEquals(1, getChangesFor("d2").size());

    factory.add(facade, new MoveChange(factory.nextId(), "d2/d12", "d1"));

    assertEquals(4, getChangesFor("d1").size());
    assertEquals(4, getChangesFor("d2/d12/file").size());
    assertEquals(2, getChangesFor("d2").size());
    assertEquals(3, getChangesFor("d2/d12").size());
  }

  @Test
  public void testChangesForFileMovedIntoCreatedDir() {
    factory.add(facade, factory.createDirectory(r, "dir1"));

    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, "dir1/file"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.createDirectory(r, "dir2"));
    ChangeSet cs3 = factory.addChangeSet(facade, new MoveChange(factory.nextId(), "dir2/file", "dir1"));

    assertElementsEqual(array(cs3, cs1), getChangesFor("dir2/file"));
    assertElementsEqual(array(cs3, cs2), getChangesFor("dir2"));
  }

  @Test
  public void testChangesForRestoreFile() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, "file"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.changeContent(r, "file", ""));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.delete(r, "file"));
    ChangeSet cs4 = factory.addChangeSet(facade, factory.createFile(r, "file"));
    ChangeSet cs5 = factory.addChangeSet(facade, factory.changeContent(r, "file", "aaa"));

    assertElementsEqual(array(cs5, cs4, cs3, cs2, cs1), getChangesFor("file"));
  }

  @Test
  public void testChangesForFileRestoredSeveralTimes() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, "file"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.delete(r, "file"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.createFile(r, "file"));
    ChangeSet cs4 = factory.addChangeSet(facade, factory.delete(r, "file"));
    ChangeSet cs5 = factory.addChangeSet(facade, factory.createFile(r, "file"));

    assertElementsEqual(array(cs5, cs4, cs3, cs2, cs1), getChangesFor("file"));
  }

  @Test
  public void testChangesForRestoredDirectory() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.delete(r, "dir"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"));

    assertElementsEqual(array(cs3, cs2, cs1), getChangesFor("dir"));
  }

  @Test
  public void testChangesForRestoredDirectoryWithRestoredChildren() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.createFile(r, "dir/file"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.delete(r, "dir"));
    ChangeSet cs4 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"));
    ChangeSet cs5 = factory.addChangeSet(facade, factory.createFile(r, "dir/file"));

    assertElementsEqual(array(cs5, cs4, cs3, cs2, cs1), getChangesFor("dir"));
    assertElementsEqual(array(cs5, cs3, cs2), getChangesFor("dir/file"));
  }

  @Test
  public void testChangesForFileIfThereWereSomeDeletedFilesBeforeItsCreation() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, "f1"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.delete(r, "f1"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.createFile(r, "f2"));

    assertElementsEqual(array(cs3), getChangesFor("f2"));
  }

  @Test
  public void testDoesNotIncludeChangeSetIfFileWasRestoredAndDeletedInOneChangeSet() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, "f"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.delete(r, "f"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.createFile(r, "f"), factory.delete(r, "f"));
    ChangeSet cs4 = factory.addChangeSet(facade, factory.createFile(r, "f"));

    assertElementsEqual(array(cs4, cs3, cs2, cs1), getChangesFor("f"));
  }

  @Test
  public void testIncludingChangeSetsWithLabelsInside() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, "f"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.putLabel("label", PROJECT_ID));

    assertElementsEqual(array(cs2, cs1), getChangesFor("f"));
  }

  @Test
  public void testDoesNotSplitChangeSetsWithLabelsInside() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, "f"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.changeContent(r, "f", null, -1), factory.putLabel("label", PROJECT_ID), factory.changeContent(r, "f", null, -1));

    assertElementsEqual(array(cs2, cs1), getChangesFor("f"));
  }

  @Test
  public void testDoesNotIncludeChangesMadeBetweenDeletionAndRestore() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, "file"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.delete(r, "file"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.putLabel("", PROJECT_ID));
    ChangeSet cs4 = factory.addChangeSet(facade, factory.createFile(r, "file"));

    assertElementsEqual(array(cs4, cs2, cs1), getChangesFor("file"));
  }

  @Test
  public void testDoesNotIgnoreDeletionOfChildren() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.createFile(r, "dir/file"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.delete(r, "dir/file"));

    assertElementsEqual(array(cs3, cs2, cs1), getChangesFor("dir"));
  }

  @Test
  public void testChangesForRestoredFileWhenParentWasDeletedAfterDeletionOfTheFile() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createDirectory(r, "dir1"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.createDirectory(r, "dir1/dir2"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.createFile(r, "dir1/dir2/file"));

    ChangeSet cs4 = factory.addChangeSet(facade, factory.delete(r, "dir1/dir2/file"));
    ChangeSet cs5 = factory.addChangeSet(facade, factory.delete(r, "dir1/dir2"));
    ChangeSet cs6 = factory.addChangeSet(facade, factory.delete(r, "dir1"));

    ChangeSet cs7 = factory.addChangeSet(facade, factory.createDirectory(r, "dir1"),
                                 factory.createDirectory(r, "dir1/dir2"),
                                 factory.createFile(r, "dir1/dir2/file"));

    assertElementsEqual(array(cs7, cs4, cs3), getChangesFor("dir1/dir2/file"));
    assertElementsEqual(array(cs7, cs5, cs4, cs3, cs2), getChangesFor("dir1/dir2"));
    assertElementsEqual(array(cs7, cs6, cs5, cs4, cs3, cs2, cs1), getChangesFor("dir1"));
  }

  @Test
  public void testDoesNotIncludeChangesIfFileAndItsParentWasDeletedAndRestoredInOneChangeSet() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"),
                                 factory.createFile(r, "dir/file"));

    ChangeSet cs2 = factory.addChangeSet(facade, factory.delete(r, "dir/file"),
                                 factory.delete(r, "dir"));

    ChangeSet cs3 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"),
                                 factory.createFile(r, "dir/file"),
                                 factory.delete(r, "dir/file"),
                                 factory.delete(r, "dir"));

    ChangeSet cs4 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"),
                                 factory.createFile(r, "dir/file"));

    assertElementsEqual(array(cs4, cs3, cs2, cs1), getChangesFor("dir/file"));
    assertElementsEqual(array(cs4, cs3, cs2, cs1), getChangesFor("dir"));
  }

  @Test
  public void testFilteredChanges() {
    ChangeSet cs1 = factory.addChangeSet(facade, factory.createDirectory(r, "dir"));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.createFile(r, "dir/FooBar"));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.createFile(r, "dir/BarBaz"));

    assertElementsEqual(array(cs2), getChangesFor("dir", "f"));
    assertElementsEqual(array(cs2), getChangesFor("dir", "foo"));
    assertElementsEqual(array(cs2), getChangesFor("dir", "FB"));
    assertElementsEqual(array(cs3, cs2), getChangesFor("dir", "bar"));
    assertElementsEqual(array(cs3), getChangesFor("dir", "Baz"));
    assertElementsEqual(array(cs3, cs2), getChangesFor("dir", "*Bar*"));
  }

  @Test
  public void testDoNotMatchSystemLabels() {
    String file = "file";
    String otherFile = "other.file";

    ChangeSet cs1 = factory.addChangeSet(facade, factory.createFile(r, file), factory.putSystemLabel("label1", PROJECT_ID));
    ChangeSet cs2 = factory.addChangeSet(facade, factory.changeContent(r, file, null), factory.putSystemLabel("label2", PROJECT_ID));
    ChangeSet cs3 = factory.addChangeSet(facade, factory.createFile(r, otherFile), factory.putSystemLabel("label3", PROJECT_ID));
    ChangeSet cs4 = factory.addChangeSet(facade, factory.changeContent(r, file, null), factory.putSystemLabel("label4", PROJECT_ID));
    ChangeSet cs5 = factory.addChangeSet(facade, factory.changeContent(r, otherFile, null), factory.putSystemLabel("label5", PROJECT_ID));

    assertElementsEqual(array(cs4, cs2, cs1), getChangesFor(file));
    assertElementsEqual(array(cs5, cs3), getChangesFor(otherFile));
  }

  private List<ChangeSet> getChangesFor(String path) {
    return getChangesFor(path, null);
  }

  private List<ChangeSet> getChangesFor(String path, String pattern) {
    return collectChanges(facade, path, PROJECT_ID, HistoryPathFilter.create(r.getPath(), pattern));
  }
}
