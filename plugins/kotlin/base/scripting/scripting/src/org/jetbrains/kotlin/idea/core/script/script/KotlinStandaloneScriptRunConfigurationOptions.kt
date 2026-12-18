// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.core.script.script

import com.intellij.execution.application.JvmMainMethodRunConfigurationOptions
import com.intellij.util.xmlb.annotations.OptionTag

/**
 * The persisted state of [KotlinStandaloneScriptRunConfiguration]. The option name keeps the XML format
 * of the former hand-written externalization, so older IDE versions read the same files.
 */
class KotlinStandaloneScriptRunConfigurationOptions : JvmMainMethodRunConfigurationOptions() {
    @get:OptionTag("filePath")
    var filePath: String? by string()
}
