// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env

import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.testFramework.junit5.eel.params.api.DockerTest
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelSource
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.platform.testFramework.junit5.eel.params.api.WslTest
import com.jetbrains.python.Result
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.parsePathOnEel
import com.jetbrains.python.run.parseRunPathOnEel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import java.nio.file.Path

/**
 * [PY-94905](https://youtrack.jetbrains.com/issue/PY-94905): a path that the user types for a run configuration is a
 * path of the eel of the interpreter. `/root` of a container gives the file in the container, also on a Windows host,
 * where `Path.of("/root")` is `\root` of the host.
 */
@Subsystems.Run
@Layers.Functional
@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.MAC, OS.LINUX])
class ParsePathOnEelTest {

  /** The file chooser and the macros give the IDE form, and a typed path has the eel form. */
  @WslTest("ubuntu", mandatory = false)
  @DockerTest(image = "python:3.13.4", mandatory = false)
  @EelSource
  @ParameterizedTest
  fun `a path in the eel form and in the IDE form give one path`(eelHolder: EelHolder) {
    val eel = eelHolder.eel
    val home = eel.userInfo.home
    val idePath = home.asNioPath()

    assertEquals(idePath, parseRunPathOnEel(home.toString(), eel.descriptor).successOrNull, "The eel form")
    assertEquals(idePath, parseRunPathOnEel(idePath.toString(), eel.descriptor).successOrNull, "The IDE form")
  }

  /**
   * [PY-95321](https://youtrack.jetbrains.com/issue/PY-95321): the file chooser gives the IDE form with `/` on each OS,
   * such as `//wsl.localhost/Ubuntu/root/uv`. The settings show the file as the eel writes it.
   */
  @WslTest("ubuntu", mandatory = false)
  @DockerTest(image = "python:3.13.4", mandatory = false)
  @EelSource
  @ParameterizedTest
  fun `a chosen file and a typed path give one file and one shown text`(eelHolder: EelHolder) {
    val eel = eelHolder.eel
    val file = eel.userInfo.home.resolve("uv")
    val chosen = file.asNioPath().toString().replace('\\', '/')

    for (raw in listOf(chosen, file.toString())) {
      val parsed = parsePathOnEel(raw, eel.descriptor)
      assertEquals(file.asNioPath(), parsed, raw)
      assertEquals(file.toString(), parsed?.asEelPath()?.toString(), raw)
    }
  }

  /** The process resolves a relative path against its working directory. */
  @WslTest("ubuntu", mandatory = false)
  @DockerTest(image = "python:3.13.4", mandatory = false)
  @EelSource
  @ParameterizedTest
  fun `a relative path stays relative`(eelHolder: EelHolder) {
    assertEquals(Path.of("x.py"), parseRunPathOnEel("x.py", eelHolder.eel.descriptor).successOrNull)
  }

  /** A path of the host does not name a file of a remote interpreter, so the run configuration reports it. */
  @WslTest("ubuntu", mandatory = false)
  @DockerTest(image = "python:3.13.4", mandatory = false)
  @EelSource
  @ParameterizedTest
  fun `a host path is no path of a remote eel`(eelHolder: EelHolder, @TempDir hostDir: Path) {
    val descriptor = eelHolder.eel.descriptor
    assumeFalse(descriptor == LocalEelDescriptor, "A host path is a path of the local eel")

    assertInstanceOf(Result.Failure::class.java, parseRunPathOnEel(hostDir.toString(), descriptor))
  }
}
