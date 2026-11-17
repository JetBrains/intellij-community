// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.execution

import org.jetbrains.idea.maven.execution.run.presentableCommandLine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MavenPresentableCommandLineTest {

  @Test
  fun `posix command line quotes an argument with spaces`() {
    val command = listOf(
      "/bin/sh",
      "/opt/maven/bin/mvn",
      "-Didea.version=2027.1",
      "-Dexec.args=-classpath %classpath demo.app.Main",
      "exec:exec",
      "-f",
      "pom.xml",
    )

    assertEquals(
      "/bin/sh /opt/maven/bin/mvn -Didea.version=2027.1 '-Dexec.args=-classpath %classpath demo.app.Main' exec:exec -f pom.xml",
      presentableCommandLine(command, windows = false),
    )
  }

  @Test
  fun `posix command line quotes shell characters`() {
    val command = listOf("/bin/sh", "/home/user/my tools/mvn", "-Dgreeting=it's", "-Dpattern=*.xml", "-Dempty=", "")

    assertEquals(
      """/bin/sh '/home/user/my tools/mvn' '-Dgreeting=it'"'"'s' '-Dpattern=*.xml' -Dempty= ''""",
      presentableCommandLine(command, windows = false),
    )
  }

  @Test
  fun `windows command line quotes an argument with spaces`() {
    val command = listOf(
      "C:\\Program Files\\maven\\bin\\mvn.cmd",
      "-Didea.version=2027.1",
      "-Dexec.args=-classpath %classpath demo.app.Main",
      "exec:exec",
    )

    assertEquals(
      "\"C:\\Program Files\\maven\\bin\\mvn.cmd\" -Didea.version=2027.1 \"-Dexec.args=-classpath %classpath demo.app.Main\" exec:exec",
      presentableCommandLine(command, windows = true),
    )
  }
}
