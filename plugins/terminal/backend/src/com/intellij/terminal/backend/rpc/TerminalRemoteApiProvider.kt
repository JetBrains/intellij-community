package com.intellij.terminal.backend.rpc

import com.intellij.openapi.components.service
import com.intellij.platform.rpc.backend.RemoteApiProvider
import com.intellij.terminal.backend.persistentSessions.TerminalPersistentSessionApiImpl
import com.intellij.terminal.backend.persistentSessions.TerminalPersistentSessionsManagerApiImpl
import fleet.rpc.remoteApiDescriptor
import org.jetbrains.plugins.terminal.hyperlinks.rpc.TerminalHyperlinksRemoteApi
import org.jetbrains.plugins.terminal.hyperlinks.rpc.TerminalHyperlinksSessionRemoteApi
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionApi
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionsManagerApi
import org.jetbrains.plugins.terminal.settings.impl.TerminalTabsStorageRemoteApi
import org.jetbrains.plugins.terminal.startup.TerminalExecOptionsCustomizationRemoteApi

internal class TerminalRemoteApiProvider : RemoteApiProvider {
  override fun RemoteApiProvider.Sink.remoteApis() {
    remoteApi(remoteApiDescriptor<TerminalTabsStorageRemoteApi>()) { TerminalTabsStorageRemoteApiImpl() }
    remoteApi(remoteApiDescriptor<TerminalHyperlinksRemoteApi>()) { service<TerminalHyperlinksRemoteApi>() }
    remoteApi(remoteApiDescriptor<TerminalHyperlinksSessionRemoteApi>()) { service<TerminalHyperlinksSessionRemoteApi>() }
    remoteApi(remoteApiDescriptor<TerminalExecOptionsCustomizationRemoteApi>()) { TerminalExecOptionsCustomizationRemoteApiImpl() }
    remoteApi(remoteApiDescriptor<TerminalPersistentSessionsManagerApi>()) { TerminalPersistentSessionsManagerApiImpl() }
    remoteApi(remoteApiDescriptor<TerminalPersistentSessionApi>()) { TerminalPersistentSessionApiImpl() }
  }
}