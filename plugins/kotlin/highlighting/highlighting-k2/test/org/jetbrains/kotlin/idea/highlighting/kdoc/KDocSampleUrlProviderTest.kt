// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.kdoc

import com.intellij.java.library.MavenCoordinates
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.psi.PsiManager
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.decompiler.navigation.setUpMockLibraries
import org.jetbrains.kotlin.idea.decompiler.navigation.tearDownMockLibraries
import org.jetbrains.kotlin.idea.highlighting.kdoc.KDocRenderer.renderKDoc
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class KDocSampleUrlProviderTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val mockLibraryFacility = MockLibraryFacility(
        IDEA_TEST_DATA_DIR.resolve("kdoc/sampleUrlProvider"),
        libraryName = LIBRARY_NAME,
    )

    private val requests = mutableListOf<Pair<FqName, MavenCoordinates>>()

    @BeforeEach
    fun setUpLibrary() {
        setUpMockLibraries(myFixture.module, mockLibraryFacility)
    }

    @AfterEach
    fun tearDownLibrary() {
        tearDownMockLibraries(myFixture.module, mockLibraryFacility)
    }

    @Test
    fun `unresolved sample links to the URL of the provider`() {
        registerProvider { sampleFqName, library -> "https://example.org/${library.artifactId}/${library.version}/$sampleFqName" }

        val html = renderLibraryKDoc()

        assertTrue(html.contains("""<a href="https://example.org/sample-lib/1.2.3/lib.samples.LibSamples.publishedSample">"""), html)
        assertFalse(html.contains("psi_element://lib.samples.LibSamples.publishedSample"), html)
    }

    @Test
    fun `provider gets only the unresolved sample and the library coordinates`() {
        registerProvider { _, _ -> null }

        renderLibraryKDoc()

        assertEquals(listOf(FqName("lib.samples.LibSamples.publishedSample") to MavenCoordinates("org.example", "sample-lib", "1.2.3")), requests)
    }

    @Test
    fun `unresolved sample keeps the element link when no provider gives a URL`() {
        registerProvider { _, _ -> null }

        val html = renderLibraryKDoc()

        assertTrue(html.contains("""<a href="psi_element://lib.samples.LibSamples.publishedSample">"""), html)
    }

    private fun registerProvider(getUrl: (FqName, MavenCoordinates) -> String?) {
        val provider = object : KDocSampleUrlProvider {
            override fun getSampleUrl(sampleFqName: FqName, library: MavenCoordinates): String? {
                requests += sampleFqName to library
                return getUrl(sampleFqName, library)
            }
        }
        ExtensionTestUtil.maskExtensions(KDocSampleUrlProvider.EP_NAME, listOf(provider), myFixture.testRootDisposable)
    }

    private fun renderLibraryKDoc(): String = runReadAction {
        val sourceRoot = ModuleRootManager.getInstance(myFixture.module).orderEntries
            .filterIsInstance<LibraryOrderEntry>()
            .single { it.libraryName == LIBRARY_NAME }
            .getRootFiles(OrderRootType.SOURCES)
            .single()
        val file = PsiManager.getInstance(myFixture.project).findFile(sourceRoot.findChild("lib.kt")!!) as KtFile
        val comment = file.declarations.single { it.name == "documented" }.docComment!!
        buildString { renderKDoc(comment.getDefaultSection(), comment.getAllSections()) }
    }

    private companion object {
        const val LIBRARY_NAME = "Gradle: org.example:sample-lib:1.2.3"
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
