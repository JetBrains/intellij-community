// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.analyzeDependencies

import com.intellij.analysis.AnalysisScope
import com.intellij.openapi.application.runReadAction
import com.intellij.packageDependencies.ForwardDependenciesBuilder
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class KotlinAnalyzeDependenciesTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testXmlReferences() {
        val kotlinClass = myFixture.addFileToProject("myPack/MyClass.kt", "package myPack\nclass MyClass")
        val file = myFixture.configureByText("plugin.xml", "<root impl=\"myPack.MyClass\"")
        val builder = ForwardDependenciesBuilder(myFixture.project, AnalysisScope(file));
        runReadAction { builder.analyze() }
        assertTrue(builder.dependencies.get(file)!!.contains(kotlinClass))
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}