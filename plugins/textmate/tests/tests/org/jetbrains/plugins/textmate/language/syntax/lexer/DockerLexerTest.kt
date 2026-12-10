package org.jetbrains.plugins.textmate.language.syntax.lexer

import org.jetbrains.plugins.textmate.TestUtil
import org.jetbrains.plugins.textmate.language.syntax.TextMateLexerTester
import kotlin.test.Test

class DockerLexerTest {
  private val lexer = TextMateLexerTester(testDirRelativePath = "docker_vsc", bundleName = TestUtil.DOCKER)

  @Test
  fun dockerfile() = lexer.doTest("Dockerfile", "Dockerfile_after")
}
