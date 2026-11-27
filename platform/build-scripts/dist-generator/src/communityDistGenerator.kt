// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import com.intellij.openapi.application.ArchivedCompilationContextUtil
import com.intellij.platform.buildScripts.pluginModelTool.loadGeneratorJpsProject
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import org.jetbrains.intellij.build.productLayout.stats.FileChangeStatus
import org.jetbrains.intellij.build.telemetry.withoutTracer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * The community binary: it regenerates the distribution files of the community half.
 *
 * Run `bazel run //build:dist_generator` in `community/`, or `bazel run @community//build:dist_generator` in the
 * monorepo root. Both runs find one community root, see [findCommunityRoot], so both write the same bytes.
 *
 * Arguments:
 * - `--check`: write nothing, print each file that is out of sync, and exit with 1 when a file is out of sync.
 * - `--verify-plan-units`: also compute the plan of each request and check it against its plan unit.
 * - `--report-ij-plugin-components`: also print the `ij_plugin` conformance report of the half, see
 *   [renderIjPluginConformanceReport]. It sets [IJ_PLUGIN_REPORT_PROPERTY].
 *
 * The binary writes only below the community root. It writes no Product DSL XML, because the ultimate tool
 * `bazel run //platform/buildScripts:plugin-model-tool` is the one writer of that XML. The ultimate tool also runs this
 * community half, through the same [computeCommunityHalf]. The ultimate tool reads the community rows of the monorepo
 * `bazel-targets.json`, and this binary reads the targets JSON of the community converter.
 */
@ApiStatus.Internal
object CommunityDistGenerator {
  @JvmStatic
  fun main(args: Array<String>) {
    val options = parseCommunityDistOptions(args)
    if (options.reportIjPluginComponents) {
      System.setProperty(IJ_PLUGIN_REPORT_PROPERTY, "true")
    }
    val communityRoot = findCommunityRoot(Path.of(System.getenv(BUILD_WORKSPACE_DIRECTORY_ENV) ?: System.getProperty("user.dir")))
    var outOfSync = false
    withoutTracer {
      val result = generateCommunityDist(communityRoot = communityRoot, commit = options.commit, verifyPlanUnits = options.verifyPlanUnits)
      for (diff in result.diffs) {
        println("out of sync: ${communityRoot.relativize(diff.path)} (${diff.changeType})")
      }
      val changed = if (options.commit) "${result.files.count { it.status != FileChangeStatus.UNCHANGED }} changed" else "${result.diffs.size} out of sync"
      println("Community half $communityRoot: ${result.files.size} distribution files, $changed")
      outOfSync = !options.commit && result.diffs.isNotEmpty()
    }
    if (outOfSync) {
      exitProcess(1)
    }
  }
}

/** The environment variable in which `bazel run` names the workspace that the command started in. */
private const val BUILD_WORKSPACE_DIRECTORY_ENV: String = "BUILD_WORKSPACE_DIRECTORY"

/** The file at the root of the community checkout. */
internal const val COMMUNITY_ROOT_MARKER: String = ".community.root.marker"

/** The arguments of the community binary. */
private class CommunityDistOptions(
  @JvmField val commit: Boolean,
  @JvmField val verifyPlanUnits: Boolean,
  @JvmField val reportIjPluginComponents: Boolean,
)

private const val REPORT_IJ_PLUGIN_COMPONENTS_OPTION = "--report-ij-plugin-components"

/** Parses the arguments of [CommunityDistGenerator]. An unknown argument stops the run and names the argument. */
private fun parseCommunityDistOptions(args: Array<String>): CommunityDistOptions {
  val unknown = args.filterNot { it == "--check" || it == "--verify-plan-units" || it == REPORT_IJ_PLUGIN_COMPONENTS_OPTION }
  require(unknown.isEmpty()) {
    "Unknown arguments $unknown. The community binary accepts --check, --verify-plan-units and $REPORT_IJ_PLUGIN_COMPONENTS_OPTION."
  }
  return CommunityDistOptions(
    commit = "--check" !in args,
    verifyPlanUnits = "--verify-plan-units" in args,
    reportIjPluginComponents = REPORT_IJ_PLUGIN_COMPONENTS_OPTION in args,
  )
}

/**
 * The community checkout that [start] is in, or the one below it: the first directory from [start] up that holds
 * [COMMUNITY_ROOT_MARKER], or whose `community/` holds it.
 *
 * `bazel run` from `community/` starts at the community root. `bazel run` from the monorepo root starts one level above
 * it. The JPS-to-Bazel converter finds its community root in the same way.
 */
@ApiStatus.Internal
fun findCommunityRoot(start: Path): Path {
  var current: Path? = start.toAbsolutePath().normalize()
  while (current != null) {
    if (Files.exists(current.resolve(COMMUNITY_ROOT_MARKER))) {
      return current
    }
    val nested = current.resolve(COMMUNITY_ROOT_DIRECTORY)
    if (Files.exists(nested.resolve(COMMUNITY_ROOT_MARKER))) {
      return nested
    }
    current = current.parent
  }
  error("No community root at $start or above it: no directory holds $COMMUNITY_ROOT_MARKER")
}

/**
 * Renders the community half over the community checkout [communityRoot], and writes it when [commit]. Otherwise, the
 * result reports each changed file as a diff.
 *
 * The run reads the community targets JSON through [BazelTargetsInfo.loadBazelTargetsJson]. Under Bazel, the property
 * `intellij.build.bazel.targets.json.file` of the binary names the output of `//build:community_bazel_targets_json`.
 * Otherwise, the file is `build/bazel-targets.json` below [communityRoot]. Its jar paths are relative to [communityRoot].
 * The run fails when the file does not exist, and the message names the converter that writes it.
 */
internal fun generateCommunityDist(communityRoot: Path, commit: Boolean, verifyPlanUnits: Boolean): DistHalvesFiles {
  check(distPlanInputExists(communityRoot)) {
    "The community half needs ${ArchivedCompilationContextUtil.getBazelTargetsJsonPath(communityRoot)}." +
    " Run ./build/jpsModelToBazelCommunityOnly.cmd in the community root first."
  }
  return renderCommunityHalf(
    communityRoot = communityRoot,
    projectHome = communityRoot,
    project = loadGeneratorJpsProject(communityRoot),
    targets = BazelTargetsInfo.loadBazelTargetsJson(communityRoot),
    commit = commit,
    verifyPlanUnits = verifyPlanUnits,
  )
}
