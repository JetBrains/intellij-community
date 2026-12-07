// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.move

import com.google.gson.JsonObject
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.refactoring.loadTestConfiguration
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase
import java.io.File

/**
 * Runs the move test of the JSON configuration file [path] in several modules with [runRefactoring], in [withConfiguredRuntime].
 * The test does nothing when the `enabledInK2` value of the configuration is `false`.
 */
fun doMultiModuleMoveTest(
    fixture: KotlinMultiModuleFixture,
    path: String,
    runRefactoring: (path: String, config: JsonObject, rootDir: VirtualFile, project: Project) -> Unit,
) {
    val config = loadTestConfiguration(File(path))

    val isEnabled = config.get("enabledInK2").asBoolean
    if (!isEnabled) return

    fixture.doTest(File(path).parent) { rootDir, _ ->
        withConfiguredRuntime(fixture, config) {
            runRefactoring(path, config, rootDir, fixture.project)
        }
    }
}

/**
 * Runs [action] with the Kotlin runtime that the `withRuntime`, `modulesWithRuntime`, `modulesWithJsRuntime`
 * and `modulesWithCommonRuntime` values of [config] select. After [action], the modules get their libraries back.
 * Only the changes of the module roots run on the EDT.
 */
fun withConfiguredRuntime(fixture: KotlinMultiModuleFixture, config: JsonObject, action: () -> Unit) {
    val project = fixture.project
    runInEdtAndWait { PluginTestCaseBase.addJdk(fixture.heavyFixture.testRootDisposable, IdeaTestUtil::getMockJdk18) }

    val withRuntime = config["withRuntime"]?.asBoolean ?: false

    val modulesWithJvmRuntime: List<Module>
    val modulesWithJsRuntime: List<Module>
    val modulesWithCommonRuntime: List<Module>

    if (withRuntime) {
        val moduleManager = ModuleManager.getInstance(project)
        modulesWithJvmRuntime = (config["modulesWithRuntime"]?.asJsonArray?.map { moduleManager.findModuleByName(it.asString!!)!! }
            ?: moduleManager.modules.toList())
        runInEdtAndWait { modulesWithJvmRuntime.forEach { ConfigLibraryUtil.configureKotlinRuntimeAndSdk(it, IdeaTestUtil.getMockJdk18()) } }

        modulesWithJsRuntime =
            (config["modulesWithJsRuntime"]?.asJsonArray?.map { moduleManager.findModuleByName(it.asString!!)!! } ?: emptyList())
        runInEdtAndWait { modulesWithJsRuntime.forEach { module -> ConfigLibraryUtil.configureKotlinStdlibJs(module) } }

        modulesWithCommonRuntime =
            (config["modulesWithCommonRuntime"]?.asJsonArray?.map { moduleManager.findModuleByName(it.asString!!)!! }
                ?: emptyList())
        runInEdtAndWait { modulesWithCommonRuntime.forEach { ConfigLibraryUtil.configureKotlinStdlibCommon(it) } }
    } else {
        modulesWithJvmRuntime = emptyList()
        modulesWithJsRuntime = emptyList()
        modulesWithCommonRuntime = emptyList()
    }

    try {
        action()
    } finally {
        runInEdtAndWait {
            modulesWithJvmRuntime.forEach {
                ConfigLibraryUtil.unConfigureKotlinRuntimeAndSdk(it, IdeaTestUtil.getMockJdk18())
            }
            modulesWithJsRuntime.forEach {
                ConfigLibraryUtil.unConfigureKotlinJsRuntimeAndSdk(it, IdeaTestUtil.getMockJdk18())
            }
            modulesWithCommonRuntime.forEach {
                ConfigLibraryUtil.unConfigureKotlinCommonRuntime(it)
            }
        }
    }
}
