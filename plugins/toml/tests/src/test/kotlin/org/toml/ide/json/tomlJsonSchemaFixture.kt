/*
 * Use of this source code is governed by the MIT license that can be
 * found in the LICENSE file.
 */

package org.toml.ide.json

import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import org.jetbrains.annotations.TestOnly
import org.toml.ide.experiments.TomlExperiments

/**
 * Gives this fixture with [TomlJsonSchemaProviderFactory] registered and [TomlExperiments.JSON_SCHEMA] enabled.
 * The registration starts after the setup of this fixture and ends before its teardown.
 */
@TestOnly
fun TestFixture<CodeInsightTestFixture>.withTomlJsonSchema(): TestFixture<CodeInsightTestFixture> = testFixture("withTomlJsonSchema") {
    val fixture = this@withTomlJsonSchema.init()
    val disposable = Disposer.newDisposable(fixture.testRootDisposable, "withTomlJsonSchema")
    JsonSchemaProviderFactory.EP_NAME.point.registerExtension(TomlJsonSchemaProviderFactory(), disposable)
    Registry.get(TomlExperiments.JSON_SCHEMA).setValue(true, disposable)
    initialized(fixture) {
        Disposer.dispose(disposable)
    }
}
