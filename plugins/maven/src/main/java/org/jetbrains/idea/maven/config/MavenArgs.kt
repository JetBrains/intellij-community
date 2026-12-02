// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.config

import com.intellij.openapi.externalSystem.util.environment.Environment
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.util.execution.ParametersListUtil
import org.apache.commons.cli.ParseException
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.idea.maven.utils.MavenLog
import java.nio.file.Path

/**
 * The `MAVEN_ARGS` environment variable.
 * The `mvn` script of Maven 3.9.0 and later puts the arguments of this variable before the command-line arguments.
 */
@ApiStatus.Internal
object MavenArgs {
  const val VARIABLE_NAME: String = "MAVEN_ARGS"

  private const val FIRST_MAVEN_VERSION = "3.9.0"

  /** Returns true when the `mvn` script of [mavenVersion] reads the variable. */
  @JvmStatic
  fun isSupportedBy(mavenVersion: String?): Boolean {
    return mavenVersion != null && StringUtil.compareVersionNumbers(mavenVersion, FIRST_MAVEN_VERSION) >= 0
  }

  /** Splits [value] of the variable into arguments. A quote keeps the spaces of an argument. */
  @JvmStatic
  fun split(value: String?): List<String> {
    return if (value.isNullOrBlank()) emptyList() else ParametersListUtil.parse(value)
  }

  /**
   * Returns the options that a local Maven reads from the variable for a build in [baseDir].
   * Returns null when the variable gives no option:
   * - The IDE environment does not set the variable.
   * - [baseDir] is not on the local machine. The IDE environment does not apply to a remote machine.
   * - The Maven version does not read the variable.
   * - The variable holds no option of [MavenConfigSettings] and no `-D` property, or an option has no value.
   *
   * @param mavenVersion gives the version of the Maven that runs the build.
   */
  @JvmStatic
  fun readConfig(baseDir: String, mavenVersion: () -> String?): MavenConfig? {
    val arguments = split(Environment.getVariable(VARIABLE_NAME))
    if (arguments.isEmpty()) return null
    if (Path.of(baseDir).getEelDescriptor() != LocalEelDescriptor) return null
    if (!isSupportedBy(mavenVersion())) return null
    try {
      return MavenConfigParser.parseArguments(arguments, baseDir).takeUnless { it.isEmpty && it.javaProperties.isEmpty() }
    }
    catch (e: ParseException) {
      // The value can hold a password, so the log gets only the message of the parser.
      MavenLog.LOG.warn("Cannot parse the $VARIABLE_NAME environment variable: ${e.message}")
      return null
    }
  }
}
