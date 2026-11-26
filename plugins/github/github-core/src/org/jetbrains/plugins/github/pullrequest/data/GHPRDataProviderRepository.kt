// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.data

import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.github.api.data.pullrequest.GHPullRequest
import org.jetbrains.plugins.github.pullrequest.data.provider.GHPRDataProvider

@ApiStatus.Internal
interface GHPRDataProviderRepository {
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun getDataProvider(id: GHPRIdentifier, hostCs: CoroutineScope): GHPRDataProvider

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun findDataProvider(id: GHPRIdentifier): GHPRDataProvider?

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun addDetailsLoadedListener(hostCs: CoroutineScope, listener: (GHPullRequest) -> Unit)
}