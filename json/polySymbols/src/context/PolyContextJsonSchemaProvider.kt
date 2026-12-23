// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json.polySymbols.context

import com.intellij.json.JsonFileType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.polySymbols.context.impl.PolyContextFileVocabulary
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.containers.ContainerUtil
import com.jetbrains.jsonSchema.extension.ContentAwareJsonSchemaFileProvider

/**
 * Gives a `.jb-context` file a schema of the context kinds, the context names and the packages
 * that the plugins of the IDE know in the folder of the file.
 */
internal class PolyContextJsonSchemaProvider : ContentAwareJsonSchemaFileProvider, DumbAware {
  override fun getSchemaFile(psiFile: PsiFile): VirtualFile? {
    val file = psiFile.originalFile.virtualFile
                 ?.takeIf { PolyContextFileVocabulary.isContextFile(it) }
               ?: return null
    return CachedValuesManager.getCachedValue(psiFile) {
      // A move of the file keeps the PSI file and this lambda, so the lambda must read the folder.
      val vocabulary = file.parent?.let { PolyContextFileVocabulary.create(psiFile.project, it) }
      CachedValueProvider.Result.create(
        vocabulary?.let { psiFile.project.service<PolyContextJsonSchemaFiles>().getSchemaFile(buildPolyContextJsonSchema(it)) },
        vocabulary?.dependencies.orEmpty() + VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS,
      )
    }
  }
}

/**
 * Keeps one schema file for each schema text, because the JSON plugin parses each schema file once.
 */
@Service(Service.Level.PROJECT)
private class PolyContextJsonSchemaFiles {
  private val files = ContainerUtil.createConcurrentSoftValueMap<String, VirtualFile>()

  fun getSchemaFile(schema: String): VirtualFile =
    files.computeIfAbsent(schema) { LightVirtualFile("jb-context.schema.json", JsonFileType.INSTANCE, it) }
}
