// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.markup;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * An error stripe tooltip object that holds diagnostic data that {@link Object#equals} does not compare.
 * A highlighter fires a change event when a new tooltip object has other diagnostic data.
 */
@ApiStatus.Internal
public interface ErrorStripeTooltipObject {
  /** Compares the diagnostic data that {@link Object#equals} does not compare. */
  boolean hasSameDiagnosticMetadata(@NotNull Object otherTooltipObject);
}
