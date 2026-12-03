// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.productRunner

import com.intellij.platform.buildScripts.devLaunch.readBootClassPath
import com.intellij.platform.buildScripts.devLaunch.readVmOptions
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.VmProperties
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration

/**
 * Creates an [IntellijProductRunner] that runs the IDE of the distribution home [home] on this host.
 *
 * [home] holds `lib` and `product-info.json`. On macOS it is the `Contents` directory of the app. The runner takes the class
 * path and the VM options of the first launch from `product-info.json`, as the native launcher does. The JVM is the
 * runtime of the build, see [BuildContext.stableJavaExecutable].
 */
@ApiStatus.Internal
fun createDistributionHomeProductRunner(home: Path, context: BuildContext): IntellijProductRunner {
  return DistributionHomeProductRunner(home = home, context = context)
}

private class DistributionHomeProductRunner(
  private val home: Path,
  private val context: BuildContext,
) : IntellijProductRunner {
  override fun runProduct(args: List<String>, additionalVmProperties: VmProperties, timeout: Duration) {
    val appStarterId = args.firstOrNull() ?: "appStarter"
    Files.createDirectories(context.paths.tempDir)
    doRunApplicationStarter(
      appStarterId = appStarterId,
      context = context,
      classpath = readBootClassPath(home).map { it.toString() },
      args = args,
      timeout = timeout,
      homePath = home,
      vmProperties = additionalVmProperties,
      isFinalClassPath = true,
      vmOptions = readVmOptions(home),
      tempDir = Files.createTempDirectory(context.paths.tempDir, appStarterId),
    )
  }
}
