// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.frontend.welcomeFiles

import com.intellij.icons.AllIcons
import com.intellij.ide.scratch.LRUPopupBuilder
import com.intellij.ide.ui.icons.icon
import com.intellij.ide.vfs.rpcId
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.nonModalWelcomeScreen.NonModalWelcomeScreenBundle
import com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles.WelcomeFilesApi
import com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles.WelcomeLanguageItem
import com.intellij.platform.project.projectId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.swing.Icon

/**
 * Builds the popup that lets the user select the language of the Home [file] from [languages].
 * The popup sends the selected language to [WelcomeFilesApi.changeLanguage] in [scope].
 */
internal fun buildWelcomeFileLanguagePopup(
  project: Project,
  file: VirtualFile,
  languages: List<WelcomeLanguageItem>,
  scope: CoroutineScope,
): ListPopup {
  val projectId = project.projectId()
  val fileId = file.rpcId()
  return object : LRUPopupBuilder<WelcomeLanguageItem>(project, NonModalWelcomeScreenBundle.message("welcome.file.language.popup.title")) {
    override fun getDisplayName(item: WelcomeLanguageItem): String = item.displayName

    override fun getIcon(item: WelcomeLanguageItem): Icon = item.icon?.icon() ?: AllIcons.FileTypes.Any_type

    override fun getStorageId(item: WelcomeLanguageItem): String = item.id
  }
    .forValues(languages)
    .withComparator { o1, o2 -> StringUtil.naturalCompare(o1.displayName, o2.displayName) }
    .withExtraSpeedSearchNamer { it.extension }
    .withSelection(null)
    .onChosen { item ->
      scope.launch {
        WelcomeFilesApi.getInstance().changeLanguage(projectId, fileId, item.id)
      }
    }
    .buildPopup()
}
