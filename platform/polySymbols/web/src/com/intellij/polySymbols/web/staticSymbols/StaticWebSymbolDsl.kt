// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.web.staticSymbols

import com.intellij.polySymbols.PolySymbol
import com.intellij.polySymbols.PolySymbolApiStatus
import com.intellij.polySymbols.PolySymbolKind
import com.intellij.polySymbols.PolySymbolProperty
import com.intellij.polySymbols.html.PolySymbolHtmlAttributeValue
import com.intellij.polySymbols.patterns.PolySymbolPattern
import com.intellij.polySymbols.patterns.PolySymbolPatternBuilder
import com.intellij.polySymbols.patterns.polySymbolPattern
import com.intellij.polySymbols.utils.PolySymbolTypeSupport

/**
 * Builds static web symbols in the layout of a web-types file.
 * The [body] adds the symbols of each library, and it groups them by kind, as the sections of a web-types file do:
 *
 * ```
 * val symbols = staticWebSymbols {
 *   library(MY_LIBRARY) {
 *     HTML_ATTRIBUTES {
 *       symbol("my-attribute") {
 *         description("my.attribute.description.key")
 *         docUrl("https://example.com/my-attribute")
 *         if (version >= V_2_0) deprecated()
 *       }
 *     }
 *   }
 * }
 * ```
 *
 * Use plain `if` statements to add the symbols or properties of a version.
 * Put the symbols in a scope of `polySymbolScope`, which builds them on the first query.
 */
fun staticWebSymbols(body: StaticWebSymbolsBuilder.() -> Unit): List<StaticWebSymbol> =
  StaticWebSymbolsBuilder().apply(body).build()

@DslMarker
annotation class StaticWebSymbolDsl

/** Builds the static web symbols of each library. */
@StaticWebSymbolDsl
class StaticWebSymbolsBuilder internal constructor() {
  private val symbols: MutableList<StaticWebSymbol> = ArrayList()

  /** Adds the symbols of the [library]. */
  fun library(library: StaticWebSymbolLibrary, body: StaticWebSymbolHolderBuilder.() -> Unit) {
    StaticWebSymbolLibraryBuilder(library, symbols).body()
  }

  internal fun build(): List<StaticWebSymbol> =
    symbols.toList()
}

/**
 * Builds a library or a symbol, which holds symbols of a [library].
 */
@StaticWebSymbolDsl
sealed class StaticWebSymbolHolderBuilder(
  /** The library of the symbols. */
  val library: StaticWebSymbolLibrary,
) {

  /** Adds the symbols of this kind, as a section of a web-types file, such as `"attributes": [...]`, does. */
  operator fun PolySymbolKind.invoke(body: StaticWebSymbolKindBuilder.() -> Unit) {
    StaticWebSymbolKindBuilder(this, this@StaticWebSymbolHolderBuilder).body()
  }

  internal abstract fun add(symbol: StaticWebSymbol)
}

private class StaticWebSymbolLibraryBuilder(
  library: StaticWebSymbolLibrary,
  private val symbols: MutableList<StaticWebSymbol>,
) : StaticWebSymbolHolderBuilder(library) {

  override fun add(symbol: StaticWebSymbol) {
    symbols.add(symbol)
  }
}

/** Builds the symbols of one kind. */
@StaticWebSymbolDsl
class StaticWebSymbolKindBuilder internal constructor(
  /** The kind of the symbols. */
  val kind: PolySymbolKind,
  private val holder: StaticWebSymbolHolderBuilder,
) {
  /** Adds a symbol with the [name]. */
  fun symbol(name: String, body: StaticWebSymbolBuilder.() -> Unit = {}) {
    holder.add(StaticWebSymbolBuilder(kind, name, holder.library).apply(body).build())
  }
}

/**
 * Builds a static web symbol of the [library], and the symbols that it holds.
 * Each function sets a property of the web-types format.
 */
class StaticWebSymbolBuilder internal constructor(
  private val kind: PolySymbolKind,
  private val name: String,
  library: StaticWebSymbolLibrary,
) : StaticWebSymbolHolderBuilder(library) {
  private var descriptionKey: String? = null
  private var docUrl: String? = null
  private var priority: PolySymbol.Priority? = null
  private var deprecated: Boolean = false
  private var since: String? = null
  private var defaultValue: String? = null
  private var flags: Int = 0
  private var attributeValue: PolySymbolHtmlAttributeValue? = null
  private var type: PolySymbolTypeSupport.TypeReference? = null
  private var textAttributesKey: String? = null
  private var exclusiveFor: PolySymbolKind? = null
  private var pattern: PolySymbolPattern? = null
  private var properties: MutableMap<PolySymbolProperty<*>, Any>? = null
  private var descriptionSections: MutableList<StaticWebSymbolDescriptionSection>? = null
  private val nestedSymbols: MutableMap<PolySymbolKind, MutableList<PolySymbol>> = LinkedHashMap()

  /** Sets the key of the description in the bundle of the library. */
  fun description(key: String) {
    descriptionKey = key
  }

  /**
   * Adds a description section, such as "equivalent to".
   * The [titleKey] and the [contentsKey] are the keys of the texts in the bundle of the library.
   * A section without the [contentsKey] shows only its title.
   */
  fun descriptionSection(titleKey: String, contentsKey: String? = null) {
    (descriptionSections ?: ArrayList<StaticWebSymbolDescriptionSection>(2).also { descriptionSections = it })
      .add(StaticWebSymbolDescriptionSection(titleKey, contentsKey))
  }

  fun docUrl(url: String) {
    docUrl = url
  }

  fun priority(value: PolySymbol.Priority) {
    priority = value
  }

  /** Adds the [com.intellij.polySymbols.PolySymbolModifier.VIRTUAL] modifier. */
  fun virtual() {
    flags = flags or StaticWebSymbolFlags.VIRTUAL
  }

  fun extension() {
    flags = flags or StaticWebSymbolFlags.EXTENSION
  }

  fun deprecated() {
    deprecated = true
  }

  /** Sets the version of the library that added the symbol. A [deprecated] symbol ignores it, as a web-types file does. */
  fun since(version: String) {
    since = version
  }

  /** Adds the [com.intellij.polySymbols.PolySymbolModifier.REQUIRED] modifier, as `required` of a web-types file does. */
  fun required() {
    flags = flags or StaticWebSymbolFlags.REQUIRED
  }

  /** Sets the default value in the documentation, as `default` of a web-types file does. */
  fun defaultValue(value: String) {
    defaultValue = value
  }

  fun hideFromCompletion() {
    flags = flags or StaticWebSymbolFlags.HIDE_FROM_COMPLETION
  }

  fun docHidePattern() {
    flags = flags or StaticWebSymbolFlags.DOC_HIDE_PATTERN
  }

  /** Tells the reference provider of the platform to skip the PSI references to the symbol. */
  fun ignoreReferences() {
    flags = flags or StaticWebSymbolFlags.IGNORE_REFERENCES
  }

  /** Removes the documentation of the symbol, as `ij-no-doc` of a web-types file does. */
  fun noDocumentation() {
    flags = flags or StaticWebSymbolFlags.NO_DOCUMENTATION
  }

  /**
   * Sets the HTML attribute value. The [langType] is the name of a JS type, such as `string`.
   * The type support of the library resolves it.
   */
  fun attributeValue(
    kind: PolySymbolHtmlAttributeValue.Kind? = null,
    type: PolySymbolHtmlAttributeValue.Type? = null,
    required: Boolean? = null,
    langType: String? = null,
  ) {
    attributeValue = StaticWebSymbolAttributeValue(kind, type, required, langType, library)
  }

  /**
   * Sets the JS type of the symbol. The [module] declares the type [name], or the type is global, if the module is `null`.
   * The type support of the library resolves it.
   */
  fun type(name: String, module: String? = null) {
    type = PolySymbolTypeSupport.TypeReference.create(module, name)
  }

  fun textAttributesKey(key: String) {
    textAttributesKey = key
  }

  fun exclusiveFor(kind: PolySymbolKind) {
    exclusiveFor = kind
  }

  fun pattern(body: PolySymbolPatternBuilder.() -> Unit) {
    pattern = polySymbolPattern(body)
  }

  /** Sets a case-insensitive regular expression pattern. */
  fun regexPattern(regex: String) {
    pattern = polySymbolPattern { regex(regex) }
  }

  /**
   * Sets a custom [property], such as a property of a framework.
   * Wrap the call in an extension function with the name of the property, so that the definitions stay easy to read.
   */
  fun <T : Any> property(property: PolySymbolProperty<T>, value: T) {
    (properties ?: LinkedHashMap<PolySymbolProperty<*>, Any>(2).also { properties = it })[property] = value
  }

  override fun add(symbol: StaticWebSymbol) {
    nestedSymbols.getOrPut(symbol.kind) { ArrayList(2) }.add(symbol)
  }

  internal fun build(): StaticWebSymbol {
    val nested = when (nestedSymbols.size) {
      0 -> emptyMap()
      1 -> nestedSymbols.entries.first().let { (kind, symbols) -> mapOf(kind to symbols.toList()) }
      else -> nestedSymbols.mapValues { it.value.toList() }
    }
    val properties = properties?.let { if (it.size == 1) mapOf(it.entries.first().toPair()) else it.toMap() } ?: emptyMap()
    val sections = descriptionSections?.toList() ?: emptyList()
    val apiStatus = when {
      deprecated -> PolySymbolApiStatus.Deprecated
      since != null -> PolySymbolApiStatus.Stable(since)
      else -> PolySymbolApiStatus.Stable
    }
    val pattern = pattern
    return if (pattern != null)
      StaticWebSymbolWithPattern(kind, name, library, descriptionKey, docUrl, sections, defaultValue, priority, apiStatus, flags,
                                 attributeValue, type, textAttributesKey, properties, nested, exclusiveFor, pattern)
    else
      StaticWebSymbol(kind, name, library, descriptionKey, docUrl, sections, defaultValue, priority, apiStatus, flags,
                      attributeValue, type, textAttributesKey, properties, nested, exclusiveFor)
  }
}
