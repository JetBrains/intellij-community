// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.tools

import com.intellij.util.io.delete
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * This script was implemented to sync local copy of `typeshed` with bundled `typeshed`.
 *
 * As a result it skips top-level modules and packages that are listed in `blacklist`.
 * It allows us to reduce the size of bundled `typeshed` and do not run indexing and other analyzing processes on disabled stubs.
 */

val repo: Path = Paths.get("../../../../../../../../../typeshed").abs().normalize()
val bundled: Path = Paths.get("../../../../../../../../community/python/bundledPyiStubs/typeshed").abs().normalize()

println("Repo: ${repo.abs()}")
println("Bundled: ${bundled.abs()}")

println("Syncing")
sync(repo, bundled)

val blacklist = sequenceOf(
  "google-cloud-ndb",
  "optparse", // deprecated
  "protobuf",
  "xxlimited", // not available in runtime
).mapTo(hashSetOf()) { it.lowercase() }

println("Cleaning")
cleanTopLevelPackages(bundled, blacklist)

fun sync(repo: Path, bundled: Path) {
  if (!Files.exists(repo)) throw IllegalArgumentException("Not found: ${repo.abs()}")

  if (Files.exists(bundled)) {
    bundled.delete()
    println("Removed: ${bundled.abs()}")
  }

  sequenceOf("stdlib", "stubs").forEach {
    val source = repo.resolve(it)
    val target = bundled.resolve(it)

    source.copyRecursively(target)
    println("Copied: ${source.abs()} to ${target.abs()}")
  }
}

fun cleanTopLevelPackages(typeshed: Path, blackList: Set<String>) {
  val whiteList = hashSetOf<String>()

  sequenceOf(typeshed)
    .flatMap { sequenceOf(it.resolve("stdlib"), it.resolve("stubs")) }
    .flatMap { Files.newDirectoryStream(it).asSequence() }
    .filter {
      val name = it.nameWithoutExtension().lowercase()

      if (name in blackList) {
        true
      }
      else {
        whiteList.add(name)
        false
      }
    }
    .forEach { it.delete() }

  println("White list size: ${whiteList.size}")
  println("Black list size: ${blackList.size}")
}

fun Path.abs() = toAbsolutePath()
fun Path.copyRecursively(target: Path) = toFile().copyRecursively(target.toFile())
fun Path.nameWithoutExtension() = toFile().nameWithoutExtension
