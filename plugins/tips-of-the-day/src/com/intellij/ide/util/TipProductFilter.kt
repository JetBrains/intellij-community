// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.util

import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.contentModuleName
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.util.PlatformUtils

@Service(Service.Level.APP)
class TipProductFilter {
  val tips: List<TipAndTrickBean> = computeTips()

  private fun computeTips(): List<TipAndTrickBean> {
    val allowed = allowedTipModules()
    val seen = HashSet<String>()
    return TipAndTrickBean.EP_NAME.extensionList.filter { tip ->
      isAllowed(tip, allowed) && seen.add(tip.fileName)
    }
  }

  companion object {
    private const val IDEA = "intellij.tips.idea"
    private const val IDEA_COMMUNITY = "intellij.tips.ideaCommunity"
    private const val BIG_DATA_TOOLS = "intellij.tips.bigDataTools"
    private const val DATABASE_PLUGIN = "intellij.tips.databasePlugin"
    private const val PYCHARM = "intellij.tips.pycharm"
    private const val PYCHARM_COMMUNITY = "intellij.tips.pycharmCommunity"

    /**
     * The content modules of this plugin that hold the tips of one product each.
     */
    private val PRODUCT_TIP_MODULES = setOf(
      "intellij.tips.goland",
      "intellij.tips.clion",
      "intellij.tips.appcode",
      "intellij.tips.phpstorm",
      "intellij.tips.webstorm",
      "intellij.tips.datagrip",
      DATABASE_PLUGIN,
      BIG_DATA_TOOLS,
      IDEA,
      IDEA_COMMUNITY,
      PYCHARM,
      PYCHARM_COMMUNITY,
      "intellij.tips.rubymine",
    )

    private fun allowedTipModules(): Set<String>? = when (PlatformUtils.getPlatformPrefix()) {
      PlatformUtils.IDEA_PREFIX -> setOf(IDEA, IDEA_COMMUNITY, BIG_DATA_TOOLS, DATABASE_PLUGIN)
      PlatformUtils.IDEA_CE_PREFIX,
      PlatformUtils.IDEA_EDU_PREFIX -> setOf(IDEA_COMMUNITY)
      PlatformUtils.APPCODE_PREFIX -> setOf("intellij.tips.appcode")
      PlatformUtils.CLION_PREFIX -> setOf("intellij.tips.clion")
      PlatformUtils.GOIDE_PREFIX -> setOf("intellij.tips.goland")
      PlatformUtils.RUBY_PREFIX -> setOf("intellij.tips.rubymine")
      PlatformUtils.PHP_PREFIX -> setOf("intellij.tips.phpstorm")
      PlatformUtils.WEB_PREFIX -> setOf("intellij.tips.webstorm")
      PlatformUtils.DBE_PREFIX -> setOf("intellij.tips.datagrip", DATABASE_PLUGIN)
      // PyCharm Pro and DataSpell both use the "Python" platform prefix.
      PlatformUtils.PYCHARM_PREFIX -> setOf(PYCHARM, PYCHARM_COMMUNITY)
      PlatformUtils.PYCHARM_CE_PREFIX,
      PlatformUtils.PYCHARM_EDU_PREFIX -> setOf(PYCHARM_COMMUNITY)
      else -> null
    }

    /**
     * A tip of a product tip module is allowed only in its products.
     * A tip that another plugin or module registers is always allowed.
     */
    private fun isAllowed(tip: TipAndTrickBean, allowed: Set<String>?): Boolean {
      if (allowed == null) return true
      val moduleName = (tip.pluginDescriptor as? IdeaPluginDescriptor)?.contentModuleName ?: return true
      return moduleName !in PRODUCT_TIP_MODULES || moduleName in allowed
    }

    @JvmStatic
    fun getInstance(): TipProductFilter = service()
  }
}
