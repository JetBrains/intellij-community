// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.kdoc

import com.intellij.java.library.MavenCoordinates
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.name.FqName
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class KotlinStdlibSampleUrlProviderTest {
    private val provider = KotlinStdlibSampleUrlProvider()

    @Test
    fun `provider is registered`() {
        assertNotNull(KDocSampleUrlProvider.EP_NAME.findExtension(KotlinStdlibSampleUrlProvider::class.java))
    }

    @Test
    fun `release version links to the folder at the release tag`() {
        assertEquals(
            "$REPOSITORY/tree/v2.5.0/libraries/stdlib/samples/test/samples/collections",
            url("samples.collections.Collections.Elements.elementAt", stdlib("2.5.0")),
        )
    }

    @Test
    fun `nested package links to the nested folder`() {
        assertEquals(
            "$REPOSITORY/tree/v2.5.0/libraries/stdlib/samples/test/samples/concurrent/atomics",
            url("samples.concurrent.atomics.AtomicInt.load", stdlib("2.5.0")),
        )
    }

    @Test
    fun `top-level sample function links to the folder of its package`() {
        assertEquals(
            "$REPOSITORY/tree/v2.5.0/libraries/stdlib/samples/test/samples/contracts",
            url("samples.contracts.returnsContract", stdlib("2.5.0")),
        )
    }

    @Test
    fun `other stdlib artifact uses the same folder`() {
        assertEquals(
            "$REPOSITORY/tree/v1.9.0/libraries/stdlib/samples/test/samples/streams",
            url("samples.streams.Streams.toList", MavenCoordinates("org.jetbrains.kotlin", "kotlin-stdlib-jdk8", "1.9.0")),
        )
    }

    @Test
    fun `pre-release version links to the default branch`() {
        assertEquals(
            "$REPOSITORY/tree/HEAD/libraries/stdlib/samples/test/samples/collections",
            url("samples.collections.Collections.Elements.elementAt", stdlib("2.5.0-RC2")),
        )
    }

    @Test
    fun `dev version links to the default branch`() {
        assertEquals(
            "$REPOSITORY/tree/HEAD/libraries/stdlib/samples/test/samples/collections",
            url("samples.collections.Collections.Elements.elementAt", stdlib("2.5.20-dev-6710")),
        )
    }

    @Test
    fun `snapshot version links to the default branch`() {
        assertEquals(
            "$REPOSITORY/tree/HEAD/libraries/stdlib/samples/test/samples/collections",
            url("samples.collections.Collections.Elements.elementAt", stdlib("2.5.255-SNAPSHOT")),
        )
    }

    @Test
    fun `sample outside the samples package gets no URL`() {
        assertNull(url("kotlin.collections.Samples.elementAt", stdlib("2.5.0")))
    }

    @Test
    fun `other library gets no URL`() {
        assertNull(url("samples.collections.Collections.Elements.elementAt", MavenCoordinates("org.jetbrains.kotlinx", "kotlinx-datetime", "0.6.1")))
    }

    @Test
    fun `other artifact of the Kotlin group gets no URL`() {
        assertNull(url("samples.collections.Collections.Elements.elementAt", MavenCoordinates("org.jetbrains.kotlin", "kotlin-test", "2.5.0")))
    }

    private fun url(sampleFqName: String, library: MavenCoordinates): String? = provider.getSampleUrl(FqName(sampleFqName), library)

    private fun stdlib(version: String): MavenCoordinates = MavenCoordinates("org.jetbrains.kotlin", "kotlin-stdlib", version)

    private companion object {
        const val REPOSITORY = "https://github.com/JetBrains/kotlin"
    }
}
