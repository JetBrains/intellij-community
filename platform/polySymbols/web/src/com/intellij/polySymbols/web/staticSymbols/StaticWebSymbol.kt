// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.web.staticSymbols

import com.intellij.model.Pointer
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.polySymbols.PolySymbol
import com.intellij.polySymbols.PolySymbol.DocHidePatternProperty
import com.intellij.polySymbols.PolySymbol.HideFromCompletionProperty
import com.intellij.polySymbols.PolySymbol.TextAttributesKeyProperty
import com.intellij.polySymbols.PolySymbolApiStatus
import com.intellij.polySymbols.PolySymbolKind
import com.intellij.polySymbols.PolySymbolModifier
import com.intellij.polySymbols.PolySymbolProperty
import com.intellij.polySymbols.css.CSS_PSEUDO_ELEMENTS
import com.intellij.polySymbols.css.CssArgumentProperty
import com.intellij.polySymbols.html.HtmlAttributeValueProperty
import com.intellij.polySymbols.html.PolySymbolHtmlAttributeValue
import com.intellij.polySymbols.patterns.PolySymbolPattern
import com.intellij.polySymbols.query.PolySymbolListSymbolsQueryParams
import com.intellij.polySymbols.query.PolySymbolQueryStack
import com.intellij.polySymbols.query.PolySymbolScope
import com.intellij.polySymbols.query.PolySymbolWithPattern
import com.intellij.polySymbols.utils.PolySymbolTypeSupport
import com.intellij.polySymbols.utils.PolySymbolTypeSupport.TypeSupportProperty
import com.intellij.polySymbols.web.staticSymbols.StaticWebSymbolFlags.DOC_HIDE_PATTERN
import com.intellij.polySymbols.web.staticSymbols.StaticWebSymbolFlags.EXTENSION
import com.intellij.polySymbols.web.staticSymbols.StaticWebSymbolFlags.HIDE_FROM_COMPLETION
import com.intellij.polySymbols.web.staticSymbols.StaticWebSymbolFlags.IGNORE_REFERENCES
import com.intellij.polySymbols.web.staticSymbols.StaticWebSymbolFlags.NO_DOCUMENTATION
import com.intellij.polySymbols.web.staticSymbols.StaticWebSymbolFlags.REQUIRED
import com.intellij.polySymbols.web.staticSymbols.StaticWebSymbolFlags.VIRTUAL
import com.intellij.polySymbols.webTypes.WebTypesSymbol
import com.intellij.psi.PsiElement

/**
 * A static web symbol of a common kind, such as an HTML element, an HTML attribute or a CSS pseudo-element.
 *
 * The symbol is also a scope of the symbols that it holds, such as the attributes of an element.
 * It keeps its JS type as a [PolySymbolTypeSupport.TypeReference], and the type support of its library resolves it.
 * [StaticWebSymbolBuilder] builds the symbol.
 */
open class StaticWebSymbol internal constructor(
  final override val kind: PolySymbolKind,
  final override val name: String,
  library: StaticWebSymbolLibrary,
  descriptionKey: String?,
  docUrl: String?,
  override val descriptionSections: List<StaticWebSymbolDescriptionSection>,
  override val defaultValue: String?,
  final override val priority: PolySymbol.Priority?,
  final override val apiStatus: PolySymbolApiStatus,
  private val flags: Int,
  private val attributeValue: PolySymbolHtmlAttributeValue?,
  private val type: PolySymbolTypeSupport.TypeReference?,
  private val textAttributesKey: String?,
  private val properties: Map<PolySymbolProperty<*>, Any>,
  private val nestedSymbols: Map<PolySymbolKind, List<PolySymbol>>,
  private val exclusiveFor: PolySymbolKind?,
) : StaticWebSymbolBase(library, descriptionKey, docUrl), PolySymbolScope {

  final override val modifiers: Set<PolySymbolModifier>
    get() = when (flags and (VIRTUAL or REQUIRED)) {
      0 -> emptySet()
      VIRTUAL -> VIRTUAL_MODIFIERS
      REQUIRED -> REQUIRED_MODIFIERS
      else -> VIRTUAL_REQUIRED_MODIFIERS
    }

  final override val extension: Boolean
    get() = flags and EXTENSION != 0

  override fun <T : Any> get(property: PolySymbolProperty<T>): T? {
    val value: Any? = when (property) {
      TypeSupportProperty -> library.typeSupport()
      HtmlAttributeValueProperty -> attributeValue
      HideFromCompletionProperty -> flag(HIDE_FROM_COMPLETION)
      DocHidePatternProperty -> flag(DOC_HIDE_PATTERN)
      TextAttributesKeyProperty -> textAttributesKey?.let { TextAttributesKey.find(it) }
      CssArgumentProperty -> if (kind == CSS_PSEUDO_ELEMENTS) false else null
      IGNORE_REFERENCES_PROPERTY -> flag(IGNORE_REFERENCES)
      WebTypesSymbol.PROP_NO_DOC -> flag(NO_DOCUMENTATION)
      else -> {
        properties[property]?.let { return property.tryCast(it) }
        val type = type
        val typeSupport = if (type != null) library.typeSupport() else null
        if (typeSupport != null && property == typeSupport.typeProperty)
          typeSupport.resolve(listOf(type!!))
        else
          return super.get(property)
      }
    }
    return property.tryCast(value)
  }

  private fun flag(mask: Int): Boolean? =
    if (flags and mask != 0) true else null

  final override fun getSymbols(kind: PolySymbolKind, params: PolySymbolListSymbolsQueryParams, stack: PolySymbolQueryStack): List<PolySymbol> {
    val symbols = nestedSymbols[kind] ?: return emptyList()
    return if (symbols.all { params.accept(it) }) symbols else symbols.filter { params.accept(it) }
  }

  final override fun isExclusiveFor(kind: PolySymbolKind): Boolean =
    kind == exclusiveFor

  override fun getDocumentationTarget(location: PsiElement?): DocumentationTarget? =
    if (flags and NO_DOCUMENTATION != 0) null else super.getDocumentationTarget(location)

  override fun createPointer(): Pointer<out StaticWebSymbol> =
    Pointer.hardPointer(this)

}

/** The flags of a [StaticWebSymbol]. */
internal object StaticWebSymbolFlags {
  const val VIRTUAL: Int = 1
  const val EXTENSION: Int = 1 shl 1
  const val REQUIRED: Int = 1 shl 2
  const val HIDE_FROM_COMPLETION: Int = 1 shl 3
  const val DOC_HIDE_PATTERN: Int = 1 shl 4
  const val IGNORE_REFERENCES: Int = 1 shl 5
  const val NO_DOCUMENTATION: Int = 1 shl 6
}

private val VIRTUAL_MODIFIERS: Set<PolySymbolModifier> = setOf(PolySymbolModifier.VIRTUAL)
private val REQUIRED_MODIFIERS: Set<PolySymbolModifier> = setOf(PolySymbolModifier.REQUIRED)
private val VIRTUAL_REQUIRED_MODIFIERS: Set<PolySymbolModifier> = setOf(PolySymbolModifier.VIRTUAL, PolySymbolModifier.REQUIRED)

/** Tells the reference provider of the platform to skip the PSI references to the symbol, as `ij-no-psi-refs` of a web-types file. */
private val IGNORE_REFERENCES_PROPERTY: PolySymbolProperty<Boolean> = PolySymbolProperty["ij-no-psi-refs"]

/**
 * A static web symbol with a [pattern], which matches a set of names.
 */
internal class StaticWebSymbolWithPattern(
  kind: PolySymbolKind,
  name: String,
  library: StaticWebSymbolLibrary,
  descriptionKey: String?,
  docUrl: String?,
  descriptionSections: List<StaticWebSymbolDescriptionSection>,
  defaultValue: String?,
  priority: PolySymbol.Priority?,
  apiStatus: PolySymbolApiStatus,
  flags: Int,
  attributeValue: PolySymbolHtmlAttributeValue?,
  type: PolySymbolTypeSupport.TypeReference?,
  textAttributesKey: String?,
  properties: Map<PolySymbolProperty<*>, Any>,
  nestedSymbols: Map<PolySymbolKind, List<PolySymbol>>,
  exclusiveFor: PolySymbolKind?,
  override val pattern: PolySymbolPattern,
) : StaticWebSymbol(kind, name, library, descriptionKey, docUrl, descriptionSections, defaultValue, priority, apiStatus, flags,
                    attributeValue, type, textAttributesKey, properties, nestedSymbols, exclusiveFor), PolySymbolWithPattern {

  override fun createPointer(): Pointer<StaticWebSymbolWithPattern> =
    Pointer.hardPointer(this)
}

/**
 * The HTML attribute value of a static web symbol.
 * The type support of the [library] resolves the [langType] from the [langTypeName].
 */
internal class StaticWebSymbolAttributeValue(
  override val kind: PolySymbolHtmlAttributeValue.Kind?,
  override val type: PolySymbolHtmlAttributeValue.Type?,
  override val required: Boolean?,
  private val langTypeName: String?,
  private val library: StaticWebSymbolLibrary,
) : PolySymbolHtmlAttributeValue {

  override val langType: Any?
    get() = langTypeName?.let { name ->
      library.typeSupport()?.resolve(listOf(PolySymbolTypeSupport.TypeReference.create(null, name)))
    }
}
