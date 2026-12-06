// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io;

import org.jetbrains.annotations.ApiStatus;

/// Diagnostics/monitoring trait for indexing storages
@ApiStatus.Internal
public interface MeasurableIndexStore {
  /// [#keysCountApproximately()] returns this value if fast and reasonably good size estimation is not possible (by any reason)
  int KEYS_COUNT_UNKNOWN = -1;

  /// Method returns an estimation of record number (`size`) in storage, **in ~O(1) time**.
  ///
  /// Exact storage size may be expensive to calculate, but for some purposes (e.g. monitoring/analytics) exactness is not
  /// important, while speed/non-intrusiveness is very important. If a storage has an expensive `size` implementation (~O(N)),
  /// but there is a way to calculate a reasonably good approximation of `size` (e.g. slightly outdated, with some removed entries
  /// still counted, etc) much faster, ideally in O(1) -- the storage should implement this interface, and analytics/monitoring
  /// methods will prefer to use it instead of `size`.
  ///
  /// Implementation **should NOT fall back** to exact (=slow) `size` calculation if fast estimation is not possible -- instead,
  /// the implementation should return (=[#KEYS_COUNT_UNKNOWN]).
  /// The method's contract is: it provides **a fast result or gives up** -- it is up to calling code to decide about fallback,
  /// if needed.
  ///
  /// @return approximated size of the storage, or -1 (=[#KEYS_COUNT_UNKNOWN]) if the storage can't provide a reasonably good
  ///         size approximation fast
  @ApiStatus.Internal
  int keysCountApproximately();

  static int keysCountApproximatelyIfPossible(Object o) {
    if (o instanceof MeasurableIndexStore) {
      return ((MeasurableIndexStore)o).keysCountApproximately();
    }
    return KEYS_COUNT_UNKNOWN;
  }
}