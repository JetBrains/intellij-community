// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.impl;

import com.intellij.openapi.vfs.AsyncFileListener;
import com.intellij.openapi.vfs.VirtualFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;

@ApiStatus.Internal
public final class VirtualFileListenerBridge implements AsyncFileListener {
  private final VirtualFileListener myAdapted;

  public VirtualFileListenerBridge(@NotNull VirtualFileListener adapted) {
    myAdapted = adapted;
  }

  @Override
  public @NotNull ChangeApplier prepareChange(@NotNull List<? extends @NotNull VFileEvent> events) {
    return new ChangeApplier() {
      @Override
      public void beforeVfsChange() {
        for (VFileEvent event : events) {
          BulkVirtualFileListenerAdapter.fireBefore(myAdapted, event);
        }
      }

      @Override
      public void afterVfsChange() {
        for (VFileEvent event : events) {
          BulkVirtualFileListenerAdapter.fireAfter(myAdapted, event);
        }
      }
    };
  }
}