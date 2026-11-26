// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.jps.build

import org.jetbrains.jps.incremental.messages.BuildMessage
import org.jetbrains.jps.model.java.JpsJavaDependencyScope
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import org.jetbrains.jps.model.module.JpsModule
import org.jetbrains.jps.util.JpsPathUtil
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.config.CompilerSettings
import org.jetbrains.kotlin.config.KotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.jps.model.JpsKotlinFacetModuleExtension
import org.jetbrains.kotlin.platform.CommonPlatforms
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * A Gradle import of a multiplatform project puts the fragment layout of the Gradle compilation (`-Xfragments`,
 * `-Xfragment-sources`, `-Xfragment-refines`) into the compiler arguments of the JVM module (KTIJ-40921). The
 * layout does not describe the sources of a JPS compilation and must not reach the compiler: the builder passes
 * the sources of the compilation as free arguments, so the compiler requires each of them to be listed in
 * `-Xfragment-sources` and rejects the rest. The JVM module still compiles its own sources together with the
 * cross-compiled sources of the common source set.
 */
class MppFragmentArgumentsTest : AbstractKotlinJpsBuilderTest() {

    @Test
    fun testJvmCompilationWithGradleFragmentLayout() {
        createFile(
            "kmp/src/commonMain/kotlin/Common.kt",
            "package k\n\nexpect fun platformName(): String\n\nfun hello(): String = \"hello from \" + platformName()\n",
        )
        createFile(
            "kmp/src/jvmMain/kotlin/Platform.jvm.kt",
            "package k\n\nactual fun platformName(): String = \"JVM\"\n",
        )

        val commonModule = addModuleOnModularJdk("kmp.commonMain", getAbsolutePath("kmp/src/commonMain"))
        val jvmModule = addModuleOnModularJdk("kmp.jvmMain", getAbsolutePath("kmp/src/jvmMain"))
        addCompileDependency(jvmModule, commonModule)

        setFacet(commonModule) {
            it.kind = KotlinModuleKind.SOURCE_SET_HOLDER
            it.targetPlatform = CommonPlatforms.defaultCommonPlatform
        }
        setFacet(jvmModule) {
            it.kind = KotlinModuleKind.DEFAULT
            it.targetPlatform = JvmPlatforms.defaultJvmPlatform
            it.sourceSetNames = listOf(commonModule.name)
            it.compilerArguments = K2JVMCompilerArguments().apply {
                multiPlatform = true
                fragments = arrayOf(jvmModule.name, commonModule.name)
                fragmentRefines = arrayOf("${jvmModule.name}:${commonModule.name}")
            }
            it.compilerSettings = CompilerSettings().also { settings ->
                settings.additionalArguments =
                    "-Xfragment-sources=${commonModule.name}:\$PROJECT_DIR\$/kmp/src/commonMain/kotlin/Common.kt"
            }
        }

        addKotlinStdlib(jvmModule)

        val result = buildAllModules()
        result.assertSuccessful()

        // The cross-compiled common sources are compiled together with the sources of the JVM module
        assertTrue(classFile(jvmModule, "k/CommonKt.class").isFile) {
            "Common sources are not compiled into the output of ${jvmModule.name}"
        }
        assertTrue(classFile(jvmModule, "k/Platform_jvmKt.class").isFile) {
            "JVM sources are not compiled into the output of ${jvmModule.name}"
        }

        // The common source set is not built on its own and is reported as unsupported
        assertTrue(
            result.getMessages(BuildMessage.Kind.WARNING).any {
                it.messageText.contains("not yet supported in the IDE build system") && it.messageText.contains(commonModule.name)
            },
        ) { "No warning that ${commonModule.name} is not supported by the JPS build" }
    }

    private fun addCompileDependency(from: JpsModule, to: JpsModule) {
        val dependency = from.dependenciesList.addModuleDependency(to)
        JpsJavaExtensionService.getInstance().getOrCreateDependencyExtension(dependency).scope = JpsJavaDependencyScope.COMPILE
    }

    private fun setFacet(module: JpsModule, configure: (KotlinFacetSettings) -> Unit) {
        val facet = KotlinFacetSettings().apply {
            useProjectSettings = false
            configure(this)
        }
        module.container.setChild(JpsKotlinFacetModuleExtension.KIND, JpsKotlinFacetModuleExtension(facet))
    }

    private fun classFile(module: JpsModule, relativePath: String): File {
        val outputUrl = JpsJavaExtensionService.getInstance().getOutputUrl(module, false)
        assertTrue(outputUrl != null) { "No output directory of ${module.name}" }
        return File(JpsPathUtil.urlToPath(outputUrl), relativePath)
    }
}
