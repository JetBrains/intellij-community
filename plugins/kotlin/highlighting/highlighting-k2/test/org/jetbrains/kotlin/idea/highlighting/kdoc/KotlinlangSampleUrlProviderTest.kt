// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.kdoc

import com.intellij.java.library.MavenCoordinates
import com.intellij.openapi.application.ReadAction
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
class KotlinlangSampleUrlProviderTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val provider = KotlinlangSampleUrlProvider()

    @Test
    fun `provider is registered`() {
        assertNotNull(KDocSampleUrlProvider.EP_NAME.findExtension(KotlinlangSampleUrlProvider::class.java))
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
    fun `class links to the index page in its directory`() {
        assertEquals(
            "$DOCUMENTATION/kotlin/-pair/index.html",
            url("package kotlin\n/** @sample s */\npublic data class Pair<out A, out B>(val first: A, val second: B)"),
        )
    }

    @Test
    fun `type alias links to the index page in its directory`() {
        assertEquals(
            "$DOCUMENTATION/kotlin/-throws/index.html",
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
    fun `named companion object links to the index page in the directory with its name`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.random/-random/-default/index.html",
            url("package kotlin.random\npublic abstract class Random {\n/** @sample s */\ncompanion object Default : Random()\n}"),
        )
    }

    @Test
    fun `enum entry links to the index page in its directory`() {
        assertEquals(
            "$DOCUMENTATION/kotlin/-lazy-thread-safety-mode/-s-y-n-c-h-r-o-n-i-z-e-d/index.html",
            url("package kotlin\npublic enum class LazyThreadSafetyMode {\n/** @sample s */\nSYNCHRONIZED,\nNONE,\n}"),
        )
    }

    @Test
    fun `enum entry in a nested class keeps the underscore`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.io.encoding/-base64/-padding-option/-p-r-e-s-e-n-t_-o-p-t-i-o-n-a-l/index.html",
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
    fun `release version links to the pages of its minor version`() {
        assertEquals(
            "https://kotlinlang.org/api/core/2.4/kotlin-stdlib/kotlin.collections/list-of.html",
            url(LIST_OF, kotlin("kotlin-stdlib", "2.4.10")),
        )
    }

    @Test
    fun `dev version links to the latest pages`() {
        assertEquals(
            "https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.collections/list-of.html",
            url(LIST_OF, kotlin("kotlin-stdlib", "2.5.20-dev-6710")),
        )
    }

    @Test
    fun `other stdlib artifact links to the stdlib pages`() {
        assertEquals(
            "https://kotlinlang.org/api/core/1.9/kotlin-stdlib/kotlin.collections/list-of.html",
            url(LIST_OF, kotlin("kotlin-stdlib-jdk8", "1.9.0")),
        )
    }

    @Test
    fun `kotlin-test artifact for one test framework links to the kotlin-test pages`() {
        assertEquals(
            "https://kotlinlang.org/api/core/2.5/kotlin-test/kotlin.test.junit5/-j-unit5-asserter/index.html",
            url("package kotlin.test.junit5\n/** @sample s */\nobject JUnit5Asserter", kotlin("kotlin-test-junit5", "2.5.0")),
        )
    }

    @Test
    fun `platform artifact of a kotlinx library links to the latest pages of its module`() {
        assertEquals(
            "https://kotlinlang.org/api/kotlinx-datetime/kotlinx-datetime/kotlinx.datetime/-local-date/index.html",
            url("package kotlinx.datetime\n/** @sample s */\nclass LocalDate", kotlinx("kotlinx-datetime-jvm", "0.6.1")),
        )
    }

    @Test
    fun `artifact links to the module with the longest matching name`() {
        assertEquals(
            "https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-json-okio/kotlinx.serialization.json.okio/encode-to-buffered-sink.html",
            url(
                "package kotlinx.serialization.json.okio\n/** @sample s */\nfun encodeToBufferedSink() {}",
                kotlinx("kotlinx-serialization-json-okio-jvm", "1.13.0"),
            ),
        )
    }

    @Test
    fun `kotlinx-io links to its module pages`() {
        assertEquals(
            "https://kotlinlang.org/api/kotlinx-io/kotlinx-io-core/kotlinx.io/-buffer/index.html",
            url("package kotlinx.io\n/** @sample s */\nclass Buffer", kotlinx("kotlinx-io-core-jvm", "0.9.3")),
        )
    }

    @Test
    fun `kotlinx-coroutines links to its module pages`() {
        assertEquals(
            "https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/launch.html",
            url("package kotlinx.coroutines\n/** @sample s */\nfun launch() {}", kotlinx("kotlinx-coroutines-core-jvm", "1.11.0")),
        )
    }

    @Test
    fun `kotlin-metadata-jvm links to its pages`() {
        assertEquals(
            "https://kotlinlang.org/api/kotlinx-metadata-jvm/kotlin-metadata-jvm/kotlin.metadata.jvm/-kotlin-class-metadata/index.html",
            url("package kotlin.metadata.jvm\n/** @sample s */\nclass KotlinClassMetadata", kotlin("kotlin-metadata-jvm", "2.5.0")),
        )
    }

    @Test
    fun `protected member of a library that documents protected members gets a URL`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.collections/-abstract-mutable-list/remove-range.html",
            url("package kotlin.collections\npublic abstract class AbstractMutableList<E> {\n/** @sample s */\nprotected open fun removeRange(fromIndex: Int, toIndex: Int) {}\n}"),
        )
    }

    @Test
    fun `deprecated declaration of a library that documents deprecated declarations gets a URL`() {
        assertEquals(
            "$DOCUMENTATION/kotlin.text/to-upper-case.html",
            url("package kotlin.text\n/** @sample s */\n@Deprecated(\"Use uppercase() instead.\")\npublic fun String.toUpperCase(): String = TODO()"),
        )
    }

    @Test
    fun `internal declaration gets no URL`() {
        assertNull(url("package kotlinx.io\n/** @sample s */\ninternal fun String.utf8Size(): Long = 0", kotlinx("kotlinx-io-core-jvm", "0.9.3")))
    }

    @Test
    fun `member of an internal class gets no URL`() {
        assertNull(url("package kotlin\ninternal class Hidden {\n/** @sample s */\nfun member() {}\n}"))
    }

    @Test
    fun `protected member of a library that documents only public declarations gets no URL`() {
        assertNull(
            url(
                "package kotlinx.coroutines\npublic abstract class AbstractCoroutine<T> {\n/** @sample s */\nprotected open fun onCompleted(value: T) {}\n}",
                kotlinx("kotlinx-coroutines-core-jvm", "1.11.0"),
            )
        )
    }

    @Test
    fun `deprecated declaration of a library that skips deprecated declarations gets no URL`() {
        assertNull(
            url(
                "package kotlinx.datetime\n/** @sample s */\n@Deprecated(\"Use Clock.todayIn instead\", level = DeprecationLevel.ERROR)\npublic fun Clock.todayAt(): LocalDate = TODO()",
                kotlinx("kotlinx-datetime-jvm", "0.9.0"),
            )
        )
    }

    @Test
    fun `member of a deprecated class of a library that skips deprecated declarations gets no URL`() {
        assertNull(
            url(
                "package kotlinx.datetime\n@Deprecated(\"Use kotlin.time.Clock\")\npublic interface Clock {\n/** @sample s */\npublic fun now(): Instant\n}",
                kotlinx("kotlinx-datetime-jvm", "0.9.0"),
            )
        )
    }

    @Test
    fun `declaration in an internal package gets no URL`() {
        assertNull(url("package kotlin.internal\n/** @sample s */\npublic annotation class InlineOnly"))
    }

    @Test
    fun `declaration in a subpackage of an internal package gets no URL`() {
        assertNull(
            url(
                "package kotlinx.datetime.internal.format\n/** @sample s */\npublic class FormatStructure",
                kotlinx("kotlinx-datetime-jvm", "0.9.0"),
            )
        )
    }

    @Test
    fun `declaration in a suppressed package gets no URL`() {
        assertNull(
            url(
                "package kotlinx.io.unsafe\npublic object UnsafeBufferOperations {\n/** @sample s */\npublic fun moveToTail() {}\n}",
                kotlinx("kotlinx-io-core-jvm", "0.9.3"),
            )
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
    fun `library without documentation on kotlinlang gets no URL`() {
        assertNull(url("package kotlinx.html\n/** @sample s */\nfun body() {}", kotlinx("kotlinx-html-jvm", "0.12.0")))
    }

    @Test
    fun `other artifact of the Kotlin group gets no URL`() {
        assertNull(url("package org.jetbrains.kotlin.gradle\n/** @sample s */\nfun kotlin() {}", kotlin("kotlin-gradle-plugin", "2.5.0")))
    }

    @Test
    fun `artifact that only starts with the name of a module gets no URL`() {
        assertNull(url(LIST_OF, kotlin("kotlin-stdlibx", "2.5.0")))
    }

    @Test
    fun `module of the wrong group gets no URL`() {
        assertNull(url("package kotlinx.datetime\n/** @sample s */\nclass LocalDate", MavenCoordinates("com.example", "kotlinx-datetime", "0.6.1")))
    }

    /**
     * Returns the URL for the declaration with the only KDoc in [code].
     */
    private fun url(code: String, library: MavenCoordinates = kotlin("kotlin-stdlib", "2.5.0")): String? =
        ReadAction.nonBlocking<String?> {
            val file = KtPsiFactory(myFixture.project).createFile("Test.kt", code)
            val declaration = file.findDescendantOfType<KDoc>()!!.getOwner()!!
            provider.getSampleUrl(declaration, FqName("s"), library)
        }.executeSynchronously()

    private fun kotlin(artifactId: String, version: String): MavenCoordinates = MavenCoordinates("org.jetbrains.kotlin", artifactId, version)

    private fun kotlinx(artifactId: String, version: String): MavenCoordinates = MavenCoordinates("org.jetbrains.kotlinx", artifactId, version)

    private companion object {
        const val DOCUMENTATION = "https://kotlinlang.org/api/core/2.5/kotlin-stdlib"
        const val LIST_OF = "package kotlin.collections\n/** @sample s */\npublic fun <T> listOf(vararg elements: T): List<T> = TODO()"
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
