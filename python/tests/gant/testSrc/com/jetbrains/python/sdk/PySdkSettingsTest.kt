package com.jetbrains.python.sdk

import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.venvReader.VirtualEnvReader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.io.path.absolutePathString

@Subsystems.Interpreters
@Layers.Functional
class PySdkSettingsTest {
  @Test
  fun testPreferredVirtualEnvBasePath() {
    val settings = PySdkSettings()

    val defaultVenvDir = VirtualEnvReader().getVEnvRootDir().absolutePathString()
    var preferredPath = settings.getPreferredVirtualEnvBasePath(null)
    assertEquals(defaultVenvDir, preferredPath)

    val projectPath = "/path/to/project"
    val projectVenv = "$projectPath/${VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME}"
    preferredPath = settings.getPreferredVirtualEnvBasePath(projectPath)
    assertEquals(projectVenv, preferredPath)

    settings.onVirtualEnvCreated("/path/to/sdk", projectVenv, projectPath)
    preferredPath = settings.getPreferredVirtualEnvBasePath(projectPath)
    assertEquals(projectVenv, preferredPath)

    // created venv outside of project
    settings.onVirtualEnvCreated("/path/to/sdk", "$defaultVenvDir/.venv", projectPath)
    preferredPath = settings.getPreferredVirtualEnvBasePath(projectPath)
    assertEquals("$defaultVenvDir/project", preferredPath)
  }
}