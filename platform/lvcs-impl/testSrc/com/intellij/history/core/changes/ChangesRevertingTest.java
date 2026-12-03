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
import com.intellij.history.core.tree.Entry;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import static com.intellij.history.core.LocalHistoryTestUtil.assertContent;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ChangesRevertingTest {
  private final ChangeFactory factory = new ChangeFactory();

  private final RootEntry root = new RootEntry();

  @Test
  public void testCreatingFile() {
    StructuralChange c = factory.createFile(root, "file");
    assertTrue(root.hasEntry("file"));

    c.revertOn(root, true);
    assertFalse(root.hasEntry("file"));
  }

  @Test
  public void testCreatingDirectory() {
    StructuralChange c = factory.createDirectory(root, "dir");
    assertTrue(root.hasEntry("dir"));

    c.revertOn(root, true);
    assertFalse(root.hasEntry("dir"));
  }

  @Test
  public void testCreatingFileUnderDirectory() {
    StructuralChange c = factory.createFile(root, "dir/file", null, -1, false);

    c.revertOn(root, true);
    assertFalse(root.hasEntry("dir/file"));
    assertTrue(root.hasEntry("dir"));
  }

  @Test
  public void testChangingFileContent() {
    factory.createFile(root, "file", "old content", 11L, false);
    StructuralChange c = factory.changeContent(root, "file", "new content", 22L);

    c.revertOn(root, true);

    Entry e = root.getEntry("file");
    assertContent("old content", e.getContent());
    assertEquals(11L, e.getTimestamp());
  }

  @Test
  public void testRenamingFile() {
    factory.createFile(root, "file");
    StructuralChange c = factory.rename(root, "file", "new file");

    assertTrue(root.hasEntry("new file"));

    c.revertOn(root, true);
    assertTrue(root.hasEntry("file"));
    assertFalse(root.hasEntry("new file"));
  }

  @Test
  public void testRenamingDirectoryWithContent() {
    factory.createFile(root, "dir1/dir2/file");

    StructuralChange c = factory.rename(root, "dir1/dir2", "new dir");

    assertFalse(root.hasEntry("dir1/dir2/file"));
    assertTrue(root.hasEntry("dir1/new dir/file"));

    c.revertOn(root, true);

    assertTrue(root.hasEntry("dir1/dir2"));
    assertTrue(root.hasEntry("dir1/dir2/file"));
    assertFalse(root.hasEntry("dir1/new dir"));
  }

  @Test
  public void testChangingFileROStatus() {
    factory.createFile(root, "f", null, -1, true);

    StructuralChange c = factory.changeROStatus(root, "f", false);
    assertFalse(root.getEntry("f").isReadOnly());

    c.revertOn(root, true);
    assertTrue(root.getEntry("f").isReadOnly());
  }

  @Test
  public void testMovingFileFromOneDirectoryToAnother() {
    factory.createDirectory(root, "dir1");
    factory.createDirectory(root, "dir2");
    factory.createFile(root, "dir1/file");

    StructuralChange c = factory.move(root, "dir1/file", "dir2");

    assertTrue(root.hasEntry("dir2/file"));
    assertFalse(root.hasEntry("dir1/file"));

    c.revertOn(root, true);

    assertFalse(root.hasEntry("dir2/file"));
    assertTrue(root.hasEntry("dir1/file"));
  }

  @Test
  public void testMovingDirectory() {
    factory.createFile(root, "root1/dir/file");
    factory.createDirectory(root, "root2");

    StructuralChange c = factory.move(root, "root1/dir", "root2");

    assertTrue(root.hasEntry("root2/dir"));
    assertTrue(root.hasEntry("root2/dir/file"));
    assertFalse(root.hasEntry("root1/dir"));

    c.revertOn(root, true);

    assertTrue(root.hasEntry("root1/dir"));
    assertTrue(root.hasEntry("root1/dir/file"));
    assertFalse(root.hasEntry("root2/dir"));
  }

  @Test
  public void testDeletingFile() {
    factory.createFile(root, "file", "content", 18L, true);

    StructuralChange c = factory.delete(root, "file");

    assertFalse(root.hasEntry("file"));

    c.revertOn(root, true);
    assertTrue(root.hasEntry("file"));

    Entry e = root.getEntry("file");

    assertContent("content", e.getContent());
    assertEquals(18L, e.getTimestamp());
    assertTrue(e.isReadOnly());
  }

  @Test
  public void testDeletionRevertionCopiesRestoredEntry() {
    factory.createFile(root, "file");

    DeleteChange c = factory.delete(root, "file");

    assertFalse(root.hasEntry("file"));

    c.revertOn(root, true);
    assertTrue(root.hasEntry("file"));

    Entry restored = root.findEntry("file");
    assertNotSame(restored, c.getDeletedEntry());

    c.getDeletedEntry().setName("fff");
    assertEquals("file", restored.getName());
  }

  @Test
  public void testDeletingDirectoryWithContent() {
    factory.createFile(root, "dir1/dir2/file", "content", -1, false);

    StructuralChange c = factory.delete(root, "dir1");
    assertFalse(root.hasEntry("dir1"));

    c.revertOn(root, true);

    assertTrue(root.hasEntry("dir1"));
    assertTrue(root.hasEntry("dir1/dir2"));
    assertTrue(root.hasEntry("dir1/dir2/file"));

    assertContent("content", root.getEntry("dir1/dir2/file").getContent());
  }
}
