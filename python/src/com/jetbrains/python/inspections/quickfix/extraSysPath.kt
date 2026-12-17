// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix

import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.python.PyHelper
import com.intellij.python.sdk.backend.pythonInterpreterAsync
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.sdk.activationEnvironment
import com.jetbrains.python.sdk.executeHelper
import java.io.File
import kotlin.time.Duration.Companion.seconds

private val EXTRA_SYS_PATH_HELPER = PyHelper("extra_syspath.py")

/**
 * The `sys.path` entries that the module [qualifiedName] needs, as the `extra_syspath.py` helper reports them on the
 * interpreter of [sdk]. The helper runs in the activation environment of the SDK, such as the one of a conda environment.
 */
@RequiresBackgroundThread
internal fun extraSysPathBlocking(sdk: Sdk, qualifiedName: String): PyResult<List<String>> =
  runBlockingMaybeCancellable {
    val activation = sdk.activationEnvironment().successOrNull.orEmpty()
    val options = ExecOptions(env = activation, timeout = 5.seconds)
    ExecService().executeHelper(sdk.pythonInterpreterAsync(), EXTRA_SYS_PATH_HELPER, Args(qualifiedName), options)
      .mapSuccess { StringUtil.split(it.trim(), File.pathSeparator) }
  }
