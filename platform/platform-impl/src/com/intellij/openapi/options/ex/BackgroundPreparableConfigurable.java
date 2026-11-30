// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.options.ex;

import org.jetbrains.annotations.ApiStatus;

/**
 * A configurable that can prepare data on a background thread before the Settings UI is created.
 * Implementations must not access Swing components from this method.
 */
@ApiStatus.Internal
public interface BackgroundPreparableConfigurable {
  /** Prepares data before the Settings UI is created. Do not access Swing components. */
  void prepareInBackground();
}
