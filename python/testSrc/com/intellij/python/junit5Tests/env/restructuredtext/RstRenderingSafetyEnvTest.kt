// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.restructuredtext

import com.intellij.idea.TestFor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.pyInterpreterFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.test.env.junit5.pyVenvFixture
import com.intellij.restructuredtext.python.toHtml
import com.intellij.testFramework.common.timeoutRunBlocking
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
import java.nio.file.Path
import kotlin.io.path.pathString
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

    val (html, _) = withContext(Dispatchers.IO) { toHtml(text, file, projectFixture.get()) } ?: fail("No preview")

    assertThat(html).contains(VISIBLE_TEXT).doesNotContain(SCRIPT_TEXT).doesNotContain(SECRET_TEXT)
  }
}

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
