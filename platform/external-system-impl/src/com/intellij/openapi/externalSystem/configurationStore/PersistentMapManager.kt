// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.configurationStore

import com.intellij.configurationStore.DataWriter
import com.intellij.configurationStore.DataWriterFilter
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsDataStorage
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.util.LineSeparator
import com.intellij.util.io.basicAttributesIfExists
import com.intellij.util.io.directoryStreamIfExists
import com.intellij.util.io.move
import com.intellij.util.io.outputStream
import com.intellij.util.io.sanitizeFileName
import org.jdom.Element
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.inputStream

private val LOG = logger<FileSystemExternalSystemStorage>()

internal interface ExternalSystemStorage {
  fun remove(name: String)

  fun read(name: String): Element?

  /**
   * Serializes the content and returns the operation that changes storage.
   * The operation resolves [name] when it runs. It deletes the file if [dataWriter] is null or the [filter] leaves no data.
   */
  fun prepareWrite(name: () -> String, dataWriter: DataWriter?, filter: DataWriterFilter? = null): suspend () -> Unit

  fun rename(oldName: String, newName: String)
}

internal class ModuleFileSystemExternalSystemStorage(project: Project) : FileSystemExternalSystemStorage("modules", project) {
  companion object {
    private fun nameToFilename(name: String) = "${sanitizeFileName(name)}.xml"
  }

  override fun nameToPath(name: String) = super.nameToPath(nameToFilename(name))
}

internal class ProjectFileSystemExternalSystemStorage(project: Project) : FileSystemExternalSystemStorage("project", project)

@OptIn(ExperimentalPathApi::class)
internal abstract class FileSystemExternalSystemStorage(dirName: String, project: Project) : ExternalSystemStorage {
  protected val dir: Path = ExternalProjectsDataStorage.getProjectConfigurationDir(project).resolve(dirName)

  var hasSomeData: Boolean
    private set

  init {
    val fileAttributes = dir.basicAttributesIfExists()
    hasSomeData = when {
      fileAttributes == null -> false
      fileAttributes.isRegularFile -> {
        // old binary format
        val prefix = dir.fileName.toString()
        val children = dir.parent.directoryStreamIfExists { stream ->
          stream.filter { it.fileName.toString().startsWith(prefix) }.toList()
        }
        children?.forEach { it.deleteRecursively() }
        false
      }
      else -> {
        LOG.assertTrue(fileAttributes.isDirectory)
        true
      }
    }
  }

  protected open fun nameToPath(name: String): Path = dir.resolve(name)

  override fun remove(name: String) {
    if (!hasSomeData) {
      return
    }

    nameToPath(name).deleteRecursively()
  }

  override fun read(name: String): Element? {
    if (!hasSomeData) {
      return null
    }

    val path = nameToPath(name)
    if (!path.exists()) {
      return null
    }
    return path.inputStream().use {
      JDOMUtil.load(it)
    }
  }

  override fun prepareWrite(name: () -> String, dataWriter: DataWriter?, filter: DataWriterFilter?): suspend () -> Unit {
    if (dataWriter == null || (filter != null && !dataWriter.hasData(filter))) {
      return { remove(name()) }
    }

    val content = BufferExposingByteArrayOutputStream(1024)
    dataWriter.writeTo(content, LineSeparator.LF, filter)
    return {
      hasSomeData = true
      nameToPath(name()).outputStream().use { content.writeTo(it) }
    }
  }

  override fun rename(oldName: String, newName: String) {
    if (!hasSomeData) {
      return
    }

    val oldFile = nameToPath(oldName)
    if (oldFile.exists()) {
      oldFile.move(nameToPath(newName))
    }
  }
}
