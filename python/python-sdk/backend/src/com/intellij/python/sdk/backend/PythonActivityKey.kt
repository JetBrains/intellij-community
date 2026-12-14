// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.backend

import com.intellij.platform.backend.observation.ActivityKey
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * Marks the Python work that configures a project: the automatic interpreter setup and the interpreter updates.
 * `Observation.awaitConfiguration` waits for it, so the headless warmup and `inspect.sh` see the configured interpreter.
 */
@ApiStatus.Internal
object PythonActivityKey : ActivityKey {
  override val presentableName: @Nls String
    get() = PySdkBundle.message("python.activity.key.name")
}
