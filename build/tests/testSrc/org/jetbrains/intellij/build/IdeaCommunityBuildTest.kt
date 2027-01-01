// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import OpenSourceCommunityInstallersBuildTarget
import com.intellij.openapi.application.PathManager
import com.intellij.platform.buildScripts.testFramework.runEssentialPluginsTest
import com.intellij.platform.buildScripts.testFramework.runTestBuild
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

class IdeaCommunityBuildTest {
  @Test
  fun build(testInfo: TestInfo) {
    val homePath = PathManager.getHomeDirFor(javaClass)!!
    val productProperties = IdeaCommunityProperties(COMMUNITY_ROOT.communityRoot)
    runTestBuild(
      homeDir = COMMUNITY_ROOT.communityRoot,
      testInfo = testInfo,
      productProperties = productProperties,
    ) {
      it.classOutDir = it.classOutDir ?: "$homePath/out/classes"
      /**
       * [com.intellij.platform.buildScripts.testFramework.customizeBuildOptionsForTest] modified [BuildOptions.buildStepsToSkip]
       * which should never be changed for this test because it's expected to match the production behavior
       */
      it.buildStepsToSkip = OpenSourceCommunityInstallersBuildTarget.OPTIONS.buildStepsToSkip +
                            // no need to publish TeamCity artifacts from a test
                            BuildOptions.TEAMCITY_ARTIFACTS_PUBLICATION_STEP
      if (OsFamily.currentOs == OsFamily.MACOS) {
        // `buildDistributions` runs NSIS on the host, and that does not work well on macOS
        it.buildStepsToSkip += BuildOptions.WINDOWS_EXE_INSTALLER_STEP
      }
      // The compression of an installer uses all CPU cores for minutes. One installer checks the NSIS step.
      it.windowsExeInstallerArch = JvmArchitecture.x64
    }
  }

  @Test
  fun `essential plugins depend only on essential plugins`() {
    val homePath = PathManager.getHomeDirFor(javaClass)!!
    runEssentialPluginsTest(
      homePath = homePath,
      productProperties = IdeaCommunityProperties(COMMUNITY_ROOT.communityRoot),
      buildTools = ProprietaryBuildTools.DUMMY,
    )
  }
}
