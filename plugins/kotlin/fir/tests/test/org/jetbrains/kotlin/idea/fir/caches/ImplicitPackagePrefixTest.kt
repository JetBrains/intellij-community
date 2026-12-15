// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.caches

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readActionBlocking
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.caches.PerModulePackageCacheService
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.idea.util.sourceRoots
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class ImplicitPackagePrefixTest {
    private val projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE)
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinLightProjectDescriptor.INSTANCE)

    private suspend fun prefix(): String {
        IndexingTestUtil.waitUntilIndexesAreReady(myFixture.project)
        val cacheService = PerModulePackageCacheService.getInstance(myFixture.project)
        return readActionBlocking { cacheService.getImplicitPackagePrefix(myFixture.module.sourceRoots[0]).asString() }
    }

    @Test
    fun testSimple(): Unit = timeoutRunBlocking {
        myFixture.configureByText("foo.kt", "package com.example.foo")
        assertEquals("com.example.foo", prefix())
    }

    @Test
    fun testAmbiguous(): Unit = timeoutRunBlocking {
        myFixture.configureByText("foo.kt", "package com.example.foo")
        myFixture.configureByText("bar.kt", "package com.example.bar")
        assertEquals("", prefix())
    }

    @Test
    fun testNestedChild(): Unit = timeoutRunBlocking {
        myFixture.tempDirFixture.createFile("foo/foo.kt", "package com.example.foo")
        assertEquals("com.example", prefix())
    }

    @Test
    fun testDeeplyNestedChild(): Unit = timeoutRunBlocking {
        myFixture.tempDirFixture.createFile("somelib/model/domainA/foo.kt", "package org.somename.somelib.model.domainA")
        myFixture.tempDirFixture.createFile("somelib/model/domainB/foo.kt", "package org.somename.somelib.model.domainB")
        myFixture.tempDirFixture.createFile("somelib/services/layer1/foo.kt", "package org.somename.somelib.services.layer1")
        myFixture.tempDirFixture.createFile("somelib/services/layer2/foo.kt", "package org.somename.somelib.services.layer2")
        assertEquals("org.somename", prefix())
    }

    @Test
    fun testUpdateOnCreate(): Unit = timeoutRunBlocking {
        myFixture.configureByText("foo.kt", "package com.example.foo")
        assertEquals("com.example.foo", prefix())
        myFixture.configureByText("bar.kt", "package com.example.bar")
        assertEquals("", prefix())
    }

    @Test
    fun testUpdateOnDelete(): Unit = timeoutRunBlocking {
        myFixture.configureByText("foo.kt", "package com.example.foo")
        val bar = myFixture.configureByText("bar.kt", "package com.example.bar")
        assertEquals("", prefix())
        withContext(Dispatchers.EDT) {
            myFixture.project.executeWriteCommand("") {
                bar.delete()
            }
        }
        assertEquals("com.example.foo", prefix())
    }

    @Test
    fun testUpdateOnChangeContent(): Unit = timeoutRunBlocking {
        val foo = myFixture.configureByText("foo.kt", "package com.example.foo")
        assertEquals("com.example.foo", prefix())
        withContext(Dispatchers.EDT) {
            myFixture.project.executeWriteCommand("") {
                foo.viewProvider.document!!.let {
                    it.replaceString(0, it.textLength, "package com.example.bar")
                    PsiDocumentManager.getInstance(myFixture.project).commitDocument(it)
                }
            }
        }
        assertEquals("com.example.bar", prefix())
    }
}
