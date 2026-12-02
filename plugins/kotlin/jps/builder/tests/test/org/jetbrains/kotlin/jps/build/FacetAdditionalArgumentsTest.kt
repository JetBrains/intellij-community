// Copyright 2000-2026 JetBrains s.r.o. and contributors.
// Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE.txt file.
package org.jetbrains.kotlin.jps.build

import org.jetbrains.jps.incremental.messages.BuildMessage
import org.jetbrains.jps.model.module.JpsModule
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.config.CompilerSettings
import org.jetbrains.kotlin.config.KotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.jps.model.JpsKotlinFacetModuleExtension
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The additional command line parameters of a Kotlin facet reach the compiler once, after the settings fields
 * (KTIJ-40969). The command line serializes the fields and appends the parameters as they are: a parameter parsed
 * into the serialized arguments would appear a second time behind its parsed copy, hide the value of the field it
 * overrode, and pass every free argument of the parameters twice.
 *
 * The compiler reports the values of a repeated argument in their command line order, unless they are all the same,
 * so each test asserts the exact sequence: the value of the field first, every parameter once.
 */
class FacetAdditionalArgumentsTest : AbstractKotlinJpsBuilderTest() {

    @Test
    fun testTheFieldValueIsPassedOnceBeforeTheAdditionalParameters() {
        createFile("src/A.kt", "class A")
        val module = addModuleOnModularJdk("m", getAbsolutePath("src"))
        setFacet(module) {
            it.compilerArguments = K2JVMCompilerArguments().apply {
                languageVersion = "2.6"
            }
            it.compilerSettings = CompilerSettings().also { settings ->
                settings.additionalArguments = "-language-version=2.4 -language-version=2.5"
            }
        }
        addKotlinStdlib(module)

        val result = buildAllModules()
        result.assertSuccessful()

        // The parsed copy of the parameters would lead the list with '2.5'
        assertLanguageVersionValues(result.getMessages(BuildMessage.Kind.WARNING), "'2.6', '2.4', '2.5'")
    }

    @Test
    fun testASingleAdditionalParameterIsPassedOnce() {
        createFile("src/A.kt", "class A")
        val module = addModuleOnModularJdk("m", getAbsolutePath("src"))
        setFacet(module) {
            it.compilerArguments = K2JVMCompilerArguments().apply {
                languageVersion = "2.6"
            }
            it.compilerSettings = CompilerSettings().also { settings ->
                settings.additionalArguments = "-language-version=2.5"
            }
        }
        addKotlinStdlib(module)

        val result = buildAllModules()
        result.assertSuccessful()

        // The duplicated parsed copy would repeat '2.5' twice and hide '2.6' completely
        assertLanguageVersionValues(result.getMessages(BuildMessage.Kind.WARNING), "'2.6', '2.5'")
    }

    private fun assertLanguageVersionValues(warnings: List<BuildMessage>, values: String) {
        assertTrue(
            warnings.any {
                it.messageText.contains("Argument '-language-version' is passed multiple times: $values. The last value will be used.")
            },
        ) { "The compiler saw other values of '-language-version': ${warnings.map { it.messageText }}" }
    }

    private fun setFacet(module: JpsModule, configure: (KotlinFacetSettings) -> Unit) {
        val facet = KotlinFacetSettings().apply {
            useProjectSettings = false
            kind = KotlinModuleKind.DEFAULT
            targetPlatform = JvmPlatforms.defaultJvmPlatform
            configure(this)
        }
        module.container.setChild(JpsKotlinFacetModuleExtension.KIND, JpsKotlinFacetModuleExtension(facet))
    }
}
