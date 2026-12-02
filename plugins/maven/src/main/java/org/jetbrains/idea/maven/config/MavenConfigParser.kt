package org.jetbrains.idea.maven.config

import com.intellij.platform.eel.fs.EelFiles
import com.intellij.util.execution.ParametersListUtil
import org.apache.commons.cli.DefaultParser
import org.apache.commons.cli.Option
import org.apache.commons.cli.Options
import org.jetbrains.idea.maven.model.MavenConstants
import org.jetbrains.idea.maven.utils.MavenLog
import java.nio.charset.Charset
import java.nio.file.Path
import kotlin.io.path.isRegularFile

object MavenConfigParser {
  @JvmStatic
  fun parse(baseDir: String): MavenConfig? {
    val configFile = Path.of(baseDir, MavenConstants.MAVEN_CONFIG_RELATIVE_PATH)
    if (!configFile.isRegularFile()) return null

    try {
      val content = EelFiles.readString(configFile, Charset.defaultCharset())
      if (content.isBlank()) return null

      return parseArguments(ParametersListUtil.parse(content), baseDir)
    } catch (e: Exception) {
      MavenLog.LOG.error("Error parsing maven config at $configFile", e)
    }
    return null
  }

  /**
   * Parses [arguments] as the command-line arguments of a Maven build in [baseDir].
   * The result holds the options of [MavenConfigSettings] and the `-D` properties.
   * The parser skips each other argument, for example a goal or an option that [MavenConfigSettings] does not have.
   *
   * @throws org.apache.commons.cli.ParseException when an option of [MavenConfigSettings] has no value.
   */
  @JvmStatic
  fun parseArguments(arguments: List<String>, baseDir: String): MavenConfig {
    val (javaTokens, mavenTokens) = arguments.partition { it.startsWith("-D") }
    return MavenConfig(parseOptions(mavenTokens), extractJavaProperties(javaTokens), baseDir)
  }

  private fun parseOptions(tokens: List<String>): Map<String, Option> {
    val options = Options().apply {
      MavenConfigSettings.entries.forEach { addOption(it.toOption()) }
    }

    val result = HashMap<String, Option>()
    // Maven reads no option after "--".
    var remainingTokens = tokens.takeWhile { it != "--" }
    while (remainingTokens.isNotEmpty()) {
      // The parser stops at the first argument that is not a known option. It returns that argument and each argument after it.
      val commandLine = DefaultParser().parse(options, remainingTokens.toTypedArray(), true)
      commandLine.options.associateByTo(result) { it.opt }
      remainingTokens = commandLine.argList.drop(1)
    }
    return result
  }

  private fun extractJavaProperties(javaTokens: List<String>): Map<String, String> {
    return javaTokens.associate { token ->
      val pairString = token.removePrefix("-D")
      val eqIndex = pairString.indexOf('=')

      if (eqIndex == -1) {
        pairString to ""
      } else {
        val key = pairString.substring(0, eqIndex)
        val value = pairString.substring(eqIndex + 1)
        key to value.trim('\'', '"')
      }
    }
  }
}
