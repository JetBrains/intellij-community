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
import com.intellij.history.core.tree.DirectoryEntry;
import com.intellij.history.core.tree.Entry;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static com.intellij.history.core.LocalHistoryTestUtil.assertContent;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class RootEntryDirectoriesTest {
  private final ChangeFactory factory = new ChangeFactory();

  private final RootEntry root = new RootEntry();

  @Test
  public void testCeatingDirectory() {
    assertFalse(root.hasEntry("dir"));

    factory.createDirectory(root, "dir");
    assertTrue(root.hasEntry("dir"));

    Entry e = root.getEntry("dir");

    assertEquals(DirectoryEntry.class, e.getClass());
    assertTrue(e.getChildren().isEmpty());
  }

  @Test
  public void testCreatingFilesUnderDirectory() {
    factory.createDirectory(root, "dir");
    factory.createFile(root, "dir/file");

    assertTrue(root.hasEntry("dir"));
    assertTrue(root.hasEntry("dir/file"));

    Entry dir = root.getEntry("dir");
    Entry file = root.getEntry("dir/file");

    assertEquals(1, dir.getChildren().size());
    assertSame(file, dir.getChildren().get(0));
    assertSame(dir, file.getParent());
  }

  @Test
  public void testCreatingFilesUnderNonExistingDirectoryCreatesIt() {
    factory.createFile(root, "dir/file");
    assertTrue(root.hasEntry("dir"));
    assertTrue(root.hasEntry("dir/file"));
  }

  @Test
  public void testChangingFileContentUnderDirectory() {
    factory.createDirectory(root, "dir");
    factory.createFile(root, "dir/file", "content");

    factory.changeContent(root, "dir/file", "new content");

    assertContent("new content", root.getEntry("dir/file").getContent());
  }

  @Test
  public void testRenamingDirectories() {
    factory.createFile(root, "dir");

    factory.rename(root, "dir", "new dir");

    assertTrue(root.hasEntry("new dir"));
    assertFalse(root.hasEntry("dir"));
  }

  @Test
  public void testRenamingFilesUnderDirectory() {
    factory.createDirectory(root, "dir");
    factory.createFile(root, "dir/file", "content");

    factory.rename(root, "dir/file", "new file");

    assertFalse(root.hasEntry("dir/file"));
    assertTrue(root.hasEntry("dir/new file"));

    assertContent("content", root.getEntry("dir/new file").getContent());
  }

  @Test
  @Disabled
  public void testRenamingFilesUnderDirectoryToExistingNameThrowsException() {
    factory.createDirectory(root, "dir");
    factory.createFile(root, "dir/file1");
    factory.createFile(root, "dir/file2");

    try {
      factory.rename(root, "dir/file1", "file2");
      fail();
    }
    catch (RuntimeException e) {
    }
  }

  @Test
  public void testRenamingSubdirectories() {
    factory.createDirectory(root, "dir1");
    factory.createFile(root, "dir1/dir2");

    factory.rename(root, "dir1/dir2", "new dir");

    assertTrue(root.hasEntry("dir1/new dir"));
    assertFalse(root.hasEntry("dir1/dir2"));
  }

  @Test
  public void testRenamingDirectoryWithContent() {
    factory.createDirectory(root, "dir");
    factory.createFile(root, "dir/file");

    factory.rename(root, "dir", "new dir");

    assertTrue(root.hasEntry("new dir"));
    assertTrue(root.hasEntry("new dir/file"));

    assertFalse(root.hasEntry("dir"));
    assertFalse(root.hasEntry("dir/file"));
  }

  @Test
  @Disabled
  public void testRenamingDirectoryToExistingFileNameThrowsException() {
    factory.createDirectory(root, "dir1");
    factory.createDirectory(root, "dir1/dir2");
    factory.createFile(root, "dir1/file");

    try {
      factory.rename(root, "dir1/dir2", "file");
      fail();
    }
    catch (RuntimeException e) {
    }
  }

  @Test
  public void testMovingFilesBetweenDirectories() {
    factory.createDirectory(root, "dir1");
    factory.createDirectory(root, "dir2");
    factory.createFile(root, "dir1/file", "content");

    factory.move(root, "dir1/file", "dir2");

    assertTrue(root.hasEntry("dir2/file"));
    assertFalse(root.hasEntry("dir1/file"));

    Entry e = root.getEntry("dir2/file");
    assertContent("content", e.getContent());
  }

  @Test
  public void testMovingDirectories() {
    factory.createDirectory(root, "root1");
    factory.createDirectory(root, "root2");
    factory.createDirectory(root, "root1/dir");
    factory.createFile(root, "root1/dir/file");

    factory.move(root, "root1/dir", "root2");

    assertTrue(root.hasEntry("root2/dir"));
    assertTrue(root.hasEntry("root2/dir/file"));

    assertFalse(root.hasEntry("root1/dir"));
  }

  @Test
  public void testMovingEntryFromRootToDirectory() {
    factory.createDirectory(root, "dir");
    factory.createFile(root, "file");

    factory.move(root, "file", "dir");

    assertTrue(root.hasEntry("dir/file"));
    assertFalse(root.hasEntry("file"));
  }

  @Test
  public void testMovingEntriesToAnotherLevelInTree() {
    factory.createDirectory(root, "dir1");
    factory.createDirectory(root, "dir1/dir2");

    factory.createFile(root, "dir1/file1");
    factory.createFile(root, "dir1/dir2/file2");

    factory.move(root, "dir1/file1", "dir1/dir2");
    factory.move(root, "dir1/dir2/file2", "dir1");

    assertTrue(root.hasEntry("dir1/file2"));
    assertTrue(root.hasEntry("dir1/dir2/file1"));
  }

  @Test
  public void testMovingDirectoryToItsChildThrowsException() {
    factory.createDirectory(root, "dir1");
    factory.createDirectory(root, "dir1/dir2");

    try {
      factory.move(root, "dir1", "dir1/dir2");
      fail();
    }
    catch (RuntimeException e) {
    }
  }

  @Test
  public void testMovingEntryToNotADirectoryThrowsException() {
    factory.createFile(root, "file1");
    factory.createFile(root, "file2");

    try {
      factory.move(root, "file1", "file1/file2");
      fail();
    }
    catch (RuntimeException e) {
    }
  }

  @Test
  public void testMovingEntryToSameDirectory() {
    factory.createDirectory(root, "dir");
    factory.createFile(root, "dir/file");

    factory.move(root, "dir/file", "dir");

    assertTrue(root.hasEntry("dir/file"));
  }

  @Test
  public void testDeletingDirectory() {
    factory.createDirectory(root, "dir");
    assertTrue(root.hasEntry("dir"));

    factory.delete(root, "dir");
    assertFalse(root.hasEntry("dir"));
  }

  @Test
  public void testDeletingSubdirectory() {
    factory.createDirectory(root, "dir1");
    factory.createDirectory(root, "dir1/dir2");

    assertTrue(root.hasEntry("dir1"));
    assertTrue(root.hasEntry("dir1/dir2"));

    factory.delete(root, "dir1/dir2");
    assertFalse(root.hasEntry("dir1/dir2"));

    assertTrue(root.hasEntry("dir1"));
  }

  @Test
  public void testDeletingDirectoryWithContent() {
    factory.createDirectory(root, "dir1");
    factory.createDirectory(root, "dir1/dir2");

    factory.delete(root, "dir1");

    assertFalse(root.hasEntry("dir1/dir2"));
    assertFalse(root.hasEntry("dir1"));
  }

  @Test
  public void testDeletingFilesUnderDirectory() {
    factory.createDirectory(root, "dir");
    factory.createFile(root, "dir/file");
    assertTrue(root.hasEntry("dir/file"));

    factory.delete(root, "dir/file");
    assertFalse(root.hasEntry("dir/file"));
  }
}
