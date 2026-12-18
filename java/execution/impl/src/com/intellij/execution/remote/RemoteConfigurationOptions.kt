// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.remote

import com.intellij.execution.configurations.ModuleBasedConfigurationOptions
import com.intellij.util.xmlb.annotations.OptionTag

/**
 * The persisted state of [RemoteConfiguration]. The option names keep the XML format of the former
 * externalization through `DefaultJDOMExternalizer`, so older IDE versions read the same files.
 */
class RemoteConfigurationOptions : ModuleBasedConfigurationOptions() {
  @get:OptionTag("USE_SOCKET_TRANSPORT")
  var useSocketTransport: Boolean by property(true)

  @get:OptionTag("SERVER_MODE")
  var serverMode: Boolean by property(false)

  @get:OptionTag("SHMEM_ADDRESS")
  var shmemAddress: String? by string("javadebug")

  @get:OptionTag("HOST")
  var host: String? by string("localhost")

  @get:OptionTag("PORT")
  var port: String? by string("5005")

  @get:OptionTag("AUTO_RESTART")
  var autoRestart: Boolean by property(false)
}
