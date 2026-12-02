// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.jps.build

import org.jetbrains.jps.model.java.JpsJavaDependencyScope
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import org.jetbrains.jps.model.java.JpsJavaLibraryType
import org.jetbrains.jps.model.library.JpsOrderRootType
import org.jetbrains.jps.model.module.JpsModule
import org.jetbrains.jps.util.JpsPathUtil
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.config.CompilerSettings
import org.jetbrains.kotlin.config.KotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.jps.model.JpsKotlinFacetModuleExtension
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.io.path.listDirectoryEntries

/**
 * A module with script definitions compiles through the Build Tools API only when the builder passes the scripting
 * compiler plugin to the compiler (KTIJ-41221): the plugin classpath comes from the implementation directory that
 * [KotlinBtaImplementation] hands over, so the script of the scripted module fails with unresolved references when
 * the directory holds no scripting artifacts.
 */
class KotlinJpsBuilderScriptTest : AbstractKotlinJpsBuilderTest() {

    @Test
    fun testScriptDefinitionAppliesToScriptInSourceRoot() {
        createFile(
            "definition/src/definition/GreeterScript.kt",
            """
                package definition

                import kotlin.script.experimental.annotations.KotlinScript

                @KotlinScript(fileExtension = "greeter.kts")
                abstract class GreeterScript {
                    fun greet(): String = "hello"
                }
            """.trimIndent(),
        )
        createFile(
            "scripted/src/Sample.greeter.kts",
            "val greeting: String = greet()\n",
        )

        val definitionModule = addModuleOnModularJdk("definition", getAbsolutePath("definition/src"))
        val scriptedModule = addModuleOnModularJdk("scripted", getAbsolutePath("scripted/src"))
        addCompileDependency(scriptedModule, definitionModule)
        addKotlinStdlib(definitionModule)
        addKotlinStdlib(scriptedModule)
        addScriptingCommon(definitionModule, scriptedModule)

        setFacet(definitionModule) {
            it.kind = KotlinModuleKind.DEFAULT
            it.targetPlatform = JvmPlatforms.defaultJvmPlatform
        }
        setFacet(scriptedModule) {
            it.kind = KotlinModuleKind.DEFAULT
            it.targetPlatform = JvmPlatforms.defaultJvmPlatform
            it.compilerArguments = K2JVMCompilerArguments().apply {
                scriptTemplates = arrayOf("definition.GreeterScript")
            }
            it.compilerSettings = CompilerSettings().also { settings ->
                settings.additionalArguments = "-Xallow-any-scripts-in-source-roots"
            }
        }

        val result = buildAllModules()
        result.assertSuccessful()

        // The script resolved `greet` from the definition, so the compilation produced class files
        val output = File(JpsPathUtil.urlToPath(JpsJavaExtensionService.getInstance().getOutputUrl(scriptedModule, false)))
        assertTrue(output.walkTopDown().filter { it.isFile }.any { it.extension == "class" }) {
            "No compiled classes of ${scriptedModule.name} in $output"
        }
    }

    private fun addCompileDependency(from: JpsModule, to: JpsModule) {
        val dependency = from.dependenciesList.addModuleDependency(to)
        JpsJavaExtensionService.getInstance().getOrCreateDependencyExtension(dependency).scope = JpsJavaDependencyScope.COMPILE
    }

    /** The `kotlin-scripting-common` jar of the implementation directory, which carries the `@KotlinScript` annotation. */
    private fun addScriptingCommon(vararg modules: JpsModule) {
        val scriptingCommon = KotlinBtaImplementation.BOOTSTRAP.home.listDirectoryEntries("kotlin-scripting-common-*.jar").single()
        val library = myProject.addLibrary("kotlin-scripting-common", JpsJavaLibraryType.INSTANCE)
        library.addRoot(scriptingCommon, JpsOrderRootType.COMPILED)
        for (module in modules) {
            module.dependenciesList.addLibraryDependency(library)
        }
    }

    private fun setFacet(module: JpsModule, configure: (KotlinFacetSettings) -> Unit) {
        val facet = KotlinFacetSettings().apply {
            useProjectSettings = false
            configure(this)
        }
        module.container.setChild(JpsKotlinFacetModuleExtension.KIND, JpsKotlinFacetModuleExtension(facet))
    }
}
