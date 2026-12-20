// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet")

package com.intellij.platform.buildScripts.distGenerator

import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import java.nio.file.Path

/**
 * An index that places each module of [modules] at its production jar label, over [checkout]. The label tells the half
 * and the package, as `build/bazel-targets.json` does. [testTargets] gives the test jar label of a module, keyed by module.
 */
internal fun syntheticIndex(
  checkout: Path,
  vararg modules: Pair<String, String>,
  testTargets: Map<String, String> = emptyMap(),
): DistBazelIndex {
  return DistBazelIndex(
    targets = BazelTargetsInfo.TargetsFile(
      modules = modules.associate { (module, label) ->
        module to BazelTargetsInfo.TargetsFileModuleDescription(
          productionTargets = listOf(label),
          productionJars = emptyList(),
          testTargets = listOfNotNull(testTargets.get(module)),
          testJars = emptyList(),
          moduleLibraries = emptyMap(),
        )
      },
      projectLibraries = emptyMap(),
      pluginDistributionTargets = emptyMap(),
    ),
    projectRoot = checkout,
  )
}
