package com.intellij.ide.starter

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.useDockerContainer
import com.intellij.ide.starter.models.IdeInfo
import com.intellij.ide.starter.runner.TestContainer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The classpath of this module does not hold `intellij.tools.ide.starter.dockerized`. */
class DockerModuleCheckTest {
  private var useDockerBefore = false

  @BeforeEach
  fun rememberConfiguration() {
    useDockerBefore = ConfigurationStorage.useDockerContainer()
  }

  @AfterEach
  fun restoreConfiguration() {
    ConfigurationStorage.useDockerContainer(useDockerBefore)
  }

  @Test
  fun `a run in Docker without the Docker module fails before the IDE installation`() {
    ConfigurationStorage.useDockerContainer(true)
    var installerRequested = false
    val ideInfo = IdeInfo(
      productCode = "IU",
      platformPrefix = "idea",
      executableFileName = "idea",
      fullName = "IDEA",
      getInstaller = {
        installerRequested = true
        error("the check must fail first")
      },
    )

    val error = shouldThrow<IllegalStateException> { TestContainer.resolveIDE(ideInfo) }

    error.message shouldContain "intellij.tools.ide.starter.dockerized"
    installerRequested shouldBe false
  }
}
