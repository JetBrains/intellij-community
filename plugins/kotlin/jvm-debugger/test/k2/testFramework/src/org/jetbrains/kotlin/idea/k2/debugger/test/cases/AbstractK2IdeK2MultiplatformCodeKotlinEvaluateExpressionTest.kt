// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.debugger.test.cases

import com.intellij.openapi.project.Project
import org.jetbrains.kotlin.config.JvmClosureGenerationScheme
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.idea.debugger.test.AbstractIrKotlinEvaluateExpressionInMppTest
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions
import org.jetbrains.kotlin.idea.debugger.test.MppDebuggerCompilerFacility
import org.jetbrains.kotlin.idea.debugger.test.TestCompileConfiguration
import org.jetbrains.kotlin.idea.debugger.test.TestFileWithModule

abstract class AbstractK2IdeK2MultiplatformCodeKotlinEvaluateExpressionTest : AbstractIrKotlinEvaluateExpressionInMppTest(
    KotlinDebuggerTestOptions()
        .withCompileWithK2(true)
        .withLambdasGenerationScheme(JvmClosureGenerationScheme.INDY),
    ::K2MppDebuggerCompilerFacility,
)

private class K2MppDebuggerCompilerFacility(
    project: Project,
    files: List<TestFileWithModule>,
    jvmTarget: JvmTarget,
    compileConfig: TestCompileConfiguration,
) : MppDebuggerCompilerFacility(project, files, jvmTarget, compileConfig)
