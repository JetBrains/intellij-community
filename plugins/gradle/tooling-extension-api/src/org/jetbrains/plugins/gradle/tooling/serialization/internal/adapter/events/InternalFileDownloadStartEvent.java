// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.tooling.serialization.internal.adapter.events;

import org.gradle.tooling.events.OperationDescriptor;
import org.gradle.tooling.events.download.FileDownloadOperationDescriptor;
import org.gradle.tooling.events.download.FileDownloadProgressEvent;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@ApiStatus.Internal
public class InternalFileDownloadStartEvent extends InternalStartEvent implements FileDownloadProgressEvent {

  public InternalFileDownloadStartEvent(
    long eventTime,
    @NotNull String displayName,
    @Nullable OperationDescriptor descriptor
  ) {
    super(eventTime, displayName, descriptor);
  }

  @Override
  public FileDownloadOperationDescriptor getDescriptor() {
    return (FileDownloadOperationDescriptor)super.getDescriptor();
  }
}
