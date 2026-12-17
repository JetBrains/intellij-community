// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.framework.env

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.NioFiles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.writeText

/**
 * The folders of hatch for the tests of this run: its data, its cache and its config. A test that runs hatch through
 * [testHatchExecutable] keeps nothing in the folders of hatch on the machine.
 */
object TestHatchDirs {
  private val home: Path by lazy {
    Files.createTempDirectory("hatch-home").toRealPath().also { home ->
      home.resolve("data").createDirectories()
      home.resolve("cache").createDirectories()
      home.resolve("config.toml").createFile()
      Runtime.getRuntime().addShutdownHook(Thread { deleteQuietly(home) })
    }
  }

  val data: Path get() = home.resolve("data")
  val cache: Path get() = home.resolve("cache")
  val config: Path get() = home.resolve("config.toml")
  internal val wrappers: Path get() = home.resolve("wrappers")
}

private val wrappers = ConcurrentHashMap<Path, Path>()

/**
 * An executable that runs [hatch] with the folders of [TestHatchDirs]: `HATCH_DATA_DIR`, `HATCH_CACHE_DIR` and
 * `HATCH_CONFIG`. A test sets it as the hatch of the machine, so a run of hatch from the IDE uses these folders too.
 */
fun testHatchExecutable(hatch: Path): Path = wrappers.computeIfAbsent(hatch) {
  val dir = Files.createTempDirectory(TestHatchDirs.wrappers.createDirectories(), "hatch")
  val variables = mapOf("HATCH_DATA_DIR" to TestHatchDirs.data, "HATCH_CACHE_DIR" to TestHatchDirs.cache, "HATCH_CONFIG" to TestHatchDirs.config)
  if (SystemInfo.isWindows) {
    dir.resolve("hatch.cmd").apply {
      writeText(buildString {
        appendLine("@echo off")
        variables.forEach { (name, value) -> appendLine("set \"$name=$value\"") }
        appendLine("\"$hatch\" %*")
      })
    }
  }
  else {
    dir.resolve("hatch").apply {
      writeText(buildString {
        appendLine("#!/bin/sh")
        variables.forEach { (name, value) -> appendLine("export $name=\"$value\"") }
        appendLine("exec \"$hatch\" \"\$@\"")
      })
      toFile().setExecutable(true)
    }
  }
}

/** Deletes the folders of the test run. A file that a process still holds stays. */
private fun deleteQuietly(home: Path) {
  try {
    NioFiles.deleteRecursively(home)
  }
  catch (e: IOException) {
    fileLogger().debug("Cannot delete $home", e)
  }
}
