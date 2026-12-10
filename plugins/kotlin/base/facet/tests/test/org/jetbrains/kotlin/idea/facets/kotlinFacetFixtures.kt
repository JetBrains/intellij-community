// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.facets

import com.intellij.facet.FacetManager
import com.intellij.facet.FacetTypeRegistry
import com.intellij.facet.impl.FacetUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.Module
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.facet.KotlinFacetType
import org.jetbrains.kotlin.idea.workspaceModel.KotlinFacetBridgeFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.time.Duration.Companion.minutes

/**
 * Adds a Kotlin facet to the module of [moduleFixture] for one test, and removes all the facets of the module after the test.
 * Declare it as an instance field. The test is skipped when the Kotlin facet bridge is disabled.
 */
@TestOnly
fun kotlinFacetFixture(moduleFixture: TestFixture<Module>): TestFixture<KotlinFacet> = testFixture("kotlinFacet") {
    val module = moduleFixture.init()
    assumeTrue(KotlinFacetBridgeFactory.kotlinFacetBridgeEnabled, "Execute only if kotlin facet bridge enabled")
    val facet = withContext(Dispatchers.EDT) {
        FacetUtil.addFacet(module, FacetTypeRegistry.getInstance().findFacetType(KotlinFacetType.ID)) as KotlinFacet
    }
    initialized(facet) {
        val facetManager = FacetManager.getInstance(module)
        edtWriteAction {
            val model = facetManager.createModifiableModel()
            facetManager.allFacets.forEach { model.removeFacet(it) }
            model.commit()
        }
    }
}

/**
 * Returns the only facet of [module], which must be a Kotlin facet.
 */
fun getKotlinFacet(module: Module): KotlinFacet {
    val allFacets = FacetManager.getInstance(module).allFacets
    assertEquals(1, allFacets.size, allFacets.contentToString())
    return allFacets[0] as KotlinFacet
}

/**
 * Tells the facet manager of [module] that the configuration of [mainFacet], the only facet of the module, changed.
 * The call runs on the EDT, because the facet manager updates the workspace model in a write action.
 */
fun fireFacetChangedEvent(module: Module, mainFacet: KotlinFacet) {
    val allFacets = FacetManager.getInstance(module).allFacets
    assertEquals(1, allFacets.size, allFacets.contentToString())
    assertSame(mainFacet, allFacets[0])

    timeoutRunBlocking(1.minutes) {
        withContext(Dispatchers.EDT) {
            allFacets.forEach { facet -> FacetManager.getInstance(module).facetConfigurationChanged(facet) }
        }
    }
}
