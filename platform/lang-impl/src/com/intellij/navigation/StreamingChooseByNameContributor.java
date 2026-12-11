// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.navigation;

import com.intellij.util.Processor;
import com.intellij.util.indexing.FindSymbolParameters;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * A contributor that answers the whole search text with a stream of elements.
 * <p>
 * {@link com.intellij.ide.util.gotoByName.DefaultChooseByNameItemProvider} runs this contributor in parallel
 * with the name-based phase and sends each element to the UI when it arrives. The name-based phase skips
 * this contributor: neither {@code processNames} nor {@code getElementsByName} runs for it there.
 * A consumer that does not know this interface still uses the
 * {@link ChooseByNameContributor} methods, so the contributor must keep them correct.
 * <p>
 * The platform calls {@code processor} with no read lock, and the processor is thread-safe: the contributor
 * can call it from several of its own threads at once. A contributor whose elements need a read action takes
 * the read action itself. The platform ranks each element by its full name. A contributor that is a
 * {@link GotoClassContributor} answers {@link GotoClassContributor#getQualifiedName} with no read lock, so
 * that answer must not need one. For another contributor the platform reads
 * {@link com.intellij.ide.util.gotoByName.ChooseByNameModel#getFullName} under a read action.
 */
@ApiStatus.Internal
public interface StreamingChooseByNameContributor extends ChooseByNameContributor {
  /**
   * Streams the elements that match the search text of {@code parameters} to {@code processor}.
   * Returns when the stream ends or {@code processor} returns {@code false}.
   */
  void processStreamedElements(@NotNull FindSymbolParameters parameters, @NotNull Processor<? super NavigationItem> processor);
}
