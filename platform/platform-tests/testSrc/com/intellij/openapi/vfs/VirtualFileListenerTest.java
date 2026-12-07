// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vfs;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.Ref;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class VirtualFileListenerTest {
  @TempDir Path myTempDir;

  @BeforeEach
  void setUp() throws IOException {
    myTempDir = myTempDir.toRealPath();
  }

  @Test
  public void testFireEvent(@TestDisposable Disposable testRootDisposable) throws IOException {
    VirtualFile dir = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(Files.createDirectory(myTempDir.resolve("vDir")).toFile());
    assertNotNull(dir);
    dir.getChildren();

    Ref<Boolean> eventFired = Ref.create(false);

    VirtualFileManager.getInstance().addVirtualFileListener(new VirtualFileListener() {
      @Override
      public void fileCreated(@NotNull VirtualFileEvent event) {
        eventFired.set(true);
      }
    }, testRootDisposable);

    WriteAction.computeAndWait(() -> dir.createChildData(this, "x.txt"));

    assertTrue(eventFired.get());
  }
}
