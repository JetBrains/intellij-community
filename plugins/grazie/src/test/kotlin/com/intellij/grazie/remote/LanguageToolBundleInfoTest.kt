package com.intellij.grazie.remote

import ai.grazie.rules.toolkit.LanguageToolkit
import com.intellij.grazie.GrazieConfig
import com.intellij.grazie.GraziePlugin
import com.intellij.grazie.ide.ui.configurable.StyleConfigurable
import com.intellij.grazie.ide.ui.grammar.tabs.rules.component.allRules
import com.intellij.grazie.jlanguage.Lang
import com.intellij.grazie.spellcheck.SpellingRule
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.TeamCityLogger
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.util.SortedSet
import kotlin.time.Duration.Companion.minutes

private const val LANGUAGE_TOOL_VERSION = "6.8.28"

private const val MESSAGE = """
  Please update "grazie_rule_long_ids.txt" in "ssh://git@git.jetbrains.team/apm/metadata.git",
  path "dictionary-generation/src/main/resources/grazie_rule_long_ids.txt",
  and in "community/plugins/grazie/src/test/testResources/grazie_rule_long_ids.txt".
  Missing rule IDs:
""".trimIndent()

@TestApplication
class LanguageToolBundleInfoTest {
  private val bundleInfo by bundleInfoFixture()

  /**
   * Test basically doing the same stuff as [com.jetbrains.resharper.external.services.grazie.resources.GrazieResourceBuilder]
   * If it fails with "some-LANG-id" is not a language code known to LanguageTool.", you should add the new language class to
   * the [com.intellij.grazie.remote.LanguageToolDescriptor]
   */
  @Test
  fun `check that all languages are loaded correctly`() {
    // Do not run this test on build server, since artifact downloading will produce flaky failures
    assumeTrue(!TeamCityLogger.isUnderTC, "Must not be run under TeamCity")
    downloadLanguages()
    allRules()
  }

  @Test
  fun `rule ids are in the FUS dictionary`() {
    val dictionary = javaClass.getResource("/grazie_rule_long_ids.txt")!!.readText().lines().toHashSet()
    if (TeamCityLogger.isUnderTC) {
      enableAvailableLanguages()
      @Suppress("SimplifyBooleanWithConstants", "KotlinConstantConditions")
      assumeFalse(
        GraziePlugin.LanguageTool.version == LANGUAGE_TOOL_VERSION && missingRuleIds(dictionary).isEmpty(),
        "The LanguageTool version and the rule IDs of the bundled languages match the FUS dictionary"
      )
    }
    downloadLanguages()
    val missing = missingRuleIds(dictionary)
    assertTrue(missing.isEmpty(), "$MESSAGE\n${missing.joinToString("\n")}")
    assertEquals(
      GraziePlugin.LanguageTool.version,
      LANGUAGE_TOOL_VERSION,
      "Set LANGUAGE_TOOL_VERSION to the LanguageTool version of the updated FUS dictionary"
    )
  }

  @Test
  fun `verify hardcoded checksums are valid`() {
    bundleInfo.assertChecksums("In case language tool was updated, please update checksums in LanguageToolDescriptor.kt") {
      it.ltRemote
    }
  }

  private fun downloadLanguages() {
    for (lang in Lang.entries) {
      if (lang.ltRemote != null && lang.jLanguage == null) {
        val downloaded = timeoutRunBlocking(timeout = 5.minutes, context = Dispatchers.EDT) { GrazieRemote.downloadWithoutLicenseCheck(lang) }
        assertTrue(downloaded, "Cannot download the language pack of ${lang.displayName}")
      }
    }
    enableAvailableLanguages()
  }

  private fun enableAvailableLanguages() {
    GrazieConfig.update { state -> state.copy(enabledLanguages = Lang.entries.filterTo(HashSet()) { it.jLanguage != null }) }
  }

  private fun missingRuleIds(dictionary: Set<String>): SortedSet<String> {
    val grazieRules = StyleConfigurable.ruleEngineLanguages.flatMap { LanguageToolkit.forLanguage(it).publishedRules() }
    val ids = buildList {
      allRules().values.flatten().mapTo(this) { it.globalId }
      grazieRules.mapTo(this) { it.globalId() }
      add(SpellingRule.globalId)
    }
    return ids.filterTo(sortedSetOf()) { it !in dictionary && !it.startsWith("Bundled.Yaml.") && ".MLEC." !in it }
  }
}
