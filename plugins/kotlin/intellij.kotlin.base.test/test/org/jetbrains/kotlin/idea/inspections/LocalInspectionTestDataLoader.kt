// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.openapi.util.JDOMUtil
import org.jdom.Element
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

object LocalInspectionTestDataLoader {
    /**
     * Reads the fully qualified inspection class name from [inspectionFileName].
     * Searches the directory of [testFile] and its parents. Exactly one matching file must exist.
     */
    fun loadInspectionClassName(testFile: Path, inspectionFileName: String = ".inspection"): String {
        val candidateFiles = mutableListOf<Path>()
        var current: Path? = testFile.parent
        while (current != null) {
            val candidate = current.resolve(inspectionFileName)
            if (candidate.exists()) {
                candidateFiles.add(candidate)
            }
            current = current.parent
        }

        if (candidateFiles.isEmpty()) {
            throw AssertionError(
                "$inspectionFileName file is not found for " + testFile +
                        "\nAdd it to base directory of test data. It should contain fully-qualified name of inspection class."
            )
        }
        if (candidateFiles.size > 1) {
            throw AssertionError(
                "Several $inspectionFileName files are available for " + testFile +
                        "\nPlease remove some of them\n" + candidateFiles
            )
        }

        return candidateFiles[0].readText(Charset.defaultCharset()).trim { it <= ' ' }
    }

    /**
     * Finds the names of the extra files copied with [mainFile].
     * For `sample.kt`, reads numbered siblings such as `sample.1.kt` and `sample.2.java` in order.
     * Stops at the first number with zero or multiple matches. Excludes files ending in `.after`.
     * Also includes all sibling `*.lib.kt` files as shared sources.
     */
    fun findExtraFileNames(mainFile: Path): List<String> {
        var i = 1
        val extraFileNames = mutableListOf<String>()
        extraFileLoop@ while (true) {
            val extra = Files.newDirectoryStream(mainFile.parent) { file ->
                val name = file.name
                name.startsWith(mainFile.nameWithoutExtension + "." + i + ".")
                        && !name.endsWith(".after")
            }.use { it.toList() }
            if (extra.size == 1) {
                val extraFile = extra[0]
                if (extraFile.exists()) {
                    extraFileNames += extraFile.name
                    i++
                    continue@extraFileLoop
                }
            }
            break
        }
        val parentFile = mainFile.parent
        if (parentFile != null) {
            Files.newDirectoryStream(parentFile).use { files ->
                for (file in files) {
                    if (file.name.endsWith(".lib.kt")) {
                        extraFileNames += file.name
                    }
                }
            }
        }
        return extraFileNames
    }

    /**
     * Loads `sample.settings.xml` for `sample.kt`, falling back to the sibling `settings.xml`.
     * Returns `null` when neither file exists.
     */
    fun loadInspectionSettings(testFile: Path): Element? = listOf(
        testFile.resolveSibling("${testFile.nameWithoutExtension}.settings.xml"),
        testFile.resolveSibling("settings.xml")
    ).firstOrNull { it.exists() }?.let { JDOMUtil.load(it) }
}
