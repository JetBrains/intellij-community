// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.logger
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class PluginBundleRegistry(configDir: Path = PathManager.getConfigDir()) {
  private val directory = configDir.resolve("plugin-bundles")

  @Throws(IOException::class)
  fun list(): List<PluginBundleDescriptor> {
    val files = try {
      Files.newDirectoryStream(directory, "*.json")
    }
    catch (_: NoSuchFileException) {
      return emptyList()
    }

    return files.use { entries ->
      entries.mapNotNull { path ->
        try {
          readRecord(path)
        }
        catch (e: IOException) {
          LOG.warn("Cannot read installed plugin bundle from '$path'", e)
          null
        }
      }
    }
  }

  @Throws(IOException::class)
  operator fun get(id: PluginBundleId): PluginBundleDescriptor? =
    readRecord(recordPath(id))?.takeIf { it.id == id }

  @Throws(IOException::class)
  fun registerIfAbsent(bundle: PluginBundleDescriptorFile): Boolean = synchronized(writeLock) {
    val path = recordPath(bundle.descriptor.id)
    if (recordExists(path)) return@synchronized false

    writeRecord(path, bundle)
    true
  }

  @Throws(IOException::class)
  fun replace(bundle: PluginBundleDescriptorFile): Boolean = synchronized(writeLock) {
    val id = bundle.descriptor.id
    val path = recordPath(id)
    if (readRecord(path)?.id != id) return@synchronized false

    writeRecord(path, bundle)
    true
  }

  @Throws(IOException::class)
  fun remove(id: PluginBundleId): Boolean = synchronized(writeLock) {
    val path = recordPath(id)
    if (readRecord(path)?.id != id) return@synchronized false
    Files.deleteIfExists(path)
  }

  private fun recordPath(id: PluginBundleId): Path = directory.resolve("${id.value}.json")

  private fun recordExists(path: Path): Boolean {
    return try {
      Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      true
    }
    catch (_: NoSuchFileException) {
      false
    }
  }

  private fun readRecord(path: Path): PluginBundleDescriptor? {
    try {
      val descriptor = Files.newInputStream(path).use(PluginBundleDescriptorReader::read)
      require(recordPath(descriptor.id).fileName == path.fileName) { "The bundle ID does not match its file name" }
      return descriptor
    }
    catch (_: NoSuchFileException) {
      return null
    }
    catch (e: IllegalArgumentException) {
      throw IOException("Invalid installed bundle record '$path'", e)
    }
  }

  private fun writeRecord(path: Path, bundle: PluginBundleDescriptorFile) {
    Files.createDirectories(directory)
    val tempFile = Files.createTempFile(directory, ".bundle-", ".tmp")
    try {
      bundle.writeTo(tempFile)
      Files.move(tempFile, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    finally {
      try {
        Files.deleteIfExists(tempFile)
      }
      catch (e: IOException) {
        LOG.warn("Cannot delete temporary plugin bundle file '$tempFile'", e)
      }
    }
  }
}

private val LOG = logger<PluginBundleRegistry>()
private val writeLock = Any()
