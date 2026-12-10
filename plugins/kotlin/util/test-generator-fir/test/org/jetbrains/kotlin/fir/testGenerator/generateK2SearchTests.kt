// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.fir.testGenerator

import org.jetbrains.kotlin.idea.k2.inheritorsSearch.AbstractDirectKotlinInheritorsSearcherTest
import org.jetbrains.kotlin.idea.k2.inheritorsSearch.AbstractKotlinDefinitionsSearchTest
import org.jetbrains.kotlin.idea.k2.inheritorsSearch.AbstractKotlinDefinitionsSearcherMultiplatformTest
import org.jetbrains.kotlin.idea.k2.search.AbstractFirAnnotatedMembersSearchTest
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.FIND_USAGES
import org.jetbrains.kotlin.testGenerator.model.Junit5Suite
import org.jetbrains.kotlin.testGenerator.model.MutableTWorkspace
import org.jetbrains.kotlin.testGenerator.model.Patterns
import org.jetbrains.kotlin.testGenerator.model.model
import org.jetbrains.kotlin.testGenerator.model.testClass
import org.jetbrains.kotlin.testGenerator.model.testGroup

internal fun MutableTWorkspace.generateK2SearchTests() {
    testGroup("kotlin.searching/kotlin.searching.test.k2", testDataPath = "../testData", category = FIND_USAGES) {
        testClass<AbstractDirectKotlinInheritorsSearcherTest>(junit5 = Junit5Suite()) {
            model("inheritorsSearch/kotlinClass", testMethodName = "doTestKotlinClass", pattern = Patterns.KT_WITHOUT_DOTS)
            model("inheritorsSearch/javaClass", testMethodName = "doTestJavaClass", pattern = Patterns.JAVA)
            model("inheritorsSearch/javaMethod", testMethodName = "doTestJavaMethod", pattern = Patterns.JAVA)
            model("inheritorsSearch/kotlinFunction", testMethodName = "doTestCallable", pattern = Patterns.KT_WITHOUT_DOTS)
            model("inheritorsSearch/allInheritors", testMethodName = "doTestFindAllOverridings", pattern = Patterns.KT_WITHOUT_DOTS)
        }
        testClass<AbstractKotlinDefinitionsSearchTest>(junit5 = Junit5Suite()) {
            model("definitionsSearch/kotlinClass", testMethodName = "doTestKotlinClass", pattern = Patterns.KT_WITHOUT_DOTS)
            model("definitionsSearch/javaClass", testMethodName = "doTestJavaClass", pattern = Patterns.JAVA)
            model("definitionsSearch/kotlinFunction", testMethodName = "doTestCallable", pattern = Patterns.KT_WITHOUT_DOTS)
        }
        testClass<AbstractKotlinDefinitionsSearcherMultiplatformTest>(junit5 = Junit5Suite()) {
            model("multiplatform/definitionsSearch/kotlinClass", testMethodName = "doTestKotlinClass", pattern = Patterns.KT_WITHOUT_DOTS)
            model("multiplatform/definitionsSearch/kotlinCallable", testMethodName = "doTestCallable", pattern = Patterns.KT_WITHOUT_DOTS)
        }
        testClass<AbstractFirAnnotatedMembersSearchTest>(junit5 = Junit5Suite()) {
            model("../../idea/tests/testData/search/annotations")
        }
    }
}