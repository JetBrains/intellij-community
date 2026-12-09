package com.intellij.grazie.config.migration

import com.intellij.grazie.GrazieConfig
import com.intellij.grazie.GrazieConfig.Companion.ltOxfordRules
import com.intellij.grazie.GrazieTestFixture
import com.intellij.grazie.jlanguage.Lang
import com.intellij.grazie.utils.TextStyleDomain
import com.intellij.openapi.Disposable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ConfigMigrationTest {

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    GrazieTestFixture.maskSaxParserFactory(disposable)
  }

  @Test
  fun `test global LT id migration`() {
    val before = GrazieConfig.State(
      enabledLanguages = setOf(Lang.AMERICAN_ENGLISH, Lang.GERMANY_GERMAN),
      userEnabledRules = setOf("PUNCTUATION_PARAGRAPH_END", "ENTSCHEIDEN_ENTSCHEIDEND_SPELLING_RULE", "InvalidRuleId"),
      userDisabledRules = setOf("COMMA_WHICH", "Some.Other")
    )
    val after = GrazieConfig.migrateLTRuleIds(before)
    assertThat(after.userEnabledRules).containsExactlyInAnyOrder(
      "LanguageTool.EN.PUNCTUATION_PARAGRAPH_END",
      "LanguageTool.DE.PUNCTUATION_PARAGRAPH_END", "LanguageTool.DE.ENTSCHEIDEN_ENTSCHEIDEND_SPELLING_RULE"
    )
    assertThat(after.userDisabledRules).containsExactlyInAnyOrder("LanguageTool.EN.COMMA_WHICH", "Some.Other")
  }

  @Test
  fun `test disabled oxford rules after migration`() {
    val before = TextStyleDomain.entries.fold(GrazieConfig.State()) { acc, domain ->
      if (domain == TextStyleDomain.Other) {
        acc.copy(userDisabledRules = ltOxfordRules)
      } else {
        acc.withDomainDisabledRules(domain, ltOxfordRules)
      }
    }
    val after = GrazieConfig.migrateOxfordRuleIds(before)

    TextStyleDomain.entries.forEach { domain ->
      if (domain == TextStyleDomain.Other) {
        assertThat(after.userDisabledRules).isEmpty()
        assertThat(after.userEnabledRules).isEmpty()
      } else {
        assertThat(after.domainDisabledRules[domain]!!).isEmpty()
        assertThat(after.domainEnabledRules[domain]).isNullOrEmpty()
      }
    }
  }

  @Test
  fun `test non-disabled oxford rules are disabled after migration`() {
    val before = GrazieConfig.State()
    val after = GrazieConfig.migrateOxfordRuleIds(before)

    TextStyleDomain.entries.forEach { domain ->
      if (domain == TextStyleDomain.Other) {
        assertThat(after.userDisabledRules).isEmpty()
        assertThat(after.userEnabledRules).isEmpty()
      } else {
        assertThat(after.domainDisabledRules[domain]!!).isEmpty()
        assertThat(after.domainEnabledRules[domain]).isNullOrEmpty()
      }
    }
  }

  @Test
  fun `test non-disabled oxford rules are migrated if useOxfordSpelling is true`() {
    val before = TextStyleDomain.entries.fold(GrazieConfig.State(useOxfordSpelling = true)) { acc, domain ->
      if (domain == TextStyleDomain.Other) {
        acc.copy(userDisabledRules = setOf("LanguageTool.EN.OXFORD_SPELLING_Z_NOT_S"))
      } else {
        acc.withDomainDisabledRules(domain, setOf("LanguageTool.EN.OXFORD_SPELLING_Z_NOT_S"))
      }
    }
    val after = GrazieConfig.migrateOxfordRuleIds(before)

    TextStyleDomain.entries.forEach { domain ->
      if (domain == TextStyleDomain.Other) {
        assertThat(after.userDisabledRules).isEmpty()
        assertThat(after.userEnabledRules).containsAll(setOf("LanguageTool.EN.OXFORD_SPELLING_GRAM"))
      } else {
        assertThat(after.domainDisabledRules[domain]!!).isEmpty()
        assertThat(after.domainEnabledRules[domain]!!).containsAll(setOf("LanguageTool.EN.OXFORD_SPELLING_GRAM"))
      }
    }
  }
}