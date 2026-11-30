// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.navigation

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.yaml.psi.YAMLFile

/**
 * The files of [searchScope] that can hold a YAML key that matches [pattern], in the order of the search.
 */
@RequiresReadLock
internal fun findYamlFilesWithKey(pattern: String, searchScope: GlobalSearchScope, project: Project): List<VirtualFile> =
  findYamlFilesWithKeyParts(YamlKeyParts(pattern).segments, searchScope, project)

/**
 * The navigation items of the YAML keys of [file] that match [pattern].
 * The location of an item is the path of its file from the content root.
 */
@RequiresReadLock
internal fun findYamlKeyNavigationItems(pattern: String, file: VirtualFile, project: Project): List<YAMLKeyNavigationItem> {
  val yamlFile = PsiManager.getInstance(project).findFile(file) as? YAMLFile ?: return emptyList()
  val parsedSearchedKey = YamlKeyParts(pattern)
  val keys = findYamlKeys(yamlFile).filter { matchesSearchedKey(it.key, parsedSearchedKey) }
  if (keys.isEmpty()) return emptyList()

  val location = computePrettyLocation(ProjectFileIndex.getInstance(project), file)
  return keys.map { key -> YAMLKeyNavigationItem(project, key.key, file, key.offset, location) }
}

private fun computePrettyLocation(fileIndex: ProjectFileIndex, file: VirtualFile): @NlsSafe String {
  val root = fileIndex.getContentRootForFile(file) ?: return file.name
  return VfsUtilCore.getRelativePath(file, root) ?: file.name
}

private fun matchesSearchedKey(knownKey: String, parsedSearchedKey: YamlKeyParts): Boolean {
  return isSameLengthOrOneSegmentLonger(knownKey, parsedSearchedKey)
         && knownKey.contains(parsedSearchedKey.pattern)
}

private fun isSameLengthOrOneSegmentLonger(knownKey: String, parsedSearchedKey: YamlKeyParts): Boolean {
  val segmentsCountDifference = countKeySeparators(knownKey) - parsedSearchedKey.meaningfulKeySeparatorCount
  return segmentsCountDifference == 0
         || segmentsCountDifference == 1
}

private fun countKeySeparators(key: String): Int {
  return key.count { it == YAML_KEY_SEPARATOR }
}

private const val YAML_KEY_SEPARATOR = '.'

private data class YamlKeyParts(val pattern: String) {
  val segments: List<String> = pattern.split(YAML_KEY_SEPARATOR)
  val meaningfulKeySeparatorCount: Int = countKeySeparators(pattern)
}
