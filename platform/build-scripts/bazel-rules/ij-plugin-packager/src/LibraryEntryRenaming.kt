package com.intellij.tools.build.bazel.ijPluginPackager

import java.nio.file.Path

/**
 * The rules from the `packed_deps_entry_renaming` attribute of `ij_plugin_module` for the library JARs of one module.
 * A rule renames an entry of a group of JARs, or skips it.
 * A rule with a source path that ends with `/` skips each entry under that directory.
 */
internal class LibraryEntryRenaming(private val moduleName: String) {
  private val rules = ArrayList<Rule>()
  private val rulesByJar = HashMap<Path, HashMap<String, Rule>>()
  private val directoryRulesByJar = HashMap<Path, ArrayList<Rule>>()

  /**
   * Adds a rule that gives the entry [sourcePath] of [jars] the path [targetPath], or skips it if [targetPath] is `null`.
   * If [sourcePath] ends with `/`, the rule skips each entry under that directory, and [targetPath] must be `null`.
   */
  fun addRule(sourcePath: String, targetPath: String?, jars: List<Path>) {
    val rule = Rule(sourcePath, targetPath, jars)
    if (rule.isDirectory && targetPath != null) {
      throw IjPluginPackagingException(
        "'packed_deps_entry_renaming' of '$moduleName' renames the directory '$sourcePath'; a directory can only be skipped"
      )
    }
    rules.add(rule)
    for (jar in jars) {
      val entryRules = rulesByJar.getOrPut(jar) { HashMap() }
      val directoryRules = directoryRulesByJar.getOrPut(jar) { ArrayList() }
      val conflictingPath = when {
        entryRules.containsKey(sourcePath) -> sourcePath
        rule.isDirectory -> {
          entryRules.keys.firstOrNull { it.startsWith(sourcePath) }
          ?: directoryRules.firstOrNull { it.sourcePath.startsWith(sourcePath) || sourcePath.startsWith(it.sourcePath) }?.sourcePath
        }
        else -> directoryRules.firstOrNull { sourcePath.startsWith(it.sourcePath) }?.sourcePath
      }
      if (conflictingPath != null) {
        val paths = if (conflictingPath == sourcePath) "'$sourcePath'" else "'$conflictingPath' and '$sourcePath'"
        throw IjPluginPackagingException("Two rules in 'packed_deps_entry_renaming' of '$moduleName' rename or skip $paths in $jar")
      }
      if (rule.isDirectory) {
        directoryRules.add(rule)
      }
      else {
        entryRules.put(sourcePath, rule)
      }
    }
  }

  /** Returns the path of the entry [sourcePath] of [jar] in the output JAR, or `null` if the entry is skipped. */
  fun entryPath(jar: Path, sourcePath: String): String? {
    val rule = rulesByJar.get(jar)?.get(sourcePath)
               ?: directoryRulesByJar.get(jar)?.firstOrNull { sourcePath.startsWith(it.sourcePath) }
               ?: return sourcePath
    rule.applied = true
    return rule.targetPath
  }

  /** Reports an error if a rule names an entry that none of its JARs contains. */
  fun checkAllRulesApplied() {
    val notApplied = rules.filter { !it.applied }
    if (notApplied.isNotEmpty()) {
      throw IjPluginPackagingException(
        "'packed_deps_entry_renaming' of '$moduleName' specifies entries that are not found in the JARs: " +
        notApplied.joinToString { "'${it.sourcePath}' in ${it.jars.joinToString()}" }
      )
    }
  }

  private class Rule(
    val sourcePath: String,
    val targetPath: String?,
    val jars: List<Path>,
  ) {
    val isDirectory: Boolean
      get() = sourcePath.endsWith('/')

    var applied: Boolean = false
  }
}
