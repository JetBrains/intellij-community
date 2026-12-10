// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.inheritorsSearch

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.searching.inheritors.DirectKotlinClassInheritorsSearch
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestRoot("kotlin.searching/kotlin.searching.test.k2")
@TestDataPath("\$CONTENT_ROOT")
@TestMetadata("../testData/inheritorsSearch/libraries")
class DirectKotlinInheritorsSearchInLibrariesTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    @TestMetadata("interfaceInLibrary.kt")
    fun testDirectInheritorsSearchInLibraries() {
        val project = fixture.project
        val inheritorNames = runReadActionBlocking {
            val libraryInterface = (fixture.findClass("kotlin.collections.AbstractList") as KtLightClass).kotlinOrigin as KtClass
            DirectKotlinClassInheritorsSearch.search(libraryInterface, GlobalSearchScope.allScope(project))
                .asIterable()
                .mapNotNull { (it as? KtClass)?.name }
        }
        assertTrue("B" in inheritorNames)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
