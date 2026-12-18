// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.configurations.LocatableRunConfigurationOptions
import com.intellij.openapi.components.BaseState
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.OptionTag
import com.intellij.util.xmlb.annotations.Property
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection

/**
 * The persisted state of [ShRunConfiguration]. The option names keep the XML format of the former
 * hand-written externalization, so older IDE versions read the same files.
 *
 * Each `INDEPENDENT_*` option tells if the matching path option holds the original spelling of the user.
 * When it is `false`, the getter of [ShRunConfiguration] converts the stored system-independent path
 * back to the system-dependent form.
 */
class ShRunConfigurationOptions : LocatableRunConfigurationOptions() {
  @get:OptionTag("SCRIPT_TEXT")
  var scriptText: String? by string()

  @get:OptionTag("INDEPENDENT_SCRIPT_PATH")
  var independentScriptPath: Boolean by property(false)

  @get:OptionTag("SCRIPT_PATH")
  var scriptPath: String? by string()

  @get:OptionTag("SCRIPT_OPTIONS")
  var scriptOptions: String? by string()

  @get:OptionTag("INDEPENDENT_SCRIPT_WORKING_DIRECTORY")
  var independentScriptWorkingDirectory: Boolean by property(false)

  @get:OptionTag("SCRIPT_WORKING_DIRECTORY")
  var scriptWorkingDirectory: String? by string()

  @get:OptionTag("INDEPENDENT_INTERPRETER_PATH")
  var independentInterpreterPath: Boolean by property(false)

  @get:OptionTag("INTERPRETER_PATH")
  var interpreterPath: String? by string()

  @get:OptionTag("INTERPRETER_OPTIONS")
  var interpreterOptions: String? by string()

  @get:OptionTag("EXECUTE_IN_TERMINAL")
  var executeInTerminal: Boolean by property(true)

  @get:OptionTag("EXECUTE_SCRIPT_FILE")
  var executeScriptFile: Boolean by property(true)

  @get:OptionTag("SCRIPT_TEXT_SHELL")
  var scriptTextShell: String? by string()

  @get:OptionTag("MARKDOWN_CODE_BLOCK")
  var markdownCodeBlock: Boolean by property(false)

  @get:Property(surroundWithTag = false)
  var envs: ShEnvironmentVariablesOptions by property(ShEnvironmentVariablesOptions())
}

/** The `<envs>` element in the format of [com.intellij.execution.configuration.EnvironmentVariablesData]. */
@Tag("envs")
class ShEnvironmentVariablesOptions : BaseState() {
  @get:Attribute("pass-parent-envs")
  var passParentEnvs: Boolean by property(true)

  @get:Property(surroundWithTag = false)
  @get:XCollection
  var envs: MutableList<ShEnvironmentVariable> by list()
}

@Tag("env")
class ShEnvironmentVariable() : BaseState() {
  constructor(name: String, value: String) : this() {
    this.name = name
    this.value = value
  }

  @get:Attribute
  var name: String? by string()

  @get:Attribute
  var value: String? by string()
}
