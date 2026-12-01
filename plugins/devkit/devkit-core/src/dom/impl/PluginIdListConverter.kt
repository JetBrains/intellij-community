// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.dom.impl

import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiElement
import com.intellij.util.xml.ConvertContext
import com.intellij.util.xml.DomUtil
import com.intellij.util.xml.ElementPresentationManager
import com.intellij.util.xml.GenericDomValue
import com.intellij.util.xml.converters.DelimitedListConverter
import org.jetbrains.idea.devkit.DevKitBundle
import org.jetbrains.idea.devkit.dom.IdeaPlugin
import org.jetbrains.idea.devkit.dom.index.PluginIdModuleIndex

/**
 * A `;`-separated list of plugin ids in one attribute. Each id resolves to the plugin with that real plugin id, so a
 * `<module value="..."/>` alias does not match. An unresolved id is an error on its own segment.
 */
internal class PluginIdListConverter : DelimitedListConverter<IdeaPlugin>(";") {
  override fun convertString(string: String?, context: ConvertContext): IdeaPlugin? {
    // resolve() of DelimitedListConverter passes the raw segment, and only fromString() trims it.
    val id = string?.trim()
    if (id.isNullOrEmpty()) return null
    return PluginIdModuleIndex.findPlugins(context.invocationElement, id).firstOrNull { it.hasRealPluginId() }
  }

  override fun toString(t: IdeaPlugin?): String? = t?.pluginId

  override fun getReferenceVariants(context: ConvertContext, genericDomValue: GenericDomValue<out List<IdeaPlugin>>): Array<Any> {
    val plugins = IdeaPluginConverter.getAllPluginsWithoutSelf(context).filterTo(ArrayList()) { it.hasRealPluginId() }
    filterVariants(plugins, genericDomValue)
    return plugins.mapNotNull { plugin ->
      val pluginId = plugin.pluginId ?: return@mapNotNull null
      LookupElementBuilder.create(pluginId)
        .withPsiElement(DomUtil.getFile(plugin))
        .withTailText(" " + StringUtil.notNullize(plugin.name.value))
        .withIcon(ElementPresentationManager.getIcon(plugin))
    }.toTypedArray()
  }

  override fun resolveReference(t: IdeaPlugin?, context: ConvertContext): PsiElement? {
    if (t == null) return null
    return t.id.xmlTag ?: DomUtil.getFile(t)
  }

  override fun getUnresolvedMessage(value: String?): String = DevKitBundle.message("error.cannot.resolve.plugin", value)
}
