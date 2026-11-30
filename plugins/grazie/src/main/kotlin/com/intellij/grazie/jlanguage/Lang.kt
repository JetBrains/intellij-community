// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.grazie.jlanguage

import ai.grazie.nlp.langs.LanguageISO
import ai.grazie.nlp.langs.LanguageWithVariant
import ai.grazie.spell.utils.DictionaryResources.transformSwissGermanDic
import ai.grazie.spell.utils.DictionaryResources.transformSwissGermanTrigrams
import com.intellij.grazie.GrazieDynamic
import com.intellij.grazie.GrazieDynamic.dynamicFolder
import com.intellij.grazie.GrazieScope
import com.intellij.grazie.remote.GrazieRemote
import com.intellij.grazie.remote.HunspellDescriptor
import com.intellij.grazie.remote.LanguageToolDescriptor
import com.intellij.grazie.remote.RemoteLangDescriptor
import com.intellij.grazie.spellcheck.engine.GrazieSpellCheckerEngine
import com.intellij.grazie.spellcheck.hunspell.HunspellDictionary
import com.intellij.grazie.utils.runWithCheckCanceledOrKnownSlow
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.util.runWithCheckCanceled
import com.intellij.openapi.util.NlsSafe
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import org.jetbrains.annotations.NonNls
import org.languagetool.JLanguageTool
import org.languagetool.Language
import org.languagetool.language.English
import org.languagetool.noop.NoopChunker

@Suppress("NonAsciiCharacters", "ANNOTATION_WILL_BE_APPLIED_ALSO_TO_PROPERTY_OR_FIELD")
enum class Lang(val displayName: String, val className: String, val iso: LanguageISO, @NlsSafe val nativeName: String, @NonNls val variant: String? = null) {
  BRITISH_ENGLISH("English (GB)", "BritishEnglish", LanguageISO.EN, "English (Great Britain)"),
  AMERICAN_ENGLISH("English (US)", "AmericanEnglish", LanguageISO.EN, "English (USA)"),
  CANADIAN_ENGLISH("English (Canadian)", "CanadianEnglish", LanguageISO.EN, "English (Canada)"),
  AUSTRALIAN_ENGLISH("English (Australian)", "AustralianEnglish", LanguageISO.EN, "English (Australia)"),
  ARABIC("Arabic", "Arabic", LanguageISO.AR, "العربيةُ"),
  ASTURIAN("Asturian", "Asturian", LanguageISO.AST, "Asturianu"),
  BELARUSIAN("Belarusian", "Belarusian", LanguageISO.BE, "Беларуская"),
  BRETON("Breton", "Breton", LanguageISO.BR, "Brezhoneg"),
  CATALAN("Catalan", "Catalan", LanguageISO.CA, "Català"),
  VALENCIAN_CATALAN("Catalan (Valencian)", "ValencianCatalan", LanguageISO.CA, "Català (Valencià)"),
  DANISH("Danish", "Danish", LanguageISO.DA, "Dansk"),
  GERMANY_GERMAN("German (Germany)", "GermanyGerman", LanguageISO.DE, "Deutsch (Deutschland)"),
  AUSTRIAN_GERMAN("German (Austria)", "AustrianGerman", LanguageISO.DE, "Deutsch (Österreich)"),
  SWISS_GERMAN("German (Switzerland)", "SwissGerman", LanguageISO.DE, "Deutsch (Die Schweiz)", "CH"),
  GREEK("Greek", "Greek", LanguageISO.EL, "Ελληνικά"),
  ESPERANTO("Esperanto", "Esperanto", LanguageISO.EO, "Esperanto"),
  SPANISH("Spanish", "Spanish", LanguageISO.ES, "Español"),
  PERSIAN("Persian", "Persian", LanguageISO.FA, "فارسی"),
  FRENCH("French", "French", LanguageISO.FR, "Français"),
  IRISH("Irish", "Irish", LanguageISO.GA, "Gaeilge"),
  GALICIAN("Galician", "Galician", LanguageISO.GL, "Galego"),
  ITALIAN("Italian", "Italian", LanguageISO.IT, "Italiano"),
  JAPANESE("Japanese", "Japanese", LanguageISO.JA, "日本語"),
  KHMER("Khmer", "Khmer", LanguageISO.KM, "ភាសាខ្មែរ"),
  DUTCH("Dutch", "Dutch", LanguageISO.NL, "Nederlands"),
  POLISH("Polish", "Polish", LanguageISO.PL, "Polski"),
  PORTUGAL_PORTUGUESE("Portuguese (Portugal)", "PortugalPortuguese", LanguageISO.PT, "Português (Portugal)"),
  BRAZILIAN_PORTUGUESE("Portuguese (Brazil)", "BrazilianPortuguese", LanguageISO.PT, "Português (Brasil)"),
  ANGOLA_PORTUGUESE("Portuguese (Angola)", "AngolaPortuguese", LanguageISO.PT, "Português (Angola)"),
  MOZAMBIQUE_PORTUGUESE("Portuguese (Mozambique)", "MozambiquePortuguese", LanguageISO.PT, "Português (Moçambique)"),
  ROMANIAN("Romanian", "Romanian", LanguageISO.RO, "Română"),
  RUSSIAN("Russian", "Russian", LanguageISO.RU, "Русский"),
  SLOVAK("Slovak", "Slovak", LanguageISO.SK, "Slovenčina"),
  SLOVENIAN("Slovenian", "Slovenian", LanguageISO.SL, "Slovenščina"),
  SWEDISH("Swedish", "Swedish", LanguageISO.SV, "Svenska"),
  TAMIL("Tamil", "Tamil", LanguageISO.TA, "தமிழ்"),
  TAGALOG("Tagalog", "Tagalog", LanguageISO.TL, "Tagalog"),
  UKRAINIAN("Ukrainian", "Ukrainian", LanguageISO.UK, "Українська"),
  CHINESE("Chinese", "Chinese", LanguageISO.ZH, "中文");

  companion object {
    fun sortedValues(): List<Lang> = entries.sortedBy(Lang::nativeName)

    // the chunker can be very memory-, disk- and CPU-expensive
    internal fun shouldDisableChunker(language: Language): Boolean = language is English
  }

  val ltRemote: LanguageToolDescriptor?
    get() = LanguageToolDescriptor.entries.find { it.iso == iso }

  val hunspellRemote: HunspellDescriptor?
    get() = HunspellDescriptor.entries.find { it.iso == iso }

  @Volatile
  private var _dictionary: HunspellDictionary? = null

  private var dictionaryLoad: Deferred<HunspellDictionary>? = null
  private val dictionaryLock = Any()
  val dictionary: HunspellDictionary?
    get() {
      if (isEnglish()) return GrazieSpellCheckerEngine.enDictionary

      val loaded = _dictionary
      if (loaded != null) return loaded

      val descriptor = hunspellRemote ?: return null
      val dicPath = dynamicFolder.resolve(descriptor.file).toString()
      if (!HunspellDictionary.isHunspell(dicPath)) return null

      val load = startLoading(dicPath)
      return runWithCheckCanceledOrKnownSlow("IJPL-263414") { load.await() }
    }

  private fun startLoading(dicPath: String): Deferred<HunspellDictionary> {
    synchronized(dictionaryLock) {
      val started = dictionaryLoad
      if (started != null) return started

      val load = GrazieScope.coroutineScope().async { loadDictionary(dicPath) }
      dictionaryLoad = load

      load.invokeOnCompletion { cause ->
        if (cause != null) {
          synchronized(dictionaryLock) {
            if (dictionaryLoad === load) dictionaryLoad = null
          }
        }
      }
      return load
    }
  }

  private fun loadDictionary(dicPath: String): HunspellDictionary {
    val dictionary = if (this == SWISS_GERMAN) createSwissDictionary(dicPath) else HunspellDictionary(dicPath, language = iso)
    _dictionary = dictionary
    return dictionary
  }

  val withVariant: LanguageWithVariant?
    get() {
      val language = ai.grazie.nlp.langs.Language.entries.find { it.iso == this.iso } ?: return null
      return LanguageWithVariant(language, this.variant)
    }

  val remoteDescriptors: List<RemoteLangDescriptor>
    get() = listOfNotNull(ltRemote, hunspellRemote)

  val size: Int
    get() = (LanguageToolDescriptor.entries.find { it.iso == iso }?.size ?: 0) +
            (HunspellDescriptor.entries.find { it.iso == iso }?.size ?: 0)

  val shortDisplayName: String
    get() {
      if (iso == LanguageISO.DE) return "German"
      if (iso == LanguageISO.EN) return "English"
      if (iso == LanguageISO.PT) return "Portuguese"
      return displayName
    }

  @Volatile
  private var _jLanguage: Language? = null
  private val lock = Any()
  val jLanguage: Language?
    get() {
      if (_jLanguage != null) return _jLanguage

      val app = ApplicationManager.getApplication()
      if (app.isDispatchThread || !app.isReadAccessAllowed) {
        return _jLanguage ?: loadJLanguage()
      }
      return runWithCheckCanceled { _jLanguage ?: loadJLanguage() }
    }

  private fun loadJLanguage(): Language? {
    if (_jLanguage != null) return _jLanguage
    synchronized(lock) {
      if (_jLanguage != null) return _jLanguage
      JLanguageTool.useCustomPasswordAuthenticator(false)
      GrazieDynamic.loadLang(this)?.also {
        if (shouldDisableChunker(it)) {
          it.chunker = NoopChunker()
        }
        it.disambiguator = LazyCachingConcurrentDisambiguator(it)
        _jLanguage = it
      }
    }
    return _jLanguage
  }

  fun isAvailable() = GrazieRemote.isAvailableLocally(this)

  fun isEnglish() = iso == LanguageISO.EN

  fun equalsTo(language: ai.grazie.nlp.langs.Language) = iso == language.iso

  override fun toString() = displayName
}

private fun createSwissDictionary(path: String): HunspellDictionary {
  val (dic, aff, trigrams, replacingRules) = HunspellDictionary.getHunspellBundle(path)
  return HunspellDictionary(
    transformSwissGermanDic(dic.readText()),
    aff.readText(),
    transformSwissGermanTrigrams(trigrams.readLines()),
    path,
    LanguageISO.DE,
    replacingRules?.readText()
  )
}
