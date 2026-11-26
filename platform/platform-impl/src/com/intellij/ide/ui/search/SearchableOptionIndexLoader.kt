// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "ReplaceGetOrSet")

package com.intellij.ide.ui.search

import com.intellij.BundleBase.replaceMnemonicAmpersand
import com.intellij.DynamicBundle
import com.intellij.IntelliJResourceBundle
import com.intellij._doResolveBundle
import com.intellij.ide.plugins.ContentModuleDescriptor
import com.intellij.ide.plugins.PluginManagerCore.getPluginSet
import com.intellij.ide.plugins.cl.PluginAwareClassLoader
import com.intellij.ide.ui.search.SearchableOptionsRegistrar.AdditionalLocationProvider
import com.intellij.l10n.LocalizationUtil
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.JDOMUtil
import com.intellij.util.ResourceUtil
import com.intellij.util.lang.UrlClassLoader
import com.intellij.util.xml.dom.XmlElement
import com.intellij.util.xml.dom.readXmlAsModel
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeToSequence
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.VisibleForTesting
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.MissingResourceException
import java.util.ResourceBundle
import java.util.concurrent.CancellationException
import java.util.function.Predicate
import java.util.stream.Stream

private val LOG = logger<MySearchableOptionProcessor>()

internal class MySearchableOptionProcessor(private val stopWords: Set<String>) : SearchableOptionProcessor() {
  private val cache = HashSet<String>()
  @JvmField val storage: MutableMap<String, LongArray> = HashMap()
  @JvmField val identifierTable: IndexedCharsInterner = IndexedCharsInterner()

  /**
   * The packed options of the searchable options files of the plugins, see [putIndexedOption].
   * It has no options of [SearchableOptionContributor] extensions and no synonyms.
   */
  @JvmField val indexedOptions: LongOpenHashSet = LongOpenHashSet()

  override fun addOptions(
    text: String,
    path: String?,
    hit: String?,
    configurableId: String,
    configurableDisplayName: String?,
    applyStemming: Boolean,
  ) {
    cache.clear()
    if (applyStemming) {
      collectProcessedWords(text, cache, stopWords)
    }
    else {
      collectProcessedWordsWithoutStemming(text, cache, stopWords)
    }
    putOptionWithHelpId(words = cache, id = configurableId, groupName = configurableDisplayName, hit = hit, path = path)
  }

  fun computeHighlightOptionToSynonym(): Map<Pair<String, String>, MutableSet<String>> {
    processSearchableOptions(processor = this)
    return loadSynonyms()
  }

  private fun loadSynonyms(): Map<Pair<String, String>, MutableSet<String>> {
    val result = HashMap<Pair<String, String>, MutableSet<String>>()
    val root = JDOMUtil.load(ResourceUtil.getResourceAsStream(SearchableOptionsRegistrar::class.java.classLoader, "search", "synonyms.xml"))
    val cache = HashSet<String>()
    for (configurable in root.getChildren("configurable")) {
      val id = configurable.getAttributeValue("id") ?: continue
      val groupName = configurable.getAttributeValue("configurable_name")
      val synonyms = configurable.getChildren("synonym")
      for (synonymElement in synonyms) {
        val synonym = synonymElement.textNormalize ?: continue
        cache.clear()
        collectProcessedWords(synonym, cache, stopWords)
        putOptionWithHelpId(words = cache, id = id, groupName = groupName, hit = synonym, path = null)
      }

      for (optionElement in configurable.getChildren("option")) {
        val option = optionElement.getAttributeValue("name")
        val list = optionElement.getChildren("synonym")
        for (synonymElement in list) {
          val synonym = synonymElement.textNormalize ?: continue
          cache.clear()
          collectProcessedWords(synonym, cache, stopWords)
          putOptionWithHelpId(words = cache, id = id, groupName = groupName, hit = synonym, path = null)
          result.computeIfAbsent(Pair(option, id)) { HashSet() }.add(synonym)
        }
      }
    }
    return result
  }

  /**
   * Adds an option of a searchable options file of a plugin, and keeps it in [indexedOptions].
   */
  internal fun putIndexedOption(words: Iterable<String>, id: String, groupName: String?, hit: String?, path: String?) {
    if (putOptionWithHelpId(words = words, id = id, groupName = groupName, hit = hit, path = path)) {
      indexedOptions.add(packSearchableOptions(id = id, hit = hit, path = path, groupName = groupName, identifierTable = identifierTable))
    }
  }

  /**
   * Adds the option to the word index for each of [words].
   *
   * @return `true` when the word index got the option for at least one word.
   */
  internal fun putOptionWithHelpId(words: Iterable<String>, id: String, groupName: String?, hit: String?, path: String?): Boolean {
    var isAdded = false
    for (word in words) {
      if (stopWords.contains(word)) {
        continue
      }

      val stopWord = PorterStemmerUtil.stem(word)
      if (stopWord == null || stopWords.contains(stopWord)) {
        continue
      }

      val configs = storage.get(word)
      val packed = packSearchableOptions(id = id, hit = hit, path = path, groupName = groupName, identifierTable = identifierTable)
      if (configs == null) {
        storage.put(word, longArrayOf(packed))
      }
      else if (!configs.contains(packed)) {
        storage.put(word, configs + packed)
      }
      isAdded = true
    }
    return isAdded
  }
}

@Serializable
@Internal
data class ConfigurableEntry(
  @JvmField val id: String,
  @JvmField val name: String,
  @JvmField val entries: MutableList<SearchableOptionEntry> = mutableListOf(),
)

@Internal
val INDEX_ENTRY_REGEXP: Regex = Regex("""\|b\|([^|]+)\|k\|([^|]+)(?:\||\.{3})""")

private val LOCATION_EP_NAME = ExtensionPointName<AdditionalLocationProvider>("com.intellij.search.additionalOptionsLocation")

@Internal
@VisibleForTesting
fun getMessageByCoordinate(
  s: String,
  classLoader: ClassLoader,
  locale: Locale,
  forceLetters: Boolean = true,
  bundleClassLoaderLocator: BundleClassLoaderLocator = BundleClassLoaderLocator(),
): String? {
  // Detect at once whether the input is a "key-only" string produced by BundleBase
  val hasMarkers = INDEX_ENTRY_REGEXP.containsMatchIn(s)
  val matches = INDEX_ENTRY_REGEXP.findAll(s)

  var result: MutableList<String>? = null
  var first: String? = null
  for (match in matches) {
    val groups = match.groups
    val bundle = findBundle(
      classLoader = classLoader,
      locale = locale,
      bundlePath = groups[1]!!.value,
      bundleClassLoaderLocator = bundleClassLoaderLocator,
    ) ?: continue
    if (bundle !is IntelliJResourceBundle) {
      // todo we should fix resolveResourceBundleWithFallback and do not try to load bundle if we cannot find it in localization plugin
      LOG.debug { "Unexpected bundle type due to fallback: ${bundle.javaClass.name}" }
      continue
    }

    val messageKey = groups[2]!!.value
    val resolvedMessage = replaceMnemonicAmpersand(bundle.getMessageOrNull(messageKey)) ?: continue

    if (first == null) {
      first = resolvedMessage
    }
    else {
      if (result == null) {
        result = mutableListOf()
        result.add(first)
      }
      result.add(resolvedMessage)
    }
  }

  val parameterPlaceholder = "{0}"

  val message = if (result == null) {
    // When the input contained markers, only their resolved values represent the user-visible
    // text — falling back to the raw marker string would leak placeholder text. When it had
    // no markers (a plain hit), return the string as-is.
    first ?: if (hasMarkers) return null else s
  }
  else if (result.size == 2 && result[0].contains(parameterPlaceholder)) {
    result[0].replace(parameterPlaceholder, result[1])
  }
  else if (result.isNotEmpty() && result.last().contains(parameterPlaceholder)) {
    val lastResult = result.last().removeSubstringAndExtraSpaces(parameterPlaceholder)
    result.dropLast(1).joinToString(separator = "") + lastResult
  }
  else {
    result.joinToString(separator = "")
  }

  return if (message.contains(parameterPlaceholder)) {
    LOG.debug { "Resolved message contains a placeholder: key=$s, message=$message" }
    null
  }
  else if (forceLetters && message.none { it.isLetter() }) {
    LOG.debug { "Resolved message doesn't contain any letter: key=$s, message=$message" }
    null
  }
  else message
}

private fun String.removeSubstringAndExtraSpaces(substring: String): String = splitToSequence(substring).joinToString(separator = " ") { it.trim() }

private fun findBundle(
  classLoader: ClassLoader,
  locale: Locale,
  bundlePath: String,
  bundleClassLoaderLocator: BundleClassLoaderLocator,
): ResourceBundle? {
  try {
    return _doResolveBundle(loader = classLoader, locale = locale, pathToBundle = bundlePath)
  }
  catch (_: MissingResourceException) {
    if (classLoader is PluginAwareClassLoader) {
      return null
    }

    val bundleClassLoader = bundleClassLoaderLocator.find(bundlePath)
    if (bundleClassLoader == null || bundleClassLoader === classLoader) {
      return null
    }

    try {
      return _doResolveBundle(loader = bundleClassLoader, locale = locale, pathToBundle = bundlePath)
    }
    catch (_: MissingResourceException) {
      return null
    }
  }
}

/**
 * Finds the first class loader in [candidates] that has the `.properties` file of a bundle.
 * It does not call [ResourceBundle.getBundle], and it remembers the result for each bundle path.
 */
@Internal
@VisibleForTesting
class BundleClassLoaderLocator(
  private val candidates: () -> Sequence<ClassLoader> = ::enabledModuleClassLoaders,
) {
  private val classLoaders = HashMap<String, ClassLoader?>()

  fun find(bundlePath: String): ClassLoader? {
    if (classLoaders.containsKey(bundlePath)) {
      return classLoaders.get(bundlePath)
    }

    val resourceName = bundlePath.replace('.', '/') + ".properties"
    val result = candidates().firstOrNull { it.getResource(resourceName) != null }
    classLoaders.put(bundlePath, result)
    return result
  }
}

private fun enabledModuleClassLoaders(): Sequence<ClassLoader> = sequence {
  val visited = Collections.newSetFromMap(IdentityHashMap<ClassLoader, Boolean>())
  for (extension in DynamicBundle.LanguageBundleEP.EP_NAME.filterableLazySequence()) {
    visited.add(extension.pluginDescriptor.classLoader)
  }
  for (descriptor in getPluginSet().getEnabledModules()) {
    if (visited.add(descriptor.classLoader)) {
      yield(descriptor.classLoader)
    }
  }
}

private fun processSearchableOptions(processor: MySearchableOptionProcessor) {
  val xmlVisited = Collections.newSetFromMap(IdentityHashMap<ClassLoader, Boolean>())
  val serializer = ConfigurableEntry.serializer()
  val bundleClassLoaderLocator = BundleClassLoaderLocator()
  for (module in getPluginSet().getEnabledModules()) {
    val classLoader = module.pluginClassLoader
    if (classLoader !is UrlClassLoader) {
      continue
    }

    val classifier = if (module !is ContentModuleDescriptor) "p-${module.pluginId.idString}" else "m-${module.moduleId.name}"

    val fileName = "$classifier-${SearchableOptionsRegistrar.SEARCHABLE_OPTIONS_XML_NAME}.json"
    val data = classLoader.getResourceAsBytes(fileName, false)
    if (data != null) {
      val locale = LocalizationUtil.getLocaleOrNullForDefault()
      val localeSpecificLoader = LocalizationUtil.getPluginClassLoader()
      try {
        for (item in decodeFromJsonFormat(data, serializer)) {
          doRegisterIndex(
            item = item,
            classLoader = classLoader,
            locale = locale,
            processor = processor,
            localeSpecificLoader = localeSpecificLoader,
            bundleClassLoaderLocator = bundleClassLoaderLocator,
          )
        }
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Throwable) {
        throw RuntimeException("Can't parse searchable options $fileName for plugin ${module.pluginId}", e)
      }
      // if the data is found in JSON format, there's no need to search in XML
      continue
    }

    if (!xmlVisited.add(classLoader)) {
      continue
    }
    val xmlName = "${SearchableOptionsRegistrar.SEARCHABLE_OPTIONS_XML_NAME}.xml"
    classLoader.processResources("search", Predicate { it.endsWith(xmlName) }) { _, stream ->
      try {
        readInXml(root = readXmlAsModel(stream), processor)
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Throwable) {
        throw RuntimeException("Can't parse searchable options $fileName for plugin ${module.pluginId}", e)
      }
    }
  }

  // process additional locations
  val xmlName = "${SearchableOptionsRegistrar.SEARCHABLE_OPTIONS_XML_NAME}.xml"
  LOCATION_EP_NAME.forEachExtensionSafe { provider ->
    val additionalLocation = provider.additionalLocation ?: return@forEachExtensionSafe
    if (Files.isDirectory(additionalLocation)) {
      Files.list(additionalLocation).use { stream ->
        stream.forEach { file ->
          val fileName = file.fileName.toString()
          try {
            if (fileName.endsWith(xmlName)) {
              readInXml(root = readXmlAsModel(file), processor = processor)
            }
          }
          catch (e: CancellationException) {
            throw e
          }
          catch (e: Throwable) {
            throw RuntimeException("Can't parse searchable options $xmlName", e)
          }
        }
      }
    }
  }
}

private fun doRegisterIndex(
  item: ConfigurableEntry,
  classLoader: ClassLoader,
  locale: Locale?,
  processor: MySearchableOptionProcessor,
  localeSpecificLoader: ClassLoader?,
  bundleClassLoaderLocator: BundleClassLoaderLocator,
) {
  fun message(s: String, classLoader: ClassLoader, locale: Locale): String? {
    return getMessageByCoordinate(s = s, classLoader = classLoader, locale = locale, bundleClassLoaderLocator = bundleClassLoaderLocator)
  }

  val groupName = message(s = item.name, classLoader = localeSpecificLoader ?: classLoader, locale = locale ?: Locale.ROOT) ?: return
  val id = message(s = item.id, classLoader = localeSpecificLoader ?: classLoader, locale = locale ?: Locale.ROOT) ?: return

  for (entry in item.entries) {
    val hit = message(s = entry.hit, classLoader = localeSpecificLoader ?: classLoader, locale = locale ?: Locale.ROOT) ?: continue
    processor.putIndexedOption(
      words = Iterable {
        val h1 = message(entry.hit, classLoader, Locale.ROOT)?.lowercase(Locale.ROOT) ?: return@Iterable emptyIterator()
        val s1 = splitToWordsWithoutStemmingAndStopWords(h1)
        if (locale == null) {
          s1.iterator()
        }
        else {
          val h2 = message(entry.hit, localeSpecificLoader!!, locale)?.lowercase(locale) ?: return@Iterable emptyIterator()
          val s2 = splitToWordsWithoutStemmingAndStopWords(h2)
          Stream.concat(s2, s1).iterator()
        }
      },
      id = id,
      groupName = groupName,
      hit = hit,
      path = entry.path?.let {
        message(s = it, classLoader = localeSpecificLoader ?: classLoader, locale = locale ?: Locale.ROOT)
      },
    )
  }
}

private val json = Json { ignoreUnknownKeys = true }
private fun emptyIterator() = emptySequence<String>().iterator()

@Internal
@VisibleForTesting
@OptIn(ExperimentalSerializationApi::class)
fun decodeFromJsonFormat(data: ByteArray, serializer: KSerializer<ConfigurableEntry>): Sequence<ConfigurableEntry> {
  return json.decodeToSequence(ByteArrayInputStream(data), serializer, DecodeSequenceMode.WHITESPACE_SEPARATED)
}

private fun readInXml(root: XmlElement, processor: MySearchableOptionProcessor) {
  for (configurable in root.children("configurable")) {
    val id = configurable.getAttributeValue("id") ?: continue
    val name = configurable.getAttributeValue("configurable_name") ?: continue

    for (optionElement in configurable.children("option")) {
      val text = optionElement.getAttributeValue("hit") ?: continue
      processor.putIndexedOption(
        words = listOfNotNull(optionElement.getAttributeValue("name")),
        id = id,
        groupName = name,
        hit = text,
        path = optionElement.getAttributeValue("path"),
      )
    }
  }
}