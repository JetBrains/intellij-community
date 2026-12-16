// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.kdoc

import com.intellij.java.library.MavenCoordinates
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Each expected URL is a page that exists on kotlinlang.org.
 */
@TestApplication
class KotlinStdlibSampleUrlProviderTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val provider = KotlinStdlibSampleUrlProvider()

    @Test
    fun `provider is registered`() {
        assertNotNull(KDocSampleUrlProvider.EP_NAME.findExtension(KotlinStdlibSampleUrlProvider::class.java))
    }

    @Test
    fun `top-level function links to its page in the package`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.collections/list-of.html",
            url("package kotlin.collections\n/** @sample s */\npublic fun <T> listOf(vararg elements: T): List<T> = TODO()"),
        )
    }

    @Test
    fun `extension function links to its page in the package`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.collections/each-count.html",
            url("package kotlin.collections\n/** @sample s */\npublic fun <K> Grouping<*, K>.eachCount(): Map<K, Int> = TODO()"),
        )
    }

    @Test
    fun `member function links to its page in the directory of the class`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.collections/-mutable-list/add.html",
            url("package kotlin.collections\npublic interface MutableList<E> {\n/** @sample s */\nfun add(element: E): Boolean\n}"),
        )
    }

    @Test
    fun `class links to its directory`() {
        assertEquals(
            "$DOCUMENTATION/kotlin/-pair/",
            url("package kotlin\n/** @sample s */\npublic data class Pair<out A, out B>(val first: A, val second: B)"),
        )
    }

    @Test
    fun `type alias links to its directory`() {
        assertEquals(
            "$DOCUMENTATION/kotlin/-throws/",
            url("package kotlin\n/** @sample s */\npublic typealias Throws = kotlin.jvm.Throws"),
        )
    }

    @Test
    fun `constructor links to the page with the name of its class`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.collections/-array-list/-array-list.html",
            url("package kotlin.collections\npublic class ArrayList<E> {\n/** @sample s */\nconstructor()\n}"),
        )
    }

    @Test
    fun `member of a companion object links to the directory of the companion`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.time/-instant/-companion/parse.html",
            url("package kotlin.time\npublic class Instant {\ncompanion object {\n/** @sample s */\nfun parse(input: String): Instant = TODO()\n}\n}"),
        )
    }

    @Test
    fun `named companion object links to the directory with its name`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.random/-random/-default/",
            url("package kotlin.random\npublic abstract class Random {\n/** @sample s */\ncompanion object Default : Random()\n}"),
        )
    }

    @Test
    fun `enum entry links to its directory`() {
        assertEquals(
            "$DOCUMENTATION/kotlin/-lazy-thread-safety-mode/-s-y-n-c-h-r-o-n-i-z-e-d/",
            url("package kotlin\npublic enum class LazyThreadSafetyMode {\n/** @sample s */\nSYNCHRONIZED,\nNONE,\n}"),
        )
    }

    @Test
    fun `enum entry in a nested class keeps the underscore`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.io.encoding/-base64/-padding-option/-p-r-e-s-e-n-t_-o-p-t-i-o-n-a-l/",
            url("package kotlin.io.encoding\npublic class Base64 {\npublic enum class PaddingOption {\n/** @sample s */\nPRESENT_OPTIONAL,\n}\n}"),
        )
    }

    @Test
    fun `property of a primary constructor links to its page in the directory of the class`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.time/-instant/epoch-seconds.html",
            url("package kotlin.time\npublic class Instant internal constructor(\n/** @sample s */\npublic val epochSeconds: Long,\n)"),
        )
    }

    @Test
    fun `property of a nested class links to its page in the nested directory`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.text/-hex-format/-bytes-hex-format/bytes-per-line.html",
            url("package kotlin.text\npublic class HexFormat {\npublic class BytesHexFormat internal constructor(\n/** @sample s */\npublic val bytesPerLine: Int,\n)\n}"),
        )
    }

    @Test
    fun `reserved file name gets dashes around it`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.collections/-indexed-value/--index--.html",
            url("package kotlin.collections\npublic data class IndexedValue<out T>(\n/** @sample s */\npublic val index: Int,\npublic val value: T,\n)"),
        )
    }

    @Test
    fun `other stdlib artifact links to the same documentation`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.collections/list-of.html",
            url("package kotlin.collections\n/** @sample s */\npublic fun <T> listOf(vararg elements: T): List<T> = TODO()", stdlib(artifactId = "kotlin-stdlib-jdk8")),
        )
    }

    @Test
    fun `dev version links to the same documentation`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.collections/list-of.html",
            url("package kotlin.collections\n/** @sample s */\npublic fun <T> listOf(vararg elements: T): List<T> = TODO()", stdlib(version = "2.5.20-dev-6710")),
        )
    }

    @Test
    fun `local function gets no URL`() {
        assertNull(url("package kotlin\nfun outer() {\n/** @sample s */\nfun local() {}\n}"))
    }

    @Test
    fun `parameter without val gets no URL`() {
        assertNull(url("package kotlin\nclass Holder(\n/** @sample s */\nvalue: Int,\n)"))
    }

    @Test
    fun `declaration in the root package gets no URL`() {
        assertNull(url("/** @sample s */\nfun rootFunction() {}"))
    }

    @Test
    fun `name with a space gets no URL`() {
        assertNull(url("package kotlin\n/** @sample s */\nfun `with space`() {}"))
    }

    @Test
    fun `other library gets no URL`() {
        assertNull(url("package kotlinx.datetime\n/** @sample s */\nfun now() {}", MavenCoordinates("org.jetbrains.kotlinx", "kotlinx-datetime", "0.6.1")))
    }

    @Test
    fun `other artifact of the Kotlin group gets no URL`() {
        assertNull(url("package kotlin.test\n/** @sample s */\nfun assertTrue() {}", MavenCoordinates("org.jetbrains.kotlin", "kotlin-test", "2.5.0")))
    }

    /**
     * Returns the URL for the declaration with the only KDoc in [code].
     */
    private fun url(code: String, library: MavenCoordinates = stdlib()): String? = runReadAction {
        val file = KtPsiFactory(myFixture.project).createFile("Test.kt", code)
        val declaration = file.findDescendantOfType<KDoc>()!!.getOwner()!!
        provider.getSampleUrl(declaration, FqName("s"), library)
    }

    private fun stdlib(artifactId: String = "kotlin-stdlib", version: String = "2.5.0"): MavenCoordinates =
        MavenCoordinates("org.jetbrains.kotlin", artifactId, version)

    private companion object {
        const val DOCUMENTATION = "https://kotlinlang.org/api/core/kotlin-stdlib"
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
