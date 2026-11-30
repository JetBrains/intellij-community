// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.poetry

import com.intellij.codeInspection.util.InspectionMessage
import com.intellij.psi.PsiFile
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.jetbrains.python.inspections.dependencies.DependenciesPsiProvider
import com.jetbrains.python.inspections.dependencies.DependencyMap
import com.intellij.python.requirements.parser.PyRequirementParser
import com.jetbrains.python.packaging.PyPackageName
import com.jetbrains.python.psi.getStringOrNull
import com.intellij.python.pyproject.model.evolution.findEvoPyProjectIfReady
import org.jetbrains.annotations.ApiStatus
import org.toml.lang.TomlLanguage
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlKeyValue
import org.toml.lang.psi.TomlLiteral
import org.toml.lang.psi.TomlTable

private val poetryGroupRegex = Regex("""^tool\.poetry\.group\.[^.]*\.dependencies$""")
private val legacyPoetryDependencyHeaders = setOf("tool.poetry.dependencies", "tool.poetry.dev-dependencies")

@ApiStatus.Internal
fun parseLegacyPoetryDependencies(file: TomlFile): DependencyMap =
  file
    .children
    .filterIsInstance<TomlTable>()
    .filter {
      it.header.key?.text?.let { text ->
        text in legacyPoetryDependencyHeaders || poetryGroupRegex matches text
      } == true
    }
    .flatMap { it.children.filterIsInstance<TomlKeyValue>() }
    .mapNotNull { keyValue ->
      val name = keyValue.key.text
      val versionString =
        (keyValue.value as? TomlLiteral)?.getStringOrNull()
        ?: return@mapNotNull null

      // Poetry reads a version without an operator as an exact version.
      val constraint = if (versionString.firstOrNull()?.isDigit() == true) "==$versionString" else versionString
      val normalizedName = PyPackageName.normalizePackageName(name)
      (PyRequirementParser.fromLine("$name$constraint")?.takeIf { it.name == normalizedName }
       ?: PyRequirementParser.fromLine(name))
        ?.let { pyRequirement -> pyRequirement to keyValue }
    }
    .toMap()

internal class LegacyPoetryDependenciesPsiProvider : DependenciesPsiProvider<TomlFile>(
  TomlFile::class.java,
  TomlLanguage
) {
  override fun provideDependencies(file: TomlFile): DependencyMap? {
    if (file.name != PY_PROJECT_TOML || !isPoetryProject(file)) {
      return null
    }

    return parseLegacyPoetryDependencies(file)
  }

  override val emptyFileInspectionMessage: @InspectionMessage String? = null

  private fun isPoetryProject(psiFile: PsiFile) =
    psiFile.findEvoPyProjectIfReady(mainForOrphans = false)?.interpreter?.isPoetry == true
}
