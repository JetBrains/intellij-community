// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.kdoc

import com.intellij.java.library.MavenCoordinates
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Kotlin stdlib samples are not included in the distribution, so they are missing locally when viewed from
 * a different project.
 * Instead, we link to the corresponding page for the declaration on kotlinlang.org.
 */
internal class KotlinStdlibSampleUrlProvider : KDocSampleUrlProvider {
    override fun getSampleUrl(documentedDeclaration: KtDeclaration, sampleFqName: FqName, library: MavenCoordinates): String? {
        if (library.groupId != KOTLIN_GROUP_ID || !library.artifactId.startsWith(STDLIB_ARTIFACT_PREFIX)) return null
        val pagePath = getDokkaPagePath(documentedDeclaration) ?: return null
        return "$DOCUMENTATION_URL/$pagePath"
    }

    private companion object {
        const val KOTLIN_GROUP_ID = "org.jetbrains.kotlin"
        const val STDLIB_ARTIFACT_PREFIX = "kotlin-stdlib"
        const val DOCUMENTATION_URL = "https://kotlinlang.org/api/core/kotlin-stdlib"
    }
}

/**
 * Returns the path of the page that Dokka generates for the [declaration], relative to the root of the module documentation.
 * This essentially uses the same logic as used by Dokka to generate the filenames/paths.
 *
 * Returns `null` when there is no documentation for the declaration (for example, local declarations) or when
 * the path or filename would be invalid.
 */
private fun getDokkaPagePath(declaration: KtDeclaration): String? {
    if (declaration is KtParameter && !declaration.hasValOrVar()) return null

    val container = declaration.containingClassOrObject
    val packageName: FqName
    val containerNames: List<String>
    if (container != null) {
        val containerId = container.getClassId() ?: return null
        packageName = containerId.packageFqName
        containerNames = containerId.relativeClassName.pathSegments().map { it.asString() }
    } else {
        if (declaration.parent !is KtFile) return null
        packageName = declaration.containingKtFile.packageFqName
        containerNames = emptyList()
    }
    if (packageName.isRoot) return null

    val name = when (declaration) {
        is KtConstructor<*> -> container?.name
        is KtClassOrObject, is KtTypeAlias, is KtNamedFunction, is KtProperty, is KtParameter -> declaration.name
        else -> null
    } ?: return null

    val directorySegments = listOf(packageName.asString()) + containerNames.map { toDokkaFileName(it) ?: return null }
    val directory = directorySegments.joinToString("/")
    val fileName = toDokkaFileName(name) ?: return null

    return if (declaration is KtClassOrObject || declaration is KtTypeAlias) {
        "$directory/$fileName/"
    } else {
        "$directory/$fileName.html"
    }
}

/**
 * Converts [name] to a file name Dokka uses for the path or file.
 * Also escapes reserved names by wrapping them with `--`, see [DOKKA_RESERVED_FILE_NAMES].
 */
private fun toDokkaFileName(name: String): String? {
    if (!SIMPLE_NAME.matches(name)) return null
    val fileName = name.replace(UPPER_CASE_LETTER) { "-" + it.value.lowercase() }
    return if (fileName in DOKKA_RESERVED_FILE_NAMES) "--$fileName--" else fileName
}

private val SIMPLE_NAME = Regex("[A-Za-z0-9_]+")

private val UPPER_CASE_LETTER = Regex("[A-Z]")

/**
 * A list of file names that are reserved by Dokka.
 * Dokka will wrap these in `--$fileName--`.
 */
private val DOKKA_RESERVED_FILE_NAMES = setOf("index", "con", "aux", "lst", "prn", "nul", "eof", "inp", "out", "all-types")
