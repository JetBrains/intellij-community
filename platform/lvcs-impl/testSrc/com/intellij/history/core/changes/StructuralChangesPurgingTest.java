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
import com.intellij.history.core.Content;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.history.core.LocalHistoryTestUtil.assertContent;
import static com.intellij.history.core.LocalHistoryTestUtil.c;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class StructuralChangesPurgingTest {
  private final ChangeFactory factory = new ChangeFactory();

  private final RootEntry root = new RootEntry();

  @Test
  public void testChangeFileContentChange() {
    factory.createFile(root, "f", "old");

    Change c = factory.changeContent(root, "f", "new");

    List<Content> cc = c.getContentsToPurge();

    assertEquals(1, cc.size());
    assertContent("old", cc.get(0));
  }

  @Test
  public void testDeleteFileChange() {
    factory.createFile(root, "f", "content");

    Change c = factory.delete(root, "f");

    List<Content> cc = c.getContentsToPurge();

    assertEquals(1, cc.size());
    assertContent("content", cc.get(0));
  }

  @Test
  public void testDeleteDirectoryWithFilesChange() {
    factory.createDirectory(root, "dir");
    factory.createDirectory(root, "dir/subDir");
    factory.createFile(root, "dir/file", "one");
    factory.createFile(root, "dir/subDir/file1", "two");
    factory.createFile(root, "dir/subDir/file2", "three");

    Change c = factory.delete(root, "dir");

    List<Content> cc = c.getContentsToPurge();

    assertEquals(3, cc.size());
    assertTrue(cc.contains(c("one")));
    assertTrue(cc.contains(c("two")));
    assertTrue(cc.contains(c("three")));
  }

  @Test
  public void testOtherChanges() {
    Change c1 = factory.createFile(root, "file", "content");
    Change c2 = factory.createDirectory(root, "dir");
    Change c3 = factory.move(root, "file", "dir");
    Change c4 = factory.rename(root, "dir/file", "newFile");

    assertTrue(c1.getContentsToPurge().isEmpty());
    assertTrue(c2.getContentsToPurge().isEmpty());
    assertTrue(c3.getContentsToPurge().isEmpty());
    assertTrue(c4.getContentsToPurge().isEmpty());
  }
}
