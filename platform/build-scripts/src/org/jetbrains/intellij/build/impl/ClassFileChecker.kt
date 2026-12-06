// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.util.lang.JavaVersion
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.Span
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.forEachConcurrent
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileVisitOption
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.EnumSet
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipException
import kotlin.io.path.invariantSeparatorsPathString

/**
 * The rules of [checkClassFiles]: the version rules and the forbidden sub-paths.
 *
 * A key of [versions] is a path prefix relative to the check root, and its value is the highest Java version of a class
 * file below it, such as `"1.8"` or `"25"`. The path of an entry in a jar is `<jar path>!/<entry name>`, so the prefix of
 * a jar covers every class in it. The longest prefix wins. The empty prefix `""` is the default rule, and the map must
 * have it. A rule with the default version is an error. An empty version ignores the classes below the prefix.
 *
 * [forbiddenSubPaths] are texts that the path of a class file must not contain, such as `"license"`. For an entry of a
 * jar, the check reads the entry name. [forbiddenSubPathExceptions] are full class paths or path prefixes that the
 * forbidden sub-paths do not cover, such as `"plugins/sample/lib/sample.jar!/com/sample/license/"`.
 *
 * [readClassFileRules] reads the rules of a product from its rule files.
 */
@ApiStatus.Internal
class ClassFileRules(
  @JvmField val versions: Map<String, String> = emptyMap(),
  @JvmField val forbiddenSubPaths: List<String> = emptyList(),
  @JvmField val forbiddenSubPathExceptions: List<String> = emptyList(),
) {
  val isEmpty: Boolean
    get() = versions.isEmpty() && forbiddenSubPaths.isEmpty()
}

/**
 * The form of one rule file. Each key is optional, and another key is an error.
 *
 * ```json
 * {
 *   "versions": {"": "25", "lib/util_rt.jar": "1.8"},
 *   "forbiddenSubPaths": ["license"],
 *   "forbiddenSubPathExceptions": ["plugins/grazie/lib/intellij.grazie.core.jar!/ai/grazie/license/"]
 * }
 * ```
 */
@Serializable
private class ClassFileRuleFile(
  @JvmField val versions: Map<String, String> = emptyMap(),
  @JvmField val forbiddenSubPaths: List<String> = emptyList(),
  @JvmField val forbiddenSubPathExceptions: List<String> = emptyList(),
)

/**
 * Reads the rule files of a product, in order, into one [ClassFileRules]. The form of a file is that of [ClassFileRuleFile].
 *
 * The version rules of all files make one map, and a prefix in two files is an error. The lists of all files are joined.
 * The Bazel validation of a distribution reads the same files with `dist check-class-files`.
 *
 * Each file must be an absolute path. A build under `bazel run` starts in the runfiles directory, so a relative path
 * names no rule file of the checkout. A [Path] is also an [Iterable] of its name elements, so `list + path` adds the
 * names, not the path, and this check refuses them.
 */
@ApiStatus.Internal
fun readClassFileRules(files: List<Path>): ClassFileRules {
  val versions = LinkedHashMap<String, String>()
  val versionFiles = HashMap<String, Path>()
  val forbiddenSubPaths = ArrayList<String>()
  val forbiddenSubPathExceptions = ArrayList<String>()
  for (file in files) {
    if (!file.isAbsolute) {
      throw ClassFileCheckError("the rule file $file is not an absolute path")
    }
    val ruleFile = try {
      Json.decodeFromString(ClassFileRuleFile.serializer(), Files.readString(file))
    }
    catch (e: SerializationException) {
      throw ClassFileCheckError("$file is not a rule file: ${e.message}")
    }
    for ((prefix, version) in ruleFile.versions) {
      val other = versionFiles.put(prefix, file)
      if (other != null) {
        throw ClassFileCheckError("the version rule \"$prefix\" is in two rule files: $other, $file")
      }
      versions.put(prefix, version)
    }
    forbiddenSubPaths.addAll(ruleFile.forbiddenSubPaths)
    forbiddenSubPathExceptions.addAll(ruleFile.forbiddenSubPathExceptions)
  }
  return ClassFileRules(versions = versions, forbiddenSubPaths = forbiddenSubPaths, forbiddenSubPathExceptions = forbiddenSubPathExceptions)
}

/**
 * Checks the `.class` files below [root], in directories and in `.jar` and `.zip` files, also in a jar inside a jar, against
 * [rules]. [root] can be a directory or one jar. The check follows links.
 *
 * The version check skips `module-info.class` and the classes below `META-INF/versions/`. With version rules, it fails when
 * it finds no class, and when a version rule matches no class.
 */
@ApiStatus.Internal
fun checkClassFiles(rules: ClassFileRules, root: Path) {
  spanBuilder("verify class files")
    .setAttribute("ruleCount", rules.versions.size.toLong())
    .setAttribute("forbiddenSubPathCount", rules.forbiddenSubPaths.size.toLong())
    .setAttribute("forbiddenSubPathExceptionsCount", rules.forbiddenSubPathExceptions.size.toLong())
    .setAttribute("root", root.toString())
    .use { span ->
      val versionRules = versionRules(rules.versions)
      val checker = ClassFileChecker(versionRules = versionRules,
                                     forbiddenSubPaths = rules.forbiddenSubPaths,
                                     forbiddenSubPathExceptions = rules.forbiddenSubPathExceptions)
      val errors = ConcurrentLinkedQueue<String>()
      if (Files.isDirectory(root)) {
        // follow links, so a symlinked directory is checked like a real one
        val files = Files.walk(root, FileVisitOption.FOLLOW_LINKS).use { stream -> stream.filter { !Files.isDirectory(it) }.toList() }
        files.forEachConcurrent { file ->
          checker.visitFile(file = file, relativePath = root.relativize(file).invariantSeparatorsPathString, errors = errors)
        }
      }
      else {
        checker.visitFile(file = root, relativePath = "", errors = errors)
      }

      if (versionRules.isNotEmpty() && checker.checkedClassCount.get() == 0) {
        throw ClassFileCheckError("no class file under $root")
      }

      val errorList = errors.sorted()
      span
        .setAttribute("checkedClasses", checker.checkedClassCount.get().toLong())
        .setAttribute("checkedJarCount", checker.checkedJarCount.get().toLong())
        .setAttribute(AttributeKey.stringArrayKey("errors"), errorList)
      if (errorList.isNotEmpty()) {
        throw ClassFileCheckError("${errorList.size} problems in the class files under $root. The first 5:\n" +
                                  errorList.take(5).joinToString("\n"), errorList)
      }

      val unusedRules = versionRules.filter { !it.wasUsed }.map { it.path }.sorted()
      if (unusedRules.isNotEmpty()) {
        throw ClassFileCheckError("the version rules match no class file: ${unusedRules.joinToString { "\"$it\"" }}")
      }
    }
}

/** The version rules, the longest prefix first, after the checks of the rule set. The default rule is the last one. */
private fun versionRules(versions: Map<String, String>): List<Rule> {
  if (versions.isEmpty()) {
    return emptyList()
  }

  val defaultVersion = versions.get("") ?: throw ClassFileCheckError("the version rules have no default rule \"\"")
  val redundant = versions.filter { (path, version) -> path.isNotEmpty() && classVersion(path, version) == classVersion("", defaultVersion) }.keys.sorted()
  if (redundant.isNotEmpty()) {
    throw ClassFileCheckError("the version rules repeat the default version: ${redundant.joinToString { "\"$it\"" }}")
  }
  return versions.map { (path, version) -> Rule(path = path, version = classVersion(path, version)) }.sortedByDescending { it.path.length }
}

class ClassFileCheckError(message: String, @JvmField val errors: Collection<String> = emptyList()) : Exception(message)

private val READ = EnumSet.of(StandardOpenOption.READ)

private class ClassFileChecker(private val versionRules: List<Rule>,
                               private val forbiddenSubPaths: List<String>,
                               private val forbiddenSubPathExceptions: List<String>) {
  val checkedJarCount = AtomicInteger()
  val checkedClassCount = AtomicInteger()

  fun visitFile(file: Path, relativePath: String, errors: MutableCollection<String>) {
    val fullPath = file.toString()
    if (fullPath.endsWith(".zip") || fullPath.endsWith(".jar")) {
      visitZip(zipPath = fullPath, zipRelPath = relativePath, file = ZipFile(FileChannel.open(file, READ)), errors = errors)
    }
    else if (fullPath.endsWith(".class")) {
      checkIfSubPathIsForbidden(relativePath, errors)

      val contentCheckRequired = versionRules.isNotEmpty() && !fullPath.endsWith("module-info.class") && !isMultiVersion(fullPath)
      if (contentCheckRequired) {
        Files.newInputStream(file).buffered(32).use {
          checkVersion(path = relativePath, stream = it, errors = errors)
        }
      }
    }
  }

  // use ZipFile - avoid a lot of small lookups to read entry headers (ZipFile uses central directory)
  private fun visitZip(zipPath: String, zipRelPath: String, file: ZipFile, errors: MutableCollection<String>) {
    file.use {
      checkedJarCount.incrementAndGet()
      val entries = file.entries
      while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        if (entry.isDirectory) {
          continue
        }

        val name = entry.name
        if (name.endsWith(".zip") || name.endsWith(".jar")) {
          val childZipPath = "$zipPath!/$name"
          try {
            visitZip(zipPath = childZipPath,
                     zipRelPath = join(zipRelPath, name),
                     file = ZipFile(SeekableInMemoryByteChannel(file.getInputStream(entry).readAllBytes())),
                     errors = errors)
          }
          catch (e: ZipException) {
            throw RuntimeException("Cannot read $childZipPath", e)
          }
        }
        else if (name.endsWith(".class")) {
          val relativePath = join(zipRelPath, name)

          checkIfSubPathIsForbidden(reportedPath = relativePath, classFilePath = name, errors = errors)

          val contentCheckRequired = versionRules.isNotEmpty() && !name.endsWith("module-info.class") && !isMultiVersion(name)
          if (contentCheckRequired) {
            checkVersion(path = relativePath, stream = file.getInputStream(entry), errors = errors)
          }
        }
      }
    }
  }

  private fun checkIfSubPathIsForbidden(reportedPath: String, errors: MutableCollection<String>, classFilePath: String = reportedPath) {
    if (matchesForbiddenSubPathException(reportedPath) || matchesForbiddenSubPathException(classFilePath)) {
      Span.current().addEvent("$reportedPath is explicitly allowed and will be excepted from the forbidden sub paths check.")
      return
    }

    for (f in forbiddenSubPaths) {
      if (classFilePath.contains(f)) {
        errors.add("$reportedPath: .class file has a forbidden sub-path: $f")
      }
    }
  }

  private fun matchesForbiddenSubPathException(path: String): Boolean {
    return forbiddenSubPathExceptions.contains(path) || forbiddenSubPathExceptions.any { path.startsWith(it) }
  }

  private fun checkVersion(path: String, stream: InputStream, errors: MutableCollection<String>) {
    checkedClassCount.incrementAndGet()

    // the magic number, the minor version and the major version
    val header = stream.readNBytes(8)
    if (header.size != 8 || ByteBuffer.wrap(header).getInt() != 0xCAFEBABE.toInt()) {
      errors.add("$path: invalid .class file header")
      return
    }

    val major = header[7].toInt() and 0xff
    if (major < 44 || major >= 100) {
      errors.add("$path: suspicious .class file version: $major")
      return
    }

    val rule = versionRules.first { it.path.isEmpty() || path.startsWith(it.path) }
    rule.wasUsed = true
    val expected = rule.version
    @Suppress("ConvertTwoComparisonsToRangeCheck")
    if (expected > 0 && major > expected) {
      errors.add("$path: .class file version $major exceeds expected $expected")
    }
  }
}

private fun isMultiVersion(path: String): Boolean {
  return path.startsWith("META-INF/versions/") ||
         path.contains("/META-INF/versions/") ||
         (SystemInfoRt.isWindows && path.contains("\\META-INF\\versions\\"))
}

/** The highest class file major version of the Java version [version] of the rule [path], or -1 for an empty version. Java 1.1 is 45. */
private fun classVersion(path: String, version: String): Int {
  if (version.isEmpty()) {
    return -1
  }
  try {
    return JavaVersion.parse(version).feature + 44
  }
  catch (_: IllegalArgumentException) {
    throw ClassFileCheckError("the version rule \"$path\" has the invalid Java version \"$version\"")
  }
}

/** The path of an entry inside a zip that is itself an entry: `outer.jar!/inner.class`. */
private fun join(prefix: String, suffix: String) = if (prefix.isEmpty()) suffix else "$prefix!/$suffix"

private data class Rule(@JvmField val path: String, @JvmField val version: Int) {
  @Volatile
  @JvmField
  var wasUsed = false
}
