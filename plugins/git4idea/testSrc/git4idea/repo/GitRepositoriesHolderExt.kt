// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.openapi.project.Project
import com.intellij.vcs.git.repo.GitRepositoriesHolder
import fleet.util.logging.logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

internal fun GitRepositoriesHolder.Companion.getAndInit(project: Project): GitRepositoriesHolder = getInstance(project).also {
  runBlocking {
    it.awaitInitialization()
  }
}

internal fun GitRepositoriesHolder.expectEvent(
  operation: suspend () -> Unit,
  condition: (currentEvent: GitRepositoriesHolder.UpdateType, previousEvents: List<GitRepositoriesHolder.UpdateType>) -> Boolean,
) {
  runBlocking {
    @Suppress("RAW_SCOPE_CREATION")
    val scope = CoroutineScope(SupervisorJob())
    try {
      expectEvent(scope, updates, operation, condition)
    }
    finally {
      scope.coroutineContext.job.cancelAndJoin()
    }
  }
}

private suspend fun expectEvent(
  scope: CoroutineScope,
  updatesFlow: SharedFlow<GitRepositoriesHolder.UpdateType>,
  operation: suspend () -> Unit,
  condition: (GitRepositoriesHolder.UpdateType, List<GitRepositoriesHolder.UpdateType>) -> Boolean,
): GitRepositoriesHolder.UpdateType {
  val collected = mutableListOf<GitRepositoriesHolder.UpdateType>()
  val matched = scope.async(start = CoroutineStart.UNDISPATCHED) {
    updatesFlow.first {
      logger<GitRepositoriesHolder>().info("Received update: $it")
      collected.add(it)
      condition(it, collected)
    }
  }
  operation()
  return withTimeout(5.seconds) { matched.await() }
}