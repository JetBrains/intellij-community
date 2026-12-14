// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.kdoc

import com.intellij.java.library.MavenCoordinates
import org.jetbrains.kotlin.name.FqName

/**
 * Links a sample of the Kotlin standard library to GitHub.
 * If the Kotlin stdlib version is a release version, the links will lead to the release tag.
 * Otherwise, the link will go to master.
 *
 * Note: Currently we cannot correctly deduce the exact filenames used for the samples, so we cannot link to them.
 * Instead, we link to the containing folder.
 */
internal class KotlinStdlibSampleUrlProvider : KDocSampleUrlProvider {
    override fun getSampleUrl(sampleFqName: FqName, library: MavenCoordinates): String? {
        if (library.groupId != KOTLIN_GROUP_ID || !library.artifactId.startsWith(STDLIB_ARTIFACT_PREFIX)) return null
        val segments = sampleFqName.pathSegments().map { it.asString() }
        if (segments.size < 2 || segments.first() != SAMPLES_ROOT_PACKAGE) return null

        val packageSegments = segments.takeWhile { it.first().isLowerCase() }.take(segments.size - 1)
        val ref = if (PLAIN_VERSION.matches(library.version)) "v${library.version}" else DEFAULT_BRANCH
        return "$REPOSITORY_URL/tree/$ref/$SAMPLES_SOURCE_ROOT/${packageSegments.joinToString("/")}"
    }

    private companion object {
        const val KOTLIN_GROUP_ID = "org.jetbrains.kotlin"
        const val STDLIB_ARTIFACT_PREFIX = "kotlin-stdlib"
        const val SAMPLES_ROOT_PACKAGE = "samples"
        const val REPOSITORY_URL = "https://github.com/JetBrains/kotlin"
        const val SAMPLES_SOURCE_ROOT = "libraries/stdlib/samples/test"
        const val DEFAULT_BRANCH = "HEAD"
    }
}

private val PLAIN_VERSION = Regex("""\d+(\.\d+)*""")
