// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.diagnostic.hprof.analysis

import com.intellij.diagnostic.hprof.util.AnalysisReport
import com.intellij.diagnostic.hprof.util.ListProvider
import com.intellij.ide.plugins.cl.PluginClassLoader
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.ProgressIndicator

/**
 * Reports the GC paths of each class loader of the plugin [pluginId].
 *
 * The report is empty when no class loader has a path, because a caller reads an empty report as a clean unload.
 */
class AnalyzeClassloaderReferencesGraph(analysisContext: AnalysisContext, listProvider: ListProvider, val pluginId: String)
  : AnalyzeGraph(analysisContext, listProvider) {
  override fun analyze(progress: ProgressIndicator): AnalysisReport = AnalysisReport().apply {
    traverseInstanceGraph(progress, this)

    val navigator = analysisContext.navigator
    val paths = StringBuilder()
    var found = 0
    var withoutPath = 0
    for (l in 1..navigator.instanceCount) {
      val classDefinition = navigator.getClassForObjectId(l)
      if (classDefinition.name == PluginClassLoader::class.java.name) {
        navigator.goTo(l)
        navigator.goToInstanceField(PluginClassLoader::class.java.name, "pluginId")
        navigator.goToInstanceField(PluginId::class.java.name, "idString")
        if (navigator.getStringInstanceFieldValue() == pluginId) {
          found++
          if (analysisContext.parentList[l.toInt()] == 0) {
            withoutPath++
            continue
          }

          val gcRootPathsTree = GCRootPathsTree(analysisContext, AnalysisConfig.TreeDisplayOptions.all(showSize = false), null)
          gcRootPathsTree.registerObject(l.toInt())
          paths.append(gcRootPathsTree.printTree())
        }
      }
    }

    val summary = "Class loaders of $pluginId: $found found, $withoutPath without a GC path"
    logger<AnalyzeClassloaderReferencesGraph>().info(summary)
    if (paths.isNotEmpty()) {
      mainReport.append(summary).append('\n').append(paths)
    }
  }
}
