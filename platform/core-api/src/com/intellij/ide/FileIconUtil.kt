// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.diagnostic.PluginException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.LazyExtension
import com.intellij.openapi.extensions.TechnologyAwareExtensionPointName
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Iconable.IconFlags
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus.Internal
import javax.swing.Icon

private val LOG: Logger
  get() = logger<FileIconUtil>()

private val TECH_AWARE_PROVIDERS = TechnologyAwareExtensionPointName(FileIconProvider.EP_NAME)

private val TECH_AWARE_PATCHERS = TechnologyAwareExtensionPointName(FileIconPatcher.EP_NAME)

/** The extensions that apply to [project]. Without a project, every extension applies. */
private fun <T : Any> TechnologyAwareExtensionPointName<T>.applicableTo(project: Project?): Sequence<LazyExtension<T>> {
  return if (project == null) unfilteredLazySequence() else filterableLazySequence(project)
}

@Internal
object FileIconUtil {
  @RequiresReadLock(generateAssertion = false)
  fun getIconFromProviders(file: VirtualFile, @IconFlags flags: Int, project: Project?): Icon? {
    for (extension in TECH_AWARE_PROVIDERS.applicableTo(project)) {
      val icon = runCatching {
        extension.instance?.getIcon(file, flags, project)
      }.getOrHandleException {
        if (it !is IndexNotReadyException) {
          LOG.warn(PluginException("FileIconProvider $extension threw an exception", it, extension.pluginDescriptor.pluginId))
        }
      }
      if (icon != null) {
        return icon
      }
    }
    return null
  }

  fun patchIconByIconPatchers(icon: Icon, file: VirtualFile, flags: Int, project: Project?): Icon {
    var patched = icon
    for (extension in TECH_AWARE_PATCHERS.applicableTo(project)) {
      patched = runCatching {
        extension.instance?.patchIcon(patched, file, flags, project)
      }.getOrHandleException {
        if (it !is IndexNotReadyException) {
          LOG.warn(PluginException("FileIconPatcher $extension threw an exception", it, extension.pluginDescriptor.pluginId))
        }
      } ?: patched
    }
    return patched
  }
}
