// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.auth

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccountUrlAuthenticationFailuresHolderTest {

  @Test
  fun `test not failed on token change`(): Unit = runTest(UnconfinedTestDispatcher()) {
    val credsFlow = MutableSharedFlow<String>()
    val accountManager = mockk<AccountManager<Account, String>> {
      every { getCredentialsFlow(any()) } returns credsFlow
    }
    val holder = AccountUrlAuthenticationFailuresHolder(this) {
      accountManager
    }

    val account = mockk<Account>()
    holder.markFailed(account, "123")
    assertTrue(holder.isFailed(account, "123"))

    credsFlow.emit("newToken")
    assertFalse(holder.isFailed(account, "123"))
  }
}