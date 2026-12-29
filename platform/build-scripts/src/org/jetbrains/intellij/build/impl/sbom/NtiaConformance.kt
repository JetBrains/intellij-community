// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.sbom

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.platform.buildScripts.concurrency.Joiner
import com.intellij.platform.buildScripts.concurrency.taskScope
import kotlinx.coroutines.CancellationException
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.impl.Docker
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.retryWithExponentialBackOff
import java.nio.file.Path
import kotlin.io.path.name

/** Off by default, because the check needs Docker and downloads the checker. */
private val STRICT_MODE: Boolean = System.getProperty("intellij.build.sbom.strictMode", "false").toBoolean()

/**
 * Checks the SBOM documents with the [NTIA checker](https://pypi.org/project/ntia-conformance-checker/) in the strict mode.
 */
internal fun checkNtiaConformance(documents: List<Path>, context: BuildContext) {
  if (!STRICT_MODE || !Docker.isAvailable || SystemInfoRt.isWindows) {
    return
  }

  val ntiaChecker = "ntia-checker"
  retryWithExponentialBackOff {
    // the free runner, because the retry takes a plain action and the `BuildContext` member still suspends
    runProcess(
      args = listOf("docker", "build", ".", "--tag", ntiaChecker),
      workingDir = context.paths.communityHomeDir.resolve("platform/build-scripts/resources/sbom/$ntiaChecker"),
      stdOutConsumer = context.messages::info,
      stdErrConsumer = context.messages::warning,
    )
  }
  taskScope(joiner = Joiner.awaitAllOrThrow()) {
    for (document in documents) {
      fork("NTIA conformance check for ${document.name}") {
        try {
          context.runProcess(
            args = listOf(
              "docker", "run", "--rm",
              "--volume=${document.parent}:${document.parent}:ro",
              ntiaChecker, "--file", "${document.toAbsolutePath()}", "--verbose"
            ),
            attachStdOutToException = true,
          )
        }
        catch (e: CancellationException) {
          throw e
        }
        catch (e: Exception) {
          context.messages.logErrorAndThrow(
            """
           Generated SBOM $document is not NTIA-conformant. 
           Please look for 'Components missing a supplier' in the suppressed exceptions and specify all missing suppliers.
           You may use https://package-search.jetbrains.com/ to search for them.
          """.trimIndent(), e
          )
        }
      }
    }
    join()
  }
}
