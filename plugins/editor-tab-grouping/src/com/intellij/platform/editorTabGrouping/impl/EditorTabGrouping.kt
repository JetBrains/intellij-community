// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import org.jetbrains.annotations.TestOnly
import java.awt.Color

/** The answer to which group a tab belongs to. */
internal sealed interface TabMembership {
  /** The owner is not known yet, and a change will tell it. */
  data object Pending : TabMembership

  data object Ungrouped : TabMembership
}

internal data class TabGroup(val name: String, val key: String) : TabMembership

internal const val AGENTS_GROUP_KEY = "air:agents"

internal const val AIR_SESSION_FILE = "com.intellij.air.thread.view.AgentThreadViewVirtualFile"

private val AIR_EDITOR_TAB_CLASS_NAMES = setOf(
  AIR_SESSION_FILE,
  "com.intellij.air.frontend.agents.AgentsPageVirtualFile",
)

internal fun isAirEditorTabClass(className: String): Boolean =
  className in AIR_EDITOR_TAB_CLASS_NAMES

internal fun agentsTabGroup(): TabGroup =
  TabGroup(EditorTabGroupingBundle.message("group.agents"), AGENTS_GROUP_KEY)

@Suppress("SplitModeApiUsage")
internal object EditorTabGroupingProvider {

  private val groupColors = listOf(
    "ColorPalette.Blue4" to "ColorPalette.Blue6",
    "ColorPalette.Blue6" to "ColorPalette.Blue4",
    "ColorPalette.Purple3" to "ColorPalette.Purple7",
    "ColorPalette.Purple5" to "ColorPalette.Purple5",
    "ColorPalette.Teal3" to "ColorPalette.Teal6",
    "ColorPalette.Teal5" to "ColorPalette.Teal4",
    "ColorPalette.Green3" to "ColorPalette.Green7",
    "ColorPalette.Green5" to "ColorPalette.Green5",
    "ColorPalette.Yellow2" to "ColorPalette.Yellow7",
    "ColorPalette.Yellow4" to "ColorPalette.Yellow5",
    "ColorPalette.Orange3" to "ColorPalette.Orange7",
    "ColorPalette.Orange5" to "ColorPalette.Orange5",
  ).map { (light, dark) ->
    JBColor(JBColor.namedColor(light), JBColor.namedColor(dark))
  }

  fun projectGroup(project: Project): TabGroup {
    val identity = project.projectFilePath ?: project.basePath ?: project.locationHash
    return TabGroup(project.name, "project:$identity")
  }

  /** The group of [tab] by its folder, or by its project when [frame] is not `null`. */
  fun resolveMembership(tab: TabFile, frame: TabFrameSnapshot?): TabMembership {
    if (frame != null) return frame.lookup.membershipOf(frame.sources.getValue(tab))
    if (tab.isAgent) return agentsTabGroup()
    return resolveDirectoryGroup(tab.file, tab.project) ?: TabMembership.Ungrouped
  }

  fun resolveDirectoryGroup(file: VirtualFile, project: Project): TabGroup? {
    val parent = file.parent ?: return null
    val contentRoot = ProjectFileIndex.getInstance(project).getContentRootForFile(file) ?: return null
    val relative = parent.path.removePrefix(contentRoot.path).trimStart('/')
    val key = "${contentRoot.path}/${relative}"
    return TabGroup(name = parent.name, key = key)
  }

  @TestOnly
  fun groupColors(): List<JBColor> = groupColors

  fun colorForGroup(group: TabGroup): Color {
    return groupColors[Math.floorMod(group.key.hashCode(), groupColors.size)]
  }
}
