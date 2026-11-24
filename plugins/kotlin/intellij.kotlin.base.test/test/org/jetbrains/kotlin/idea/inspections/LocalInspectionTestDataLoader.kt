// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.FileUtil
import org.jdom.Element
import java.io.File

object LocalInspectionTestDataLoader {
    /**
     * Reads the fully qualified inspection class name from [inspectionFileName].
     * Searches the directory of [testFile] and its parents. Exactly one matching file must exist.
     */
    fun loadInspectionClassName(testFile: File, inspectionFileName: String = ".inspection"): String {
        val candidateFiles = mutableListOf<File>()
        var current: File? = testFile.parentFile
        while (current != null) {
            val candidate = File(current, inspectionFileName)
            if (candidate.exists()) {
                candidateFiles.add(candidate)
            }
            current = current.parentFile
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

        return FileUtil.loadFile(candidateFiles[0]).trim { it <= ' ' }
    }

    /**
     * Finds the names of the extra files copied with [mainFile].
     * For `sample.kt`, reads numbered siblings such as `sample.1.kt` and `sample.2.java` in order.
     * Stops at the first number with zero or multiple matches. Excludes files ending in `.after`.
     * Also includes all sibling `*.lib.kt` files as shared sources.
     */
    fun findExtraFileNames(mainFile: File): List<String> {
        var i = 1
        val extraFileNames = mutableListOf<String>()
        extraFileLoop@ while (true) {
            val extra = File(mainFile.parent).listFiles { _, name ->
                name.startsWith(FileUtil.getNameWithoutExtension(mainFile) + "." + i + ".")
                        && !name.endsWith(".after")
            }
            if (extra != null && extra.size == 1) {
                val extraFile = extra[0]
                if (extraFile.exists()) {
                    extraFileNames += extraFile.name
                    i++
                    continue@extraFileLoop
                }
            }
            break
        }
        val parentFile = mainFile.parentFile
        if (parentFile != null) {
            for (file in parentFile.walkTopDown().maxDepth(1)) {
                if (file.name.endsWith(".lib.kt")) {
                    extraFileNames += file.name
                }
            }
        }
        return extraFileNames
    }

    /**
     * Loads `sample.settings.xml` for `sample.kt`, falling back to the sibling `settings.xml`.
     * Returns `null` when neither file exists.
     */
    fun loadInspectionSettings(testFile: File): Element? = listOf(
        testFile.resolveSibling("${testFile.nameWithoutExtension}.settings.xml"),
        testFile.resolveSibling("settings.xml")
    ).firstOrNull { it.exists() }?.let { JDOMUtil.load(it) }
}
