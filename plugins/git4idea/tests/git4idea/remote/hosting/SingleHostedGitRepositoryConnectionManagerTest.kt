// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.remote.hosting

import com.intellij.collaboration.auth.ServerAccount
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.common.timeoutRunBlocking
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

internal class SingleHostedGitRepositoryConnectionManagerTest {
  private val mapping = mockk<HostedGitRepositoryMapping>()
  private val account = mockk<ServerAccount>()

  @Test
  fun `test the connection state resets when the connection closes by itself`(): Unit = timeoutRunBlocking(timeout = 10.seconds) {
    val managerScope = childScope("connection manager")
    try {
      val manager = SingleHostedGitRepositoryConnectionManagerImpl(managerScope, TestConnectionFactory())
      val connection = manager.openConnection(mapping, account)
      assertNotNull(connection)

      // The validating factory cancels the connection scope when the repository mapping or the account goes away.
      connection!!.scope.cancel()

      manager.connectionState.first { it == null }
    }
    finally {
      managerScope.cancel()
    }
  }

  private class TestConnection(
    val scope: CoroutineScope,
    override val repo: HostedGitRepositoryMapping,
    override val account: ServerAccount,
  ) : HostedGitRepositoryConnection<HostedGitRepositoryMapping, ServerAccount> {
    override suspend fun close() {
      scope.coroutineContext.job.cancelAndJoin()
    }

    override suspend fun awaitClose() {
      scope.coroutineContext.job.join()
    }
  }

  private class TestConnectionFactory : HostedGitRepositoryConnectionFactory<HostedGitRepositoryMapping, ServerAccount, TestConnection> {
    override suspend fun connect(parentScope: CoroutineScope, repo: HostedGitRepositoryMapping, account: ServerAccount): TestConnection =
      TestConnection(parentScope.childScope("test connection"), repo, account)
  }
}
