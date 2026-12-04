// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleJava.configuration

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.project.LibraryData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProvider
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.PersistentLibraryKind
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.kotlin.idea.base.platforms.KotlinJavaScriptLibraryKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

internal class KotlinGradleLibraryDataServiceTest {
    private val service = KotlinGradleLibraryDataService()
    private val systemId = ProjectSystemId("REGRESSION_TEST", "Gradle")
    private val project = testInterface<Project> { name, _ -> error("Unexpected Project.$name") }

    @Test
    fun `enumerates project libraries only once per import`() {
        val first = library("Gradle: first")
        val second = library("Gradle: second")
        val models = ProjectLibraries(first, second)

        postProcess(models, "first", "second")

        assertEquals(1, models.enumerations)
        assertEquals(2, models.processed.size)
        assertSame(first, models.processed[0])
        assertSame(second, models.processed[1])

        val replacement = library("Gradle: first")
        val nextModels = ProjectLibraries(replacement)

        postProcess(nextModels, "first")

        assertEquals(1, nextModels.enumerations)
        assertSame(replacement, nextModels.processed.single())
    }

    @Test
    fun `uses the first library with the matching internal name`() {
        val first = library("Gradle: dependency", KotlinJavaScriptLibraryKind)
        val duplicate = library("Gradle: dependency")
        val sameExternalName = library("dependency")
        val models = ProjectLibraries(sameExternalName, first, duplicate)

        postProcess(models, "dependency", "missing")

        assertSame(first, models.processed.single())
        assertSame(first, models.forgottenKinds.single())
    }

    private fun postProcess(models: ProjectLibraries, vararg names: String) {
        val projectData = ProjectData(systemId, "sample", "/sample", "/sample")
        val projectNode = DataNode(ProjectKeys.PROJECT, projectData, null)
        val libraries = names.map { name -> projectNode.createChild(ProjectKeys.LIBRARY, LibraryData(systemId, name)) }
        service.postProcess(libraries, projectData, project, models.provider)
    }

    private fun library(name: String, kind: PersistentLibraryKind<*>? = null): Library =
        testInterface<LibraryEx> { method, _ ->
            when (method) {
                "getName", "toString" -> name
                "getFiles" -> emptyArray<VirtualFile>()
                "getKind" -> kind
                else -> error("Unexpected Library.$method")
            }
        }

    private class ProjectLibraries(private vararg val libraries: Library) {
        var enumerations = 0
            private set
        val processed = mutableListOf<Library>()
        val forgottenKinds = mutableListOf<Library>()
        val provider = testInterface<IdeModifiableModelsProvider> { method, args ->
            when (method) {
                "getAllLibraries" -> enumerate()
                "findIdeLibrary" -> {
                    val data = args.single() as LibraryData
                    enumerate().firstOrNull { ExternalSystemApiUtil.isRelated(it, data) }
                }
                "getModifiableLibraryModel" -> {
                    val library = args.single() as Library
                    processed += library
                    testInterface<LibraryEx.ModifiableModelEx> { name, _ ->
                        check(name == "forgetKind") { "Unexpected ModifiableModelEx.$name" }
                        forgottenKinds += library
                        null
                    }
                }
                else -> error("Unexpected IdeModifiableModelsProvider.$method")
            }
        }

        private fun enumerate(): Array<out Library> {
            enumerations++
            return libraries
        }
    }
}

private inline fun <reified T : Any> testInterface(crossinline call: (String, Array<out Any?>) -> Any?): T {
    val type = T::class.java
    return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
        call(method.name, args ?: emptyArray())
    })
}
