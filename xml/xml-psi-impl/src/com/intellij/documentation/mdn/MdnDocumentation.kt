// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.documentation.mdn

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.LoadingCache
import com.intellij.lang.documentation.DocumentationMarkup
import com.intellij.markdown.utils.doc.DocMarkdownToHtmlConverter
import com.intellij.openapi.project.DefaultProjectFactory
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.StringUtil.capitalize
import com.intellij.openapi.util.text.StringUtil.toLowerCase
import com.intellij.openapi.vfs.DiskQueryRelay
import com.intellij.polySymbols.PolySymbolApiStatus
import com.intellij.polySymbols.PolySymbolsBundle
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.html.dtd.HtmlSymbolDeclaration
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlAttributeDecl
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlElementDecl
import com.intellij.psi.xml.XmlTag
import com.intellij.util.asSafely
import com.intellij.xml.psi.impl.icons.XmlPsiImplIcons
import com.intellij.xml.util.HtmlUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import tools.jackson.core.JsonParser
import tools.jackson.core.TreeNode
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import tools.jackson.databind.node.ObjectNode
import tools.jackson.module.kotlin.jacksonMapperBuilder
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlin.text.Regex.Companion.escapeReplacement

fun getJsMdnDocumentation(namespace: MdnApiNamespace, qualifiedName: String): MdnSymbolDocumentation? {
  assert(namespace == MdnApiNamespace.WebApi || namespace == MdnApiNamespace.GlobalObjects)
  val mdnQualifiedName = qualifiedName.let {
    when {
      it.startsWith("HTMLDocument") -> it.removePrefix("HTML")
      it == "IArguments" || it.startsWith("IArguments.") -> "arguments" + it.removePrefix("IArguments")
      it.contains('.') -> it.replace("Constructor", "")
      it.endsWith("Constructor") -> "$it.$it"
      else -> it
    }
  }.lowercase(Locale.US).let { webApiIndex[it] ?: it }
  val jsNamespace = qualifiedName.substringBefore(".", "")
  if (jsNamespace.endsWith("EventMap")) {
    getDomEventDocumentation(qualifiedName.substring(jsNamespace.length + 1))?.let { return it }
  }
  val documentation = getDocumentation(
    namespace, if (namespace == MdnApiNamespace.WebApi) getWebApiFragment(mdnQualifiedName) else null
  ) as? MdnJsDocumentation ?: return null
  return documentation.symbols[mdnQualifiedName]
           ?.let { MdnSymbolDocumentationAdapter(mdnQualifiedName, documentation, it) }
         ?: qualifiedName.takeIf { it.startsWith("CSSStyleDeclaration.") }
           ?.let { getCssMdnDocumentation(it.substring("CSSStyleDeclaration.".length).toKebabCase(), MdnCssSymbolKind.Property) }
}

fun getDomEventDocumentation(name: String): MdnSymbolDocumentation? =
  innerGetEventDoc(name)?.let { MdnSymbolDocumentationAdapter(name, it.first, it.second) }

fun getCssMdnDocumentation(name: String, kind: MdnCssSymbolKind): MdnSymbolDocumentation? {
  val documentation = getDocumentation(MdnApiNamespace.Css) as? MdnCssDocumentation ?: return null
  return kind.getSymbolDoc(documentation, name) ?: getUnprefixedName(name)?.let { kind.getSymbolDoc(documentation, it) }
}

fun getHtmlMdnDocumentation(element: PsiElement, context: XmlTag?): MdnSymbolDocumentation? {
  var symbolName: String? = null
  return when {
    // Directly from the file
    element is XmlTag && !element.containingFile.name.endsWith(".xsd", true) -> {
      symbolName = element.localName
      getTagDocumentation(getHtmlApiNamespace(element.namespace, element, toLowerCase(symbolName)), toLowerCase(symbolName))
    }
    // TODO support special documentation for attribute values
    element is XmlAttribute || element is XmlAttributeValue -> {
      PsiTreeUtil.getParentOfType(element, XmlAttribute::class.java, false)?.let { attr ->
        symbolName = attr.localName
        getAttributeDocumentation(getHtmlApiNamespace(attr.namespace, attr, toLowerCase(symbolName)),
                                  attr.parent.localName, toLowerCase(symbolName))
      }
    }
    else -> {
      var isTag = true
      when (element) {
        // XSD
        is XmlTag -> {
          element.metaData?.let { metaData ->
            isTag = element.localName == "element"
            symbolName = metaData.name
          }
        }
        // DTD
        is XmlElementDecl -> {
          symbolName = element.name
        }
        is XmlAttributeDecl -> {
          isTag = false
          symbolName = element.nameElement.text
        }
        is HtmlSymbolDeclaration -> {
          isTag = element.kind == HtmlSymbolDeclaration.Kind.ELEMENT
          symbolName = element.name
        }
      }
      symbolName?.let {
        val lcName = toLowerCase(it)
        val namespace = getHtmlApiNamespace(context?.namespace, context, lcName)
        if (isTag) {
          getTagDocumentation(namespace, lcName)
        }
        else {
          getAttributeDocumentation(namespace, context?.localName?.let(::toLowerCase), lcName)
        }
      }
    }
  }
    ?.let { (source, doc) ->
      MdnSymbolDocumentationAdapter(if (context?.isCaseSensitive == true) symbolName!! else toLowerCase(symbolName!!), source, doc)
    }
}

fun getHtmlMdnTagDocumentation(namespace: MdnApiNamespace, tagName: String): MdnSymbolDocumentation? {
  assert(namespace == MdnApiNamespace.Html || namespace == MdnApiNamespace.MathML || namespace == MdnApiNamespace.Svg)

  return getTagDocumentation(namespace, tagName)?.let { (source, doc) ->
    MdnSymbolDocumentationAdapter(tagName, source, doc)
  }
}

fun getHtmlMdnAttributeDocumentation(
  namespace: MdnApiNamespace,
  tagName: String?,
  attributeName: String,
): MdnSymbolDocumentation? {
  assert(namespace == MdnApiNamespace.Html || namespace == MdnApiNamespace.MathML || namespace == MdnApiNamespace.Svg)
  return getAttributeDocumentation(namespace, tagName, attributeName)?.let { (source, doc) ->
    MdnSymbolDocumentationAdapter(attributeName, source, doc)
  }
}

/**
 * Returns the documentation of the [value] of an attribute, such as `checkbox` of the `type` attribute of `<input>`.
 * Only an attribute with a page for each value has it.
 */
fun getHtmlMdnAttributeValueDocumentation(
  namespace: MdnApiNamespace,
  tagName: String?,
  attributeName: String,
  value: String,
): MdnSymbolDocumentation? {
  assert(namespace == MdnApiNamespace.Html || namespace == MdnApiNamespace.MathML || namespace == MdnApiNamespace.Svg)
  val (source, doc) = getAttributeDocumentation(namespace, tagName, attributeName) ?: return null
  val valueDoc = (doc as? MdnHtmlAttributeDocumentation)?.values?.get(value.lowercase(Locale.US)) ?: return null
  return MdnSymbolDocumentationAdapter(value, source, valueDoc)
}

private fun getTagDocumentation(namespace: MdnApiNamespace, tagName: String): Pair<MdnHtmlDocumentation, MdnHtmlElementDocumentation>? {
  val documentation = getDocumentation(namespace) as? MdnHtmlDocumentation ?: return null
  return documentation.tags[tagName.let { documentation.tagAliases[it] ?: it }]?.let { Pair(documentation, it) }
}

private fun getAttributeDocumentation(
  namespace: MdnApiNamespace,
  tagName: String?,
  attributeName: String,
): Pair<MdnDocumentation, MdnRawSymbolDocumentation>? {
  val documentation = getDocumentation(namespace) as? MdnHtmlDocumentation ?: return null
  return tagName
           ?.let { name ->
             getTagDocumentation(namespace, name)
               ?.let { (source, tagDoc) ->
                 tagDoc.attrs?.get(attributeName)
                   ?.let { mergeWithGlobal(it, documentation.attrs[attributeName]) }
                   ?.let { Pair(source, it) }
               }
           }
         ?: documentation.attrs[attributeName]?.let { Pair(documentation, it) }
         ?: attributeName.takeIf { it.startsWith("on") }
           ?.let { innerGetEventDoc(it.substring(2)) }
}

private fun mergeWithGlobal(tag: MdnHtmlAttributeDocumentation, global: MdnHtmlAttributeDocumentation?): MdnHtmlAttributeDocumentation =
  global?.let {
    MdnHtmlAttributeDocumentation(
      tag.url,
      tag.status ?: global.status,
      tag.compatibility ?: global.compatibility,
      tag.baseline ?: global.baseline,
      tag.doc ?: global.doc,
      values = tag.values ?: global.values,
    )
  } ?: tag

private fun innerGetEventDoc(eventName: String): Pair<MdnDocumentation, MdnDomEventDocumentation>? =
  (getDocumentation(MdnApiNamespace.DomEvents) as MdnDomEventsDocumentation)
    .let { Pair(it, it.events[eventName] ?: return@let null) }

interface MdnSymbolDocumentation {
  val name: String
  val url: String?
  val apiStatus: PolySymbolApiStatus
  val description: String
  val sections: Map<@Nls String, @Nls String>
  val footnote: @Nls String?

  fun getDocumentation(withDefinition: Boolean): @NlsSafe String

  fun getDocumentation(
    withDefinition: Boolean,
    additionalSectionsContent: Consumer<java.lang.StringBuilder>?,
  ): @NlsSafe String

}

private const val defaultBcdContext = "default_context"

class MdnSymbolDocumentationAdapter(
  override val name: String,
  private val source: MdnDocumentation,
  private val doc: MdnRawSymbolDocumentation,
) : MdnSymbolDocumentation {
  override val url: String?
    get() = doc.url?.let { fixMdnUrls(it, source.lang) }

  override val apiStatus: PolySymbolApiStatus
    get() = doc.status?.let {
      when {
        it.contains(MdnApiStatus.Obsolete) -> PolySymbolApiStatus.Obsolete
        it.contains(MdnApiStatus.Deprecated) -> PolySymbolApiStatus.Deprecated
        it.contains(MdnApiStatus.Experimental) -> PolySymbolApiStatus.Experimental
        else -> null
      }
    } ?: PolySymbolApiStatus.Stable

  override val description: String
    get() = renderBaseline() + capitalize(
      doc.doc?.let {
        if (it.contains("```"))
          DocMarkdownToHtmlConverter.convert(DefaultProjectFactory.getInstance().defaultProject, it)
        else
          it
      } ?: ""
    ).fixUrls()

  override val sections: Map<String, String>
    get() {
      val result = doc.sections.toMutableMap()
      if (doc.compatibility != null && doc.baseline == null) {
        doc.compatibility!!.entries.forEach { (id, map) ->
          val actualId = if (id == defaultBcdContext) "browser_compatibility" else id
          val bundleKey = "mdn.documentation.section.compat.$actualId"
          val sectionName: String = if (actualId.startsWith("support_of_") && !MdnBundle.hasKey(bundleKey)) {
            MdnBundle.message("mdn.documentation.section.compat.support_of", actualId.substring("support_of_".length))
          }
          else {
            MdnBundle.message(bundleKey)
          }
          result[sectionName] = map.renderList()
        }
      }
      doc.status?.asSequence()
        ?.filter { it != MdnApiStatus.StandardTrack }
        ?.map { Pair(PolySymbolsBundle.message("mdn.documentation.section.status." + it.name), "") }
        ?.toMap(result)
      return result.map { (key, value) -> Pair(key.fixUrls(), value.fixUrls()) }.toMap()
    }

  override val footnote: String
    get() = "By <a href='$pageUrl/contributors.txt'>Mozilla Contributors</a>, <a href='https://creativecommons.org/licenses/by-sa/2.5/'>CC BY-SA 2.5</a>"
      .fixUrls()

  override fun getDocumentation(withDefinition: Boolean): String =
    getDocumentation(withDefinition, null)

  override fun getDocumentation(
    withDefinition: Boolean,
    additionalSectionsContent: Consumer<java.lang.StringBuilder>?,
  ) =
    buildDoc(this, withDefinition, additionalSectionsContent)

  /** The URL of the MDN page without the fragment. The URL of an element attribute points to a fragment of the element page. */
  private val pageUrl: String?
    get() = doc.url?.substringBefore('#')

  private fun String.fixUrls(): String =
    fixMdnUrls(replace(Regex("<a[ \n\t]+href=[ \t]*['\"]#([^'\"]*)['\"]"), "<a href=\"${escapeReplacement(pageUrl ?: "")}#$1\""),
               source.lang)

  private fun renderBaseline(): String {
    val baseline = doc.baseline ?: return ""
    val supportedEngines = doc.compatibility?.get(defaultBcdContext)
    val notSupportedEngines = supportedEngines?.let { BASELINE_BROWSERS.filter { supportedEngines[it] == null }.toMutableSet() }
    val result = StringBuilder()

    // CSS classes defined in com.intellij.codeInsight.documentation.DocumentationHtmlUtil.getDocumentationPaneAdditionalCssRules
    if (!doc.compatibility.isNullOrEmpty()) {
      result.append("<details class='mdn-baseline'><summary>\n")
    }
    else {
      result.append("<div>\n")
    }
    result.append("<table class='mdn-baseline'><tr><td width=2 valign=top class='mdn-baseline-icon'>" +
                  "<icon src='" + XmlPsiImplIcons::class.java.name + ".Baseline${baseline.level.name.lowercase().capitalize()}'></icon>\n" +
                  "<td class='mdn-baseline-info'>")
    when (baseline.level) {
      BaselineLevel.NONE -> {
        if (notSupportedEngines != null && notSupportedEngines.size == BASELINE_BROWSERS.size)
          result.append(MdnBundle.message("mdn.documentation.baseline.not-supported"))
        else
          result.append(MdnBundle.message("mdn.documentation.baseline.limited-availability"))
      }
      BaselineLevel.LOW -> {
        result.append(MdnBundle.message("mdn.documentation.baseline.newly-available"))
      }
      BaselineLevel.HIGH -> {
        result.append(MdnBundle.message("mdn.documentation.baseline.widely-available"))
      }
    }
    result.append("\n</td></tr></table>")
    if (!doc.compatibility.isNullOrEmpty()) {
      result.append("</summary>\n")
      doc.compatibility?.forEach { (id, map) ->
        result.append("<p>")
        if (id != defaultBcdContext) {
          val bundleKey = "mdn.documentation.section.compat.$id"
          val sectionName: String = if (id.startsWith("support_of_") && !MdnBundle.hasKey(bundleKey)) {
            MdnBundle.message("mdn.documentation.section.compat.support_of", id.substring("support_of_".length))
          }
          else {
            MdnBundle.message(bundleKey)
          }
          result.append(sectionName.removeSuffix(":"))
          result.append(": ")
        }
        result.append("<span class='grayed'>")
        result.append(map.renderList())
        result.append("</span>\n")
      }
      if (notSupportedEngines != null && notSupportedEngines.isNotEmpty()) {
        notSupportedEngines.removeAll(notSupportedEngines.mapNotNull { it.mobileRuntime })
        result.append("<p class='grayed'>")
        result.append(MdnBundle.message("mdn.documentation.baseline.not-supported-by",
                                        notSupportedEngines.map { it.displayName }.sorted().joinToString(", ")))
      }
      else {
        (baseline.lowDate ?: baseline.highDate )?.dropWhile { !it.isDigit() }?.let { date ->
          result.append("<p class='grayed'>")
          result.append(MdnBundle.message("mdn.documentation.baseline.since", date.takeWhile { it.isDigit() }))
        }
      }
      result.append("\n</details>")
    }
    else {
      result.append("</div>")
    }
    result.append("\n")
    return result.toString()
  }

  private fun Map<MdnJavaScriptRuntime, String>.renderList() =
    entries
      .joinToString(", ") { it.key.displayName + (if (it.value.isNotEmpty()) "&nbsp;" + it.value else "") }
      .ifBlank { MdnBundle.message("mdn.documentation.section.compat.supported_by.none") }
}

typealias CompatibilityMap = Map<String, Map<MdnJavaScriptRuntime, String>>

interface MdnRawSymbolDocumentation {
  val url: String?
  val status: Set<MdnApiStatus>?
  val compatibility: CompatibilityMap?
  val baseline: BaselineData?
  val doc: String?
  val sections: Map<String, String> get() = emptyMap()
}

sealed interface MdnDocumentation {
  val license: MdnNameWithUrl
  val author: MdnNameWithUrl
  val lang: String
}

enum class BaselineLevel {
  NONE,
  LOW,
  HIGH
}

data class BaselineData(
  val level: BaselineLevel,
  val lowDate: String?,
  val highDate: String?,
)

data class MdnNameWithUrl(
  val name: String,
  val url: String,
)

data class MdnHtmlDocumentation(
  override val license: MdnNameWithUrl,
  override val author: MdnNameWithUrl,
  override val lang: String,
  val attrs: Map<String, MdnHtmlAttributeDocumentation>,
  val tags: Map<String, MdnHtmlElementDocumentation>,
  val tagAliases: Map<String, String> = emptyMap(),
) : MdnDocumentation

data class MdnJsDocumentation(
  override val license: MdnNameWithUrl,
  override val author: MdnNameWithUrl,
  override val lang: String,
  val symbols: Map<String, MdnJsSymbolDocumentation>,
) : MdnDocumentation

data class MdnDomEventsDocumentation(
  override val license: MdnNameWithUrl,
  override val author: MdnNameWithUrl,
  override val lang: String,
  val events: Map<String, MdnDomEventDocumentation>,
) : MdnDocumentation

data class MdnCssDocumentation(
  override val license: MdnNameWithUrl,
  override val author: MdnNameWithUrl,
  override val lang: String,
  val atRules: Map<String, MdnCssAtRuleSymbolDocumentation>,
  val dataTypes: Map<String, MdnCssPropertySymbolDocumentation>,
  val functions: Map<String, MdnCssPropertySymbolDocumentation>,
  val properties: Map<String, MdnCssPropertySymbolDocumentation>,
  val pseudoClasses: Map<String, MdnCssBasicSymbolDocumentation>,
  val pseudoElements: Map<String, MdnCssBasicSymbolDocumentation>,
) : MdnDocumentation

data class MdnHtmlElementDocumentation(
  override val url: String?,
  override val status: Set<MdnApiStatus>?,
  @JsonDeserialize(using = CompatibilityMapDeserializer::class)
  override val compatibility: CompatibilityMap?,
  override val baseline: BaselineData?,
  override val doc: String,
  val details: Map<String, String>?,
  val attrs: Map<String, MdnHtmlAttributeDocumentation>?,
) : MdnRawSymbolDocumentation

data class MdnHtmlAttributeDocumentation(
  override val url: String?,
  override val status: Set<MdnApiStatus>?,
  @JsonDeserialize(using = CompatibilityMapDeserializer::class)
  override val compatibility: CompatibilityMap?,
  override val baseline: BaselineData?,
  override val doc: String?,
  val details: Map<String, String>? = null,
  val values: Map<String, MdnHtmlAttributeDocumentation>? = null,
) : MdnRawSymbolDocumentation {
  override val sections: Map<String, String>
    get() = details ?: emptyMap()
}

data class MdnDomEventDocumentation(
  override val url: String?,
  override val status: Set<MdnApiStatus>?,
  @JsonDeserialize(using = CompatibilityMapDeserializer::class)
  override val compatibility: CompatibilityMap?,
  override val baseline: BaselineData?,
  override val doc: String?,
) : MdnRawSymbolDocumentation

data class MdnJsSymbolDocumentation(
  override val url: String?,
  override val status: Set<MdnApiStatus>?,
  @JsonDeserialize(using = CompatibilityMapDeserializer::class)
  override val compatibility: CompatibilityMap?,
  override val baseline: BaselineData?,
  override val doc: String?,
  val parameters: Map<String, String>?,
  val returns: String?,
  val throws: Map<String, String>?,
) : MdnRawSymbolDocumentation {
  override val sections: Map<String, String>
    get() {
      val result = mutableMapOf<String, String>()
      parameters?.takeIf { it.isNotEmpty() }?.let {
        result.put(MdnBundle.message("mdn.documentation.section.parameters"), buildSubSection(it))
      }
      returns?.let { result.put(MdnBundle.message("mdn.documentation.section.returns"), it) }
      throws?.takeIf { it.isNotEmpty() }?.let {
        result.put(MdnBundle.message("mdn.documentation.section.throws"), buildSubSection(it))
      }
      return result
    }
}

data class MdnCssBasicSymbolDocumentation(
  override val url: String?,
  override val status: Set<MdnApiStatus>?,
  @JsonDeserialize(using = CompatibilityMapDeserializer::class)
  override val compatibility: CompatibilityMap?,
  override val baseline: BaselineData?,
  override val doc: String?,
  val formalSyntax: String?,
) : MdnRawSymbolDocumentation {
  override val sections: Map<String, String>
    get() {
      val result = mutableMapOf<String, String>()
      formalSyntax?.takeIf { it.isNotEmpty() }?.let {
        result.put(MdnBundle.message("mdn.documentation.section.syntax"), "<pre><code>$it</code></pre>")
      }
      return result
    }
}

data class MdnCssAtRuleSymbolDocumentation(
  override val url: String?,
  override val status: Set<MdnApiStatus>?,
  @JsonDeserialize(using = CompatibilityMapDeserializer::class)
  override val compatibility: CompatibilityMap?,
  override val baseline: BaselineData?,
  override val doc: String?,
  val properties: Map<String, MdnCssPropertySymbolDocumentation>?,
  val formalSyntax: String?,
) : MdnRawSymbolDocumentation {
  override val sections: Map<String, String>
    get() {
      val result = mutableMapOf<String, String>()
      formalSyntax?.takeIf { it.isNotEmpty() }?.let {
        result.put(MdnBundle.message("mdn.documentation.section.syntax"), "<pre><code>$it</code></pre>")
      }
      return result
    }
}

data class MdnCssPropertySymbolDocumentation(
  override val url: String?,
  override val status: Set<MdnApiStatus>?,
  @JsonDeserialize(using = CompatibilityMapDeserializer::class)
  override val compatibility: CompatibilityMap?,
  override val baseline: BaselineData?,
  override val doc: String?,
  val formalSyntax: String?,
  val values: Map<String, String>?,
) : MdnRawSymbolDocumentation {
  override val sections: Map<String, String>
    get() {
      val result = mutableMapOf<String, String>()
      formalSyntax?.takeIf { it.isNotEmpty() }?.let {
        result.put(MdnBundle.message("mdn.documentation.section.syntax"), "<pre><code>$it</code></pre>")
      }
      values?.takeIf { it.isNotEmpty() }?.let {
        result.put(MdnBundle.message("mdn.documentation.section.values"), buildSubSection(values))
      }
      return result
    }
}

enum class MdnApiNamespace {
  Html,
  Svg,
  MathML,
  WebApi,
  GlobalObjects,
  DomEvents,
  Css
}

enum class MdnApiStatus {
  Experimental,
  StandardTrack,
  Deprecated,
  Obsolete
}

enum class MdnJavaScriptRuntime(displayName: String? = null, mdnId: String? = null, val firstVersion: String = "1") {
  Chrome,
  ChromeAndroid(displayName = "Chrome Android", mdnId = "chrome_android", firstVersion = "18"),
  Edge(firstVersion = "12"),
  Firefox,
  FirefoxAndroid(displayName = "Firefox Android", mdnId = "firefox_android"),
  Opera,
  Safari,
  SafariIOS(displayName = "Safari iOS", mdnId = "safari_ios"),
  Nodejs(displayName = "Node.js", firstVersion = "0.10.0"),
  Deno(firstVersion = "1.0")
  ;

  val mobileRuntime: MdnJavaScriptRuntime?
    get() = when (this) {
      Chrome -> ChromeAndroid
      Firefox -> FirefoxAndroid
      Safari -> SafariIOS
      else -> null
    }
  val mdnId: String = mdnId ?: toLowerCase(name)
  val displayName: String = displayName ?: name

}

internal val BASELINE_BROWSERS: Set<MdnJavaScriptRuntime> = setOf(
  MdnJavaScriptRuntime.Chrome,
  MdnJavaScriptRuntime.ChromeAndroid,
  MdnJavaScriptRuntime.Firefox,
  MdnJavaScriptRuntime.FirefoxAndroid,
  MdnJavaScriptRuntime.Edge,
  MdnJavaScriptRuntime.Safari,
  MdnJavaScriptRuntime.SafariIOS,
)

enum class MdnCssSymbolKind {
  AtRule {
    override fun decorateName(name: String): String = "@$name"
    override fun getDocumentationMap(documentation: MdnCssDocumentation): Map<String, MdnRawSymbolDocumentation> = documentation.atRules
  },
  Property {
    override fun decorateName(name: String): String = name
    override fun getDocumentationMap(documentation: MdnCssDocumentation): Map<String, MdnRawSymbolDocumentation> = documentation.properties
    override fun getSymbolDoc(documentation: MdnCssDocumentation, name: String): MdnSymbolDocumentation? {
      if (name.startsWith("@")) {
        val atRule = name.takeWhile { it != '.' }.substring(1).lowercase(Locale.US)
        val propertyName = name.takeLastWhile { it != '.' }.lowercase(Locale.US)
        documentation.atRules[atRule]?.properties?.get(propertyName)?.let {
          return MdnSymbolDocumentationAdapter(name, documentation, it)
        }
        return super.getSymbolDoc(documentation, propertyName)
      }
      return super.getSymbolDoc(documentation, name)
    }
  },
  PseudoClass {
    override fun decorateName(name: String): String = ":$name"
    override fun getDocumentationMap(documentation: MdnCssDocumentation): Map<String, MdnRawSymbolDocumentation> = documentation.pseudoClasses
    override fun getSymbolDoc(documentation: MdnCssDocumentation, name: String): MdnSymbolDocumentation? =
      // In case of pseudo class query we should fallback to pseudo element
      super.getSymbolDoc(documentation, name) ?: PseudoElement.getSymbolDoc(documentation, name)
  },
  PseudoElement {
    override fun decorateName(name: String): String = "::$name"
    override fun getDocumentationMap(documentation: MdnCssDocumentation): Map<String, MdnRawSymbolDocumentation> = documentation.pseudoElements
  },
  Function {
    override fun decorateName(name: String): String = "$name()"
    override fun getDocumentationMap(documentation: MdnCssDocumentation): Map<String, MdnRawSymbolDocumentation> = documentation.functions
  },
  DataType {
    override fun decorateName(name: String): String = name
    override fun getDocumentationMap(documentation: MdnCssDocumentation): Map<String, MdnRawSymbolDocumentation> = documentation.dataTypes
  },
  ;

  protected abstract fun getDocumentationMap(documentation: MdnCssDocumentation): Map<String, MdnRawSymbolDocumentation>

  protected abstract fun decorateName(name: String): String

  open fun getSymbolDoc(documentation: MdnCssDocumentation, name: String): MdnSymbolDocumentation? {
    val documentationMap = getDocumentationMap(documentation)
    val lowercaseName = name.lowercase(Locale.US)
    // MDN keys most functional pseudo-classes and pseudo-elements, such as `:state()`, without the parentheses
    val symbolDocumentation = documentationMap[lowercaseName]
                              ?: lowercaseName.removeSuffix("()").takeIf { it != lowercaseName }?.let { documentationMap[it] }
    return symbolDocumentation?.let { MdnSymbolDocumentationAdapter(decorateName(name), documentation, it) }
  }
}

@ApiStatus.Internal
val webApiFragmentStarts: Array<Char> = arrayOf('a', 'e', 'l', 'r', 'u')

private class CompatibilityMapDeserializer : ValueDeserializer<CompatibilityMap>() {

  override fun deserialize(p: JsonParser, ctxt: DeserializationContext): CompatibilityMap =
    p.readValueAsTree<TreeNode>()
      .asSafely<ObjectNode>()
      ?.let {
        if (it.firstOrNull() is ObjectNode) {
          it.properties().asSequence()
            .map { (key, value) -> Pair(key, (value as ObjectNode).toBcdMap()) }
            .toMap()
        }
        else {
          mapOf(Pair(defaultBcdContext, it.toBcdMap()))
        }
      }
    ?: emptyMap()

  private fun ObjectNode.toBcdMap(): Map<MdnJavaScriptRuntime, String> =
    this.properties().asSequence().map { (key, value) ->
      Pair(MdnJavaScriptRuntime.valueOf(key), value.asString())
    }.toMap()

}

private fun getWebApiFragment(name: String): Char =
  webApiFragmentStarts.findLast { it <= name[0].lowercaseChar() }!!

private const val MDN_DOCS_URL_PREFIX = "\$MDN_URL\$"

private val documentationCache: LoadingCache<Pair<MdnApiNamespace, Char?>, MdnDocumentation> = Caffeine.newBuilder()
  .expireAfterAccess(10, TimeUnit.MINUTES)
  .build { (namespace, segment) -> loadDocumentation(namespace, segment) }

private val documentationLoader = DiskQueryRelay<Pair<MdnApiNamespace, Char?>, MdnDocumentation> { documentationCache[it] }

private val documentationMapper = jacksonObjectMapper()

/**
 * Loads the documentation on a pooled thread and waits for it with a cancellation check.
 * A canceled caller does not stop the load, so the next call gets the cached documentation.
 */
private fun getDocumentation(namespace: MdnApiNamespace, segment: Char? = null): MdnDocumentation {
  val key = Pair(namespace, segment)
  return documentationCache.getIfPresent(key) ?: documentationLoader.accessDiskWithCheckCanceled(key)
}

private val webApiIndex: Map<String, String> by lazy {
  val mapper = jacksonMapperBuilder()
    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
    .build()

  MdnHtmlDocumentation::class.java.getResource("WebApi-index.json")!!
    .openStream()
    .use { mapper.readValue(it) }
}

private fun fixMdnUrls(content: String, lang: String): String =
  content.replace("$MDN_DOCS_URL_PREFIX/", "https://developer.mozilla.org/$lang/docs/")
    .replace(MDN_DOCS_URL_PREFIX, "https://developer.mozilla.org/$lang/docs")

fun getHtmlApiNamespace(namespace: String?, element: PsiElement?, symbolName: String): MdnApiNamespace =
  when {
    symbolName.equals("svg", true) -> MdnApiNamespace.Svg
    symbolName.equals("math", true) -> MdnApiNamespace.MathML
    namespace == HtmlUtil.SVG_NAMESPACE -> MdnApiNamespace.Svg
    namespace == HtmlUtil.MATH_ML_NAMESPACE -> MdnApiNamespace.MathML
    else -> PsiTreeUtil.findFirstParent(element, false) { parent ->
      parent is XmlTag && parent.localName.lowercase(Locale.US).let { it == "svg" || it == "math" }
    }?.asSafely<XmlTag>()?.let {
      when (it.name.lowercase(Locale.US)) {
        "svg" -> MdnApiNamespace.Svg
        "math" -> MdnApiNamespace.MathML
        else -> null
      }
    } ?: MdnApiNamespace.Html
  }


private fun loadDocumentation(namespace: MdnApiNamespace, segment: Char?): MdnDocumentation {
  val clazz = when (namespace) {
    MdnApiNamespace.Css -> MdnCssDocumentation::class.java
    MdnApiNamespace.WebApi, MdnApiNamespace.GlobalObjects -> MdnJsDocumentation::class.java
    MdnApiNamespace.DomEvents -> MdnDomEventsDocumentation::class.java
    else -> MdnHtmlDocumentation::class.java
  }
  return loadDocumentation(namespace, segment, clazz)
}

private fun <T : MdnDocumentation> loadDocumentation(namespace: MdnApiNamespace, segment: Char?, clazz: Class<T>): T {
  val mainFile = MdnHtmlDocumentation::class.java.getResource("${namespace.name}${segment?.let { "-$it" } ?: ""}.json")
  val obsoleteFile = MdnHtmlDocumentation::class.java.getResource("${namespace.name}${segment?.let { "-$it" } ?: ""}-obsolete.json")
  return sequenceOf(mainFile, obsoleteFile)
    .filterNotNull()
    .map { it.openStream().use { stream -> documentationMapper.readValue(stream, clazz) } }
    .reduce(::mergeDocumentation)
}

private fun buildDoc(
  doc: MdnSymbolDocumentation,
  withDefinition: Boolean,
  additionalSectionsContent: Consumer<java.lang.StringBuilder>?,
): @NlsSafe String {
  val buf = StringBuilder()
  if (withDefinition)
    buf.append(DocumentationMarkup.DEFINITION_START)
      .append(doc.name)
      .append(DocumentationMarkup.DEFINITION_END)
      .append("\n")

  buf.append(DocumentationMarkup.CONTENT_START)
    .append(doc.description)
    .append(DocumentationMarkup.CONTENT_END)

  val sections = doc.sections

  if (sections.isNotEmpty() || additionalSectionsContent != null) {
    buf.append("\n")
      .append(DocumentationMarkup.SECTIONS_START)
    for (entry in sections) {
      buf.append("\n")
        .append(DocumentationMarkup.SECTION_HEADER_START)
        .append(entry.key)
      if (entry.value.isNotEmpty()) {
        if (!entry.key.endsWith(":"))
          buf.append(':')
        buf.append(DocumentationMarkup.SECTION_SEPARATOR)
          .append(entry.value)
      }
      buf.append(DocumentationMarkup.SECTION_END)
    }
    additionalSectionsContent?.accept(buf)
    buf.append(DocumentationMarkup.SECTIONS_END)
  }
  buf.append("\n")
    .append(DocumentationMarkup.CONTENT_START)
    .append(doc.footnote)
    .append(DocumentationMarkup.CONTENT_END)
    .append("\n")
  // Expand MDN URL prefix and fix relative "#" references to point to external MDN docs
  return buf.toString()
}

fun buildSubSection(items: Map<String, String>): String {
  val result = StringBuilder()
  items.entries.forEachIndexed { index, (name, doc) ->
    if (index < items.size - 1) {
      result.append("<p class='mdn-bottom-margin'>")
    } else {
      result.append("<p>")
    }
    result.append("<code>")
      .append(name)
      .append("</code> &ndash; ")
      .append(doc)
      .append("\n")
  }
  return result.toString()
}

private fun getUnprefixedName(name: String): String? {
  if (name.length < 4 || name[0] != '-' || name[1] == '-') return null
  val index = name.indexOf('-', 2)
  return if (index < 0 || index == name.length - 1) null else name.substring(index + 1)
}

private val UPPER_CASE = Regex("(?=\\p{Upper})")

private fun String.toKebabCase() =
  this.split(UPPER_CASE).joinToString("-") { it.lowercase(Locale.US) }


@Suppress("UNCHECKED_CAST")
private fun <T : MdnDocumentation> mergeDocumentation(doc1: T, doc2: T): T =
  when (val src = doc1 as MdnDocumentation) {
    is MdnHtmlDocumentation -> src.copy(
      attrs = src.attrs + (doc2 as MdnHtmlDocumentation).attrs,
      tags = src.tags.mergeWith(doc2.tags) { t1, t2 -> t1.copy(attrs = merge(t1.attrs, t2.attrs)) }
    ) as T
    is MdnCssDocumentation -> src.copy(
      atRules = src.atRules.mergeWith((doc2 as MdnCssDocumentation).atRules) { r1, r2 ->
        r1.copy(properties = merge(r1.properties, r2.properties))
      },
      properties = src.properties + doc2.properties,
      pseudoClasses = src.pseudoClasses + doc2.pseudoClasses,
      pseudoElements = src.pseudoElements + doc2.pseudoElements,
      functions = src.functions + doc2.functions,
      dataTypes = src.dataTypes + doc2.dataTypes,
    ) as T
    is MdnDomEventsDocumentation -> src.copy(
      events = src.events + (doc2 as MdnDomEventsDocumentation).events,
    ) as T
    is MdnJsDocumentation -> src.copy(
      symbols = src.symbols + (doc2 as MdnJsDocumentation).symbols,
    ) as T
  }

private fun <K, V> merge(map1: Map<K, V>?, map2: Map<K, V>?): Map<K, V>? =
  if (map1 == null && map2 == null)
    null
  else if (map1 == null)
    map2
  else if (map2 == null)
    map1
  else
    (map1 + map2)


private fun <T : Any> Map<String, T>.mergeWith(other: Map<String, T>, mergeFunction: (T, T) -> T): Map<String, T> =
  toMutableMap().also { result ->
    other.entries.forEach { (key, value) ->
      result.merge(key, value, mergeFunction)
    }
  }
