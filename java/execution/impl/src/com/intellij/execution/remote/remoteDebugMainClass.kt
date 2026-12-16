// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.remote

import com.intellij.openapi.util.Key
import org.jetbrains.annotations.ApiStatus

/**
 * The qualified name of the main class of the program that a [RemoteConfiguration] attaches to.
 *
 * A starter that launches the program and then attaches to it puts the name in the user data of the configuration.
 * The DAP server does this for a launch. A plugin that needs the program reads it, as the Spring Debugger does.
 * The remote configuration of a user has no main class.
 */
@ApiStatus.Internal
val REMOTE_DEBUG_MAIN_CLASS: Key<String> = Key.create("REMOTE_DEBUG_MAIN_CLASS")
