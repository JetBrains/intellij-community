// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xml.util

import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object HtmlAnchorResolver {
  private const val ANCHOR_ELEMENT_NAME = "a"
  private const val MAP_ELEMENT_NAME = "map"
  private val cachedIdsKey = Key.create<CachedValue<Map<String, XmlTag>>>("cached.ids")

  /** Returns the attribute value that defines the anchor, or null if the file has no matching anchor. */
  @JvmStatic
  fun findAnchor(file: XmlFile, anchor: String): XmlAttributeValue? {
    val tag = getIdMap(file)[anchor] ?: return null
    val attribute = tag.getAttribute("id")
                    ?: tag.getAttribute("name")
                    ?: if (tag.name.equals(MAP_ELEMENT_NAME, true)) tag.getAttribute("usemap") else null
    assert(attribute != null) { tag.text }
    return attribute?.valueElement
  }

  @JvmStatic
  fun getAnchorNames(file: XmlFile): Set<String> = getIdMap(file).keys

  private fun getIdMap(file: XmlFile): Map<String, XmlTag> = CachedValuesManager.getCachedValue(file, cachedIdsKey) {
    val result = HashMap<String, XmlTag>()
    val document = HtmlUtil.getRealXmlDocument(file.document)
    var element: PsiElement? = document?.rootTag
    while (element != null) {
      if (element is XmlTag) {
        collectAnchors(element, result)
      }
      element = element.nextSibling
    }
    CachedValueProvider.Result.create(result, file)
  }

  private fun collectAnchors(tag: XmlTag, result: MutableMap<String, XmlTag>) {
    val anchor = getAnchorValue(tag)
    if (anchor != null) {
      result[anchor] = tag
    }
    for (subTag in tag.subTags) {
      collectAnchors(subTag, result)
    }
  }

  private fun getAnchorValue(tag: XmlTag): String? {
    val id = tag.getAttributeValue("id")
    if (id != null) return id
    return if (tag.name.equals(ANCHOR_ELEMENT_NAME, true) || tag.name.equals(MAP_ELEMENT_NAME, true)) {
      tag.getAttributeValue("name")
    }
    else {
      null
    }
  }
}
