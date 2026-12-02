package com.intellij.ide.starter.buildTool

import com.intellij.ide.starter.optionElement
import com.intellij.ide.starter.optionValue
import com.intellij.ide.starter.starterTestContext
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeText

/**
 * Every test writes with the public API and reads the config back from the file, because the file is what the IDE
 * reads on startup. The names of the component and the options are literals here, so a test states which option the
 * IDE gets.
 */
class MavenBuildToolTest {
  @TempDir
  lateinit var tempDir: Path

  private val projectHome: Path get() = tempDir / "projects" / "my-project"
  private val workspaceXml: Path get() = projectHome / ".idea" / "workspace.xml"

  @Test
  fun `the sources download is turned off in a workspace config that does not exist`() {
    projectHome.createDirectories()

    mavenBuildTool().disableSourcesDownload()

    downloadSourcesAutomatically() shouldBe "false"
  }

  @Test
  fun `the sources download is turned off and the other settings stay`() {
    workspaceXml.parent.createDirectories()
    workspaceXml.writeText("""
      <project version="4">
        <component name="CompilerWorkspaceConfiguration">
          <option name="PARALLEL_COMPILATION" value="true" />
        </component>
        <component name="MavenImportPreferences">
          <option name="importingSettings">
            <MavenImportingSettings>
              <option name="downloadSourcesAutomatically" value="true" />
              <option name="downloadDocsAutomatically" value="true" />
            </MavenImportingSettings>
          </option>
        </component>
      </project>
    """.trimIndent())

    mavenBuildTool().disableSourcesDownload()

    downloadSourcesAutomatically() shouldBe "false"
    importingSetting("downloadDocsAutomatically") shouldBe "true"
    optionValue(workspaceXml, "CompilerWorkspaceConfiguration", "PARALLEL_COMPILATION") shouldBe "true"
  }

  private fun downloadSourcesAutomatically(): String? = importingSetting("downloadSourcesAutomatically")

  /** The value of the option [name] of the Maven importing settings in the workspace config. */
  private fun importingSetting(name: String): String? =
    optionElement(workspaceXml, "MavenImportPreferences", "importingSettings")
      ?.getChild("MavenImportingSettings")
      ?.getChildren("option")
      ?.firstOrNull { it.getAttributeValue("name") == name }
      ?.getAttributeValue("value")

  private fun mavenBuildTool(): MavenBuildTool = MavenBuildTool(starterTestContext(
    testHome = tempDir / "test-home",
    testName = "maven-build-tool-test",
    projectPath = projectHome,
  ))
}
