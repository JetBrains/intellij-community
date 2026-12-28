// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.compilerPlugin.scripting.gradleJava

import org.jetbrains.kotlin.cli.common.arguments.CommonCompilerArguments
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.gradleJava.configuration.GradleProjectImportHandler
import org.jetbrains.kotlin.scripting.KOTLIN_SCRIPTING_PLUGIN_ID
import java.io.File

class ScriptingGradleProjectImportHandler : GradleProjectImportHandler {

    private val compilerPluginId = KOTLIN_SCRIPTING_PLUGIN_ID

    /**
     * The jars of the scripting compiler plugin and of the scripting runtime it calls. The compiler brings its own
     * scripting plugin with the runtime of its own version. A compiler that loads the plugin from its distribution
     * appends these jars to the `-Xplugin` jars of the facet, in one class loader. A runtime jar that Gradle resolved for
     * another Kotlin version, such as the Kotlin embedded in Gradle for a `kotlin-dsl` build, comes first there and fails
     * the plugin with `NoSuchMethodError` (KTIJ-41740).
     *
     * The runtime patterns require the version right after the artifact name, so `kotlin-scripting-jvm-host` stays: a
     * script definition can need it, and the compiler does not supply it.
     */
    private val pluginJarRegexes: List<Regex> =
        listOf(
            "scripting-gradle", // obsolete artifact name, only for compatibility with 1.2.5x, where it was introduced (and immediately dropped afterwards)
            "scripting-compiler",
            "scripting-compiler-embeddable"
        ).map { "(kotlin-)?(maven-)?$it-.*\\.jar".toRegex() } +
                listOf("scripting-common", "scripting-jvm").map { "(kotlin-)?$it(-\\d.*)?\\.jar".toRegex() }

    override fun importBySourceSet(facet: KotlinFacet) {
        modifyCompilerArgumentsForPlugin(facet, compilerPluginId, pluginJarRegexes)
    }

    override fun importByModule(facet: KotlinFacet) {
        modifyCompilerArgumentsForPlugin(facet, compilerPluginId, pluginJarRegexes)
    }
}

// NOTE: partially copied from idePluginUtil.kt, it is not possible to reuse it right now without refactoring
internal fun modifyCompilerArgumentsForPlugin(
    facet: KotlinFacet,
    compilerPluginId: String,
    pluginJarRegexes: List<Regex>
) {
    val facetSettings = facet.configuration.settings

    // investigate why copyBean() sometimes throws exceptions
    val commonArguments = facetSettings.compilerArguments ?: CommonCompilerArguments.DummyImpl()

    // TODO: find out where new options should come from (or maybe they are not needed here at all)
//    val newOptionsForPlugin = setup?.options?.map { "plugin:$compilerPluginId:${it.key}=${it.value}" } ?: emptyList()

    val oldAllPluginOptions = (commonArguments.pluginOptions ?: emptyArray()).filterTo(mutableListOf()) { !it.startsWith("plugin:$compilerPluginId:") }
    val newAllPluginOptions = oldAllPluginOptions // + newOptionsForPlugin

    val oldPluginClasspaths = (commonArguments.pluginClasspaths ?: emptyArray()).filterTo(mutableListOf()) {
        val lastIndexOfFile = it.lastIndexOfAny(charArrayOf('/', File.separatorChar))
        if (lastIndexOfFile < 0) {
            return@filterTo true
        }
        !it.drop(lastIndexOfFile + 1).let { fileName ->
            pluginJarRegexes.any { fileName.matches(it) }
        }
    }

    // TODO: find out how to make it - see comment to the newOptionsForPlugin above
    val newPluginClasspaths = oldPluginClasspaths // + (setup?.classpath ?: emptyList())

    commonArguments.pluginOptions = newAllPluginOptions.toTypedArray()
    commonArguments.pluginClasspaths = newPluginClasspaths.toTypedArray()

    facetSettings.compilerArguments = commonArguments
}
