// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.restructuredtext

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.idea.TestFor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.pyInterpreterFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.test.env.junit5.pyVenvFixture
import com.intellij.restructuredtext.python.toHtml
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.packaging.common.PythonSimplePackageDetails
import com.jetbrains.python.packaging.repository.PyPiPackageRepository
import com.jetbrains.python.packaging.toolwindow.details.PyPackageDetailsHtmlRender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.pathString
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * PY-90610: the RST preview renders no `raw` block and inserts no file. The preview runs JavaScript, so a raw block
 * could read an inserted local file and send it to a server.
 */
@TestFor(issues = ["PY-90610"])
@PyEnvTestCase
@Subsystems.Editing
@Layers.Functional
internal class RestPreviewSafetyEnvTest {
  private val projectPathFixture = tempPathFixture()
  private val secretPathFixture = tempPathFixture()
  private val projectFixture = projectFixture(projectPathFixture)
  private val pyProjectFixture = projectFixture.pyProjectFixture(projectPathFixture)
  private val venvFixture = projectFixture.pyInterpreterFixture().pyVenvFixture(where = projectPathFixture, pyProjectFixture = pyProjectFixture)

  @Test // junit5-skill
  fun `the preview renders no raw block and inserts no local file`(): Unit = timeoutRunBlocking {
    venvFixture.get()
    val text = unsafeRst(writeSecret(secretPathFixture.get()))
    val rst = projectPathFixture.get().resolve("README.rst").apply { writeText(text) }
    val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(rst) ?: fail("No virtual file for $rst")

    val (html, _) = withContext(Dispatchers.IO) { toHtml(text, file, projectFixture.get()) }

    assertThat(html).contains(VISIBLE_TEXT).doesNotContain(SCRIPT_TEXT).doesNotContain(SECRET_TEXT)
  }

  @Test // junit5-skill
  fun `the preview of a trusted project runs on its interpreter`(): Unit = timeoutRunBlocking {
    val marker = markEachStartOf(venvBinary())

    val (html, _) = preview()

    assertThat(html).contains(VISIBLE_TEXT)
    assertThat(starts(marker)).anyMatch { REST_HELPER in it }
  }

  @Test // junit5-skill
  @SystemProperty(TrustedProjects.TRUST_HEADLESS_DISABLED_PROPERTY, "false")
  fun `the preview of an untrusted project does not start its interpreter`(): Unit = timeoutRunBlocking {
    val python = venvBinary()
    TrustedProjects.setProjectTrusted(projectFixture.get(), false)
    val marker = markEachStartOf(python)

    preview()

    // The project is not open, so the exec service does not block the packaging updates that also run the venv.
    assertThat(starts(marker)).noneMatch { REST_HELPER in it }
  }

  @Test // junit5-skill
  fun `the preview shows the error output of docutils as text`(): Unit = timeoutRunBlocking {
    venvFixture.get()

    // A title of a lower level after a title of a higher level stops docutils, and its error quotes the title.
    val (html, error) = preview("Title\n=====\n\nSub\n---\n\nThird\n~~~~~\n\nAgain\n=====\n\n<b id=\"quoted\">Back</b>\n~~~~~~~~~~~~~~~~~~~~~~~\n")

    assertThat(html).isEmpty()
    assertThat(error).contains("Title level inconsistent").contains("&lt;b id=").doesNotContain("<b id=")
    // Only the output of docutils. The command line of the helper means nothing to the user.
    assertThat(error).doesNotContain(REST_HELPER)
  }

  private suspend fun venvBinary(): Path = venvFixture.get().pythonBinaryPath ?: fail("The venv has no Python binary")

  private suspend fun preview(text: String = "$VISIBLE_TEXT\n"): Pair<String, String> = withContext(Dispatchers.IO) {
    val rst = projectPathFixture.get().resolve("README.rst").apply { writeText(text) }
    val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(rst) ?: fail("No virtual file for $rst")
    toHtml(rst.readText(), file, projectFixture.get())
  }

  /**
   * Puts a `sitecustomize.py` into the venv of [python]. Each run of the venv Python then adds its command line to the
   * returned marker file when it exits.
   */
  private suspend fun markEachStartOf(python: Path): Path = withContext(Dispatchers.IO) {
    val venv = python.parent.parent
    val sitePackages = Files.walk(venv).use { paths -> paths.filter { it.name == "site-packages" }.findFirst().orElseThrow() }
    val marker = secretPathFixture.get().resolve("interpreter-started.marker")
    val markerString = "'" + marker.pathString.replace("\\", "\\\\").replace("'", "\\'") + "'"
    sitePackages.resolve("sitecustomize.py").writeText("""
      |import atexit, sys
      |atexit.register(lambda: open($markerString, 'a').write(' '.join(sys.argv) + '\n'))
      |""".trimMargin())
    marker
  }

  /** The command lines that the marker of [markEachStartOf] holds. */
  private fun starts(marker: Path): List<String> = if (marker.exists()) marker.readLines() else emptyList()
}

private const val REST_HELPER = "rst2smth.py"

/**
 * PY-90610: a package description from a package index renders no `raw` block and inserts no file, as on PyPI. The
 * warnings about the two directives are hidden, as PyPI hides them.
 */
@TestFor(issues = ["PY-90610"])
@PyEnvTestCase
@Subsystems.Packaging
@Layers.Functional
internal class PyPackageDescriptionRstEnvTest {
  private val projectPathFixture = tempPathFixture()
  private val secretPathFixture = tempPathFixture()
  private val projectFixture = projectFixture(projectPathFixture)
  private val pyProjectFixture = projectFixture.pyProjectFixture(projectPathFixture)
  private val venvFixture = projectFixture.pyInterpreterFixture().pyVenvFixture(where = projectPathFixture, pyProjectFixture = pyProjectFixture)

  @Test // junit5-skill
  fun `a package description renders no raw block and inserts no local file`(): Unit = timeoutRunBlocking {
    val details = PythonSimplePackageDetails(name = "described", repository = PyPiPackageRepository,
                                             description = unsafeRst(writeSecret(secretPathFixture.get())),
                                             descriptionContentType = "text/x-rst")

    val html = PyPackageDetailsHtmlRender(projectFixture.get(), venvFixture.get()).getHtml(details)

    assertThat(html).contains(VISIBLE_TEXT).doesNotContain(SCRIPT_TEXT).doesNotContain(SECRET_TEXT).doesNotContain("disabled")
  }
}

private const val VISIBLE_TEXT = "Visible paragraph of the description."
private const val SCRIPT_TEXT = "window.rawBlockRan"
private const val SECRET_TEXT = "SECRET_TEXT_OF_A_LOCAL_FILE"

/** A local file outside the project, with [SECRET_TEXT] in it. */
private fun writeSecret(dir: Path): Path = dir.resolve("secret.txt").apply { writeText("$SECRET_TEXT\n") }

/** RST with a paragraph, a raw block with a script, and an include of [secret]. */
private fun unsafeRst(secret: Path): String = """
  |$VISIBLE_TEXT
  |
  |.. raw:: html
  |
  |   <script>$SCRIPT_TEXT = true</script>
  |
  |.. include:: ${secret.pathString}
  |   :literal:
  |""".trimMargin()
