// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.kdoc

import com.intellij.java.library.MavenCoordinates
import org.jetbrains.kotlin.lexer.KtTokens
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
import org.jetbrains.kotlin.psi.psiUtil.visibilityModifierTypeOrDefault

/**
 * Kotlinx libraries and stdlib samples are not bundled to the library JAR, so the IDE cannot display them.
 * Instead, we link to the kotlinlang.org page of the corresponding declaration, which contains samples
 * rendered by Dokka.
 */
internal class KotlinlangSampleUrlProvider : KDocSampleUrlProvider {
    override fun getSampleUrl(documentedDeclaration: KtDeclaration, sampleFqName: FqName, library: MavenCoordinates): String? {
        for (documentedLibrary in DOCUMENTED_LIBRARIES) {
            val moduleUrl = documentedLibrary.getModuleUrl(library) ?: continue
            if (!documentedLibrary.hasPageFor(documentedDeclaration)) return null
            val pagePath = getDokkaPagePath(documentedDeclaration) ?: return null
            return "$moduleUrl/$pagePath"
        }
        return null
    }
}

/**
 * A library for which we redirect samples to kotlinlang.org.
 * Each of its [modules] has the documentation at `<rootUrl>/<module>`.
 * If [hasVersionedPages] is enabled, the library is also accessible with the version in the path `<rootUrl>/<major.minor>/<module>`.
 *
 * Each library has its own Dokka settings for which declarations are documented and can be configured using
 * - [documentsProtected] if Dokka is configured to also include protected declarations
 * - [skipsDeprecated] if Dokka is configured to skip deprecated declarations
 * - [suppressedPackages] if Dokka is configured to skip certain packages
 */
private class DocumentedLibrary(
    val groupId: String,
    val rootUrl: String,
    val modules: List<String>,
    val hasVersionedPages: Boolean = false,
    val documentsProtected: Boolean = false,
    val skipsDeprecated: Boolean = false,
    val suppressedPackages: Regex? = null,
) {
    /**
     * Returns the URL of the [modules] documentation for the [library], or `null` when this library does not contain the artifact.
     */
    fun getModuleUrl(library: MavenCoordinates): String? {
        if (library.groupId != groupId) return null
        val artifactId = library.artifactId

        // Find the best/longest module match
        val module = modules.filter {
            artifactId == it || artifactId.startsWith("$it-")
        }.maxByOrNull { it.length } ?: return null

        val minorVersion = RELEASE_VERSION.matchEntire(library.version)?.groupValues?.get(1)
        return if (hasVersionedPages && minorVersion != null) {
            "$rootUrl/$minorVersion/$module"
        } else {
            "$rootUrl/$module"
        }
    }

    /**
     * Returns `true` if there is a Dokka page for the [declaration] based on the settings of this library.
     */
    fun hasPageFor(declaration: KtDeclaration): Boolean {
        val packageName = declaration.containingKtFile.packageFqName
        // Internal packages are excluded
        if (packageName.pathSegments().any { it.asString() == INTERNAL_PACKAGE_NAME }) return false
        // Exclude suppressed packages that do not get a Dokka page
        if (suppressedPackages?.matches(packageName.asString()) == true) return false
        return generateSequence(declaration) {
            it.containingClassOrObject
        }.all { isDocumented(it) }
    }

    private fun isDocumented(declaration: KtDeclaration): Boolean {
        val visibility = declaration.visibilityModifierTypeOrDefault()
        if (visibility != KtTokens.PUBLIC_KEYWORD && !(documentsProtected && visibility == KtTokens.PROTECTED_KEYWORD)) return false
        return !skipsDeprecated || declaration.annotationEntries.none { it.shortName?.asString() == DEPRECATED_ANNOTATION_NAME }
    }
}

private const val DEPRECATED_ANNOTATION_NAME = "Deprecated"

private const val INTERNAL_PACKAGE_NAME = "internal"

/**
 * Matches a release version, such as `2.4.10`, and captures its minor version, such as `2.4`.
 */
private val RELEASE_VERSION = Regex("""(\d+\.\d+)(\.\d+)*""")

private val DOCUMENTED_LIBRARIES = listOf(
    // Only kotlin-stdlib has samples. kotlin-test and kotlin-reflect 2.5.0 have no samples.
    DocumentedLibrary(
        groupId = "org.jetbrains.kotlin",
        rootUrl = "https://kotlinlang.org/api/core",
        modules = listOf("kotlin-stdlib", "kotlin-test", "kotlin-reflect"),
        hasVersionedPages = true,
        documentsProtected = true,
    ),
    // kotlin-metadata-jvm 2.5.0 has no samples.
    DocumentedLibrary(
        groupId = "org.jetbrains.kotlin",
        rootUrl = "https://kotlinlang.org/api/kotlinx-metadata-jvm",
        modules = listOf("kotlin-metadata-jvm"),
    ),
    // kotlinx.coroutines 1.11.0 has no samples.
    DocumentedLibrary(
        groupId = "org.jetbrains.kotlinx",
        rootUrl = "https://kotlinlang.org/api/kotlinx.coroutines",
        modules = listOf(
            "kotlinx-coroutines-android", "kotlinx-coroutines-core", "kotlinx-coroutines-debug", "kotlinx-coroutines-guava",
            "kotlinx-coroutines-javafx", "kotlinx-coroutines-jdk9", "kotlinx-coroutines-play-services", "kotlinx-coroutines-reactive",
            "kotlinx-coroutines-reactor", "kotlinx-coroutines-rx2", "kotlinx-coroutines-rx3", "kotlinx-coroutines-slf4j",
            "kotlinx-coroutines-swing", "kotlinx-coroutines-test",
        ),
    ),
    // kotlinx.serialization 1.13.0 has no samples.
    DocumentedLibrary(
        groupId = "org.jetbrains.kotlinx",
        rootUrl = "https://kotlinlang.org/api/kotlinx.serialization",
        modules = listOf(
            "kotlinx-serialization-cbor", "kotlinx-serialization-core", "kotlinx-serialization-hocon", "kotlinx-serialization-json",
            "kotlinx-serialization-json-io", "kotlinx-serialization-json-okio", "kotlinx-serialization-properties",
            "kotlinx-serialization-protobuf",
        ),
        skipsDeprecated = true,
    ),
    DocumentedLibrary(
        groupId = "org.jetbrains.kotlinx",
        rootUrl = "https://kotlinlang.org/api/kotlinx-datetime",
        modules = listOf("kotlinx-datetime", "kotlinx-datetime-zoneinfo"),
        skipsDeprecated = true,
    ),
    DocumentedLibrary(
        groupId = "org.jetbrains.kotlinx",
        rootUrl = "https://kotlinlang.org/api/kotlinx-io",
        modules = listOf("kotlinx-io-bytestring", "kotlinx-io-core", "kotlinx-io-okio"),
        suppressedPackages = Regex(".*unsafe.*"),
    ),
    // kotlinx.collections.immutable 0.5.2 has no samples.
    DocumentedLibrary(
        groupId = "org.jetbrains.kotlinx",
        rootUrl = "https://kotlinlang.org/api/kotlinx.collections.immutable",
        modules = listOf("kotlinx-collections-immutable"),
        skipsDeprecated = true,
    ),
)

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
        "$directory/$fileName/index.html"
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
