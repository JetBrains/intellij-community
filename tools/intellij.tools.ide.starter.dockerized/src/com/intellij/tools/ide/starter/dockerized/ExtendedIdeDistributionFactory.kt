package com.intellij.tools.ide.starter.dockerized

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.useDockerContainer
import com.intellij.ide.starter.ide.IdeDistributionFactory
import com.intellij.ide.starter.ide.InstalledIde
import com.intellij.ide.starter.ide.LinuxIdeDistribution
import com.intellij.ide.starter.ide.MacOsIdeDistribution
import com.intellij.ide.starter.ide.WindowsIdeDistribution
import com.intellij.util.system.OS
import java.nio.file.Path

object ExtendedIdeDistributionFactory : IdeDistributionFactory {
  override fun installIDE(unpackDir: Path, executableFileName: String): InstalledIde {
    val distribution = when {
      ConfigurationStorage.useDockerContainer() -> LinuxIdeDistribution()
      OS.CURRENT == OS.macOS -> MacOsIdeDistribution()
      OS.CURRENT == OS.Windows -> WindowsIdeDistribution()
      OS.CURRENT == OS.Linux -> LinuxIdeDistribution()
      else -> error("Not supported ide distribution: $unpackDir")
    }
    return distribution.installIde(unpackDir, executableFileName)
  }
}