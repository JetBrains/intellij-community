// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.authentication.accounts

import com.intellij.ide.settings.RemoteSettingInfo
import com.intellij.ide.settings.RemoteSettingInfoProvider

/**
 * Syncs the account list of [GitLabPersistentAccounts] between the backend and the JetBrains Client.
 *
 * The direction is [RemoteSettingInfo.Direction.InitialFromBackend], so the backend gives the first value.
 * The default direction of an application setting is [RemoteSettingInfo.Direction.InitialFromFrontend].
 * With it, an empty client overwrites the accounts of the backend.
 *
 * The sync carries only the account list, not the tokens.
 */
internal class GitLabAccountsRemoteSettingInfoProvider : RemoteSettingInfoProvider {
  override fun getRemoteSettingsInfo(): Map<String, RemoteSettingInfo> =
    mapOf(ACCOUNTS_SETTINGS_KEY to RemoteSettingInfo(RemoteSettingInfo.Direction.InitialFromBackend))

  private companion object {
    // the @State name of GitLabPersistentAccounts; it has no dots
    const val ACCOUNTS_SETTINGS_KEY: String = "GitLabAccounts"
  }
}