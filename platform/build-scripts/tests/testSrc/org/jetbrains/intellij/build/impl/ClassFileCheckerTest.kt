// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.platform.bazel.runfiles.BazelLabel
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.jetbrains.intellij.build.ideaCommunityClassFileRules
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

/**
 * Runs the shared cases of `community/build/class-file-rules/testdata/cases.json`. The tests of `dist check-class-files`
 * run the same cases, so the two checkers give the same answers.
 *
 * A case has the rule files `rules`, the files `files` below the check root, and the expected `problems` or the expected
 * text of a `failure`. A file is `{"class": <major version>}`, `{"text": <content>}`, or `{"jar": {<entry>: <file>}}`.
 */
class ClassFileCheckerTest {
  @TestFactory
  fun `the shared cases`(): List<DynamicTest> {
    return Json.parseToJsonElement(casesFile().readText()).jsonArray.map { element ->
      val case = element.jsonObject
      DynamicTest.dynamicTest(case.getValue("name").jsonPrimitive.content) { runCase(case) }
    }
  }

  @Test
  fun `a relative rule file is refused`() {
    assertThatThrownBy { readClassFileRules(listOf(Path.of("mnt"))) }
      .isInstanceOf(ClassFileCheckError::class.java)
      .hasMessage("the rule file mnt is not an absolute path")
  }

  @Test
  fun `the IDEA Community rules read from an absolute home outside the working directory`(@TempDir home: Path) {
    val files = ideaCommunityClassFileRules(home)
    assertThat(files).containsExactly(
      home.resolve("build/class-file-rules/platform.json"),
      home.resolve("build/class-file-rules/idea-community.json"),
    )
    files.get(0).parent.createDirectories()
    files.get(0).writeText("""{"versions": {"": "25"}}""")
    files.get(1).writeText("""{"versions": {"plugins/a/lib/rt.jar": "1.8"}, "forbiddenSubPaths": ["license"]}""")

    val rules = readClassFileRules(files)
    assertThat(rules.versions).containsOnlyKeys("", "plugins/a/lib/rt.jar")
    assertThat(rules.forbiddenSubPaths).containsExactly("license")
  }

  @OptIn(kotlin.io.path.ExperimentalPathApi::class)
  private fun runCase(case: JsonObject) {
    val directory = Files.createTempDirectory("class-file-checker")
    try {
      val ruleFiles = case.getValue("rules").jsonArray.mapIndexed { index, rules ->
        directory.resolve("rules-$index.json").also { it.writeText(rules.toString()) }
      }
      val root = directory.resolve("root")
      for ((path, file) in case.getValue("files").jsonObject) {
        val target = root.resolve(path)
        target.parent.createDirectories()
        target.writeBytes(fileBytes(file.jsonObject))
      }

      val failure = case.get("failure")?.jsonPrimitive?.content
      val problems = case.get("problems")?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
      val check = { checkClassFiles(rules = readClassFileRules(ruleFiles), root = root) }
      when {
        failure != null -> assertThatThrownBy(check).isInstanceOf(ClassFileCheckError::class.java).hasMessageContaining(failure)
        problems.isEmpty() -> check()
        else -> assertThatThrownBy(check).isInstanceOfSatisfying(ClassFileCheckError::class.java) { error ->
          assertThat(error.errors).containsExactlyElementsOf(problems)
        }
      }
    }
    finally {
      directory.deleteRecursively()
    }
  }
}

private fun casesFile(): Path {
  if (BazelRunfiles.isRunningFromBazel) {
    return BazelRunfiles.getFileByLabel(BazelLabel.fromString("@community//build/class-file-rules:testdata/cases.json"))
  }
  return COMMUNITY_ROOT.communityRoot.resolve("build/class-file-rules/testdata/cases.json")
}

private fun fileBytes(file: JsonObject): ByteArray {
  file.get("class")?.let { major ->
    return byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, 0, major.jsonPrimitive.int.toByte(), 0, 0)
  }
  file.get("text")?.let { text ->
    return text.jsonPrimitive.content.toByteArray()
  }
  return jarBytes(file.getValue("jar").jsonObject)
}

private fun jarBytes(entries: Map<String, JsonElement>): ByteArray {
  val bytes = ByteArrayOutputStream()
  ZipOutputStream(bytes).use { zip ->
    for ((name, file) in entries) {
      zip.putNextEntry(ZipEntry(name))
      zip.write(fileBytes(file.jsonObject))
      zip.closeEntry()
    }
  }
  return bytes.toByteArray()
}
