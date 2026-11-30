// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.tooling.serialization.internal.adapter.events;

import org.gradle.tooling.events.OperationDescriptor;
import org.gradle.tooling.events.download.FileDownloadOperationDescriptor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;

@ApiStatus.Internal
public class InternalFileDownloadOperationDescriptor extends InternalOperationDescriptor implements FileDownloadOperationDescriptor {

  private final @NotNull URI uri;

  public InternalFileDownloadOperationDescriptor(
    @NotNull Object id,
    @NotNull URI uri,
    @NotNull String name,
    @NotNull String displayName,
    @Nullable OperationDescriptor parent
  ) {
    super(id, name, displayName, parent);
    this.uri = uri;
  }

  @Override
  public @NotNull URI getUri() {
    return uri;
  }
}
