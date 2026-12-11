// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import com.intellij.gradle.toolingExtension.modelAction.GradleModelController
import com.intellij.gradle.toolingExtension.modelAction.GradleModelController.GradleModelFetchRequest
import org.gradle.tooling.model.gradle.GradleBuild
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.gradle.tooling.ModelBuilderContext
import org.jetbrains.plugins.gradle.tooling.ModelBuilderService
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Legacy providers pass projects handled by the Kotlin import transport in [ModelBuilderService.Parameter].
 * Providers and builders use separate class loaders, so they share the exclusion list through the request.
 * [excludeProjectsImportedByTransport] writes the list, and builders check it with [includes].
 */
object ProjectsImportedByTransportParameter {
    private const val PREFIX = "kotlin-projects-imported-by-transport\n"

    /**
     * Encodes each project's Gradle path and directory in the request parameter.
     */
    fun valueOf(projects: Collection<Pair<String, File>>): String =
        projects.joinToString(separator = "\n", prefix = PREFIX) { (path, projectDir) -> entry(path, projectDir) }

    /**
     * Checks whether [value] encodes the list of projects imported by the transport.
     */
    fun hasParameter(value: String?): Boolean = value != null && value.startsWith(PREFIX)

    /**
     * Checks whether [value] lists the project identified by [path] and [projectDir].
     * Builders of one build parse [value] once and share the entries through [context].
     */
    fun includes(value: String?, path: String, projectDir: File, context: ModelBuilderContext?): Boolean {
        if (value == null || !hasParameter(value)) return false
        val entries = context?.getData(ParsedValues)?.computeIfAbsent(value, ::parse) ?: parse(value)
        return entry(path, projectDir) in entries
    }

    private fun parse(value: String): Set<String> =
        value.splitToSequence('\n').drop(1).toHashSet()

    @TestOnly
    internal fun parseForTests(value: String) = parse(value)

    private fun entry(path: String, projectDir: File): String = path + "|" + projectDir.absolutePath

    /**
     * Stores parsed decisions for each build: if it supports proto transport or legacy one
     **/
    internal object ParsedValues : ModelBuilderContext.DataProvider<ConcurrentHashMap<String, Set<String>>> {
        override fun create(context: ModelBuilderContext): ConcurrentHashMap<String, Set<String>> = ConcurrentHashMap()
    }
}

/**
 * Adds projects selected by [KotlinImportTransportSession] to [ProjectsImportedByTransportParameter]
 * so legacy builders skip them. This preserves the batch execution mode and only sets the parameter
 * when the transport handles at least one project.
 */
fun <M : Any> GradleModelFetchRequest<M>.excludeProjectsImportedByTransport(
    controller: GradleModelController,
    buildModels: Collection<GradleBuild>,
    options: KotlinImportTransportOptions,
): GradleModelFetchRequest<M> {
    if (!options.enabled) return this
    val session = KotlinImportTransportSession.of(controller)
    val imported = buildModels.flatMap { it.projects }
        .filter { session.decisionFor(it, options) is KotlinImportTransportDecision.ImportModels }
    if (imported.isEmpty()) return this
    val value = ProjectsImportedByTransportParameter.valueOf(imported.map { it.path to it.projectDirectory })
    return parameter(ModelBuilderService.Parameter::class.java) { it.value = value }
}
