// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang;

import com.intellij.openapi.util.ModificationTracker;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.function.Supplier;

/**
 * Caches a value that is computed from the injection {@link Configuration}.
 * <p>
 * Reads the modification count before it computes the value.
 * A change that a computation does not see then increments the count after this read, and the next call computes the value again.
 * A {@link com.intellij.psi.util.CachedValue} reads the count after the computation, and can keep a stale value.
 */
@ApiStatus.Internal
public final class ConfigurationCache<T> {
  private record Entry<T>(long modificationCount, T value) {}

  private final ModificationTracker myTracker;
  private final Supplier<? extends T> myComputation;
  private volatile Entry<T> myEntry;

  public ConfigurationCache(@NotNull ModificationTracker tracker, @NotNull Supplier<? extends T> computation) {
    myTracker = tracker;
    myComputation = computation;
  }

  public T getValue() {
    long modificationCount = myTracker.getModificationCount();
    Entry<T> entry = myEntry;
    if (entry != null && entry.modificationCount() == modificationCount) {
      return entry.value();
    }
    T value = myComputation.get();
    myEntry = new Entry<>(modificationCount, value);
    return value;
  }
}
