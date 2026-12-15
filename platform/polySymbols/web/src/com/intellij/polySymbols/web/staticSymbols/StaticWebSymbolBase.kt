// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.web.staticSymbols

import com.intellij.markdown.utils.doc.DocMarkdownToHtmlConverter
import com.intellij.model.Pointer
import com.intellij.openapi.project.DefaultProjectFactory
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.polySymbols.PolySymbol
import com.intellij.polySymbols.PolySymbol.DocHideIconProperty
import com.intellij.polySymbols.PolySymbolProperty
import com.intellij.polySymbols.context.PolyContext
import com.intellij.polySymbols.documentation.PolySymbolDocumentationTarget
import com.intellij.polySymbols.framework.framework
import com.intellij.psi.PsiElement
import javax.swing.Icon

/**
 * The base of a static web symbol: a symbol that a plugin defines in code, not in the project code or in a web-types file.
 *
 * A static symbol is immutable and is not bound to a project, so all projects share it.
 * The symbol keeps only the key of its description, and its [library] gives the Markdown text.
 * The [library] also gives the framework, the icon and the type support of the symbol.
 * [staticWebSymbols] builds the symbols of the common kinds. Extend this class for a symbol with its own structure.
 */
abstract class StaticWebSymbolBase protected constructor(
  /** The library that defines the symbol. */
  val library: StaticWebSymbolLibrary,
  /** The key of the description in the bundle of the [library], or `null` if the symbol has no description. */
  val descriptionKey: String?,
  /** The URL of the documentation of the symbol. */
  val docUrl: String?,
) : PolySymbol {

  override val icon: Icon?
    get() = library.icon

  override fun matchContext(context: PolyContext): Boolean {
    val framework = library.framework
    return super.matchContext(context)
           && (framework == null || context.framework.let { it == null || it == framework })
  }

  override fun <T : Any> get(property: PolySymbolProperty<T>): T? =
    when (property) {
      HTML_FRAMEWORK_ID_PROPERTY -> property.tryCast(library.framework)
      DocHideIconProperty -> if (library.docHideIcon) property.tryCast(true) else null
      else -> super.get(property)
    }

  override fun createPointer(): Pointer<out StaticWebSymbolBase> =
    Pointer.hardPointer(this)

  /** The description sections of the symbol, such as "equivalent to". The bundle of the [library] gives their texts. */
  internal open val descriptionSections: List<StaticWebSymbolDescriptionSection>
    get() = emptyList()

  /** The default value of the symbol in the documentation, such as the value that an absent attribute has. */
  internal open val defaultValue: String?
    get() = null

  override fun getDocumentationTarget(location: PsiElement?): DocumentationTarget? =
    PolySymbolDocumentationTarget.create(this, location) { symbol, location ->
      val library = symbol.library
      val project = location?.project ?: DefaultProjectFactory.getInstance().defaultProject
      description(symbol.descriptionKey?.let { DocMarkdownToHtmlConverter.convert(project, library.text(it)) })
      for (section in symbol.descriptionSections) {
        val contents = section.contentsKey?.let { DocMarkdownToHtmlConverter.convert(project, library.text(it)) }
        descriptionSection(library.text(section.titleKey), contents ?: "")
      }
      defaultValue(symbol.defaultValue)
      docUrl(symbol.docUrl)
      val version = library.versionPackage?.let { pkg -> location?.let { PolyContext.getPackageVersion(pkg, it) } }
      library(library.name + (version?.takeIf { it.isInstalled }?.let { "@" + it.rawVersion } ?: ""))
    }

  override fun toString(): String =
    "$kind/$name"
}

/** A description section of a static web symbol, with the keys of its title and of its contents in the bundle of the library. */
internal class StaticWebSymbolDescriptionSection(val titleKey: String, val contentsKey: String?)

/**
 * The framework of a symbol. It is equal to `HtmlFrameworkSymbolsSupport.HtmlFrameworkIdProperty`, which this module cannot see.
 */
private val HTML_FRAMEWORK_ID_PROPERTY: PolySymbolProperty<String> = PolySymbolProperty["html-framework-id"]
