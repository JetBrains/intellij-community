// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.eel

import com.intellij.platform.testFramework.junit5.eel.params.api.DockerTest
import com.intellij.platform.testFramework.junit5.eel.params.api.DockerTestImageProvider
import com.intellij.platform.testFramework.junit5.eel.params.api.SshTest
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.platform.testFramework.junit5.eel.params.api.WslTest
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.condition.OS

/**
 * Builds an Ubuntu 24.04 image with the shells, process tools, and UTF-8 locale that the Terminal tests require.
 */
@TestOnly
class TerminalDockerTestImageProvider : DockerTestImageProvider {
  override val image: String = "ubuntu:24.04"
  override val furtherLines: List<String> = listOf(
    "ENV DEBIAN_FRONTEND=noninteractive",
    "RUN apt-get update -q && apt-get install -q --yes --no-install-recommends bash zsh fish procps coreutils locales && locale-gen en_US.UTF-8 && rm -rf /var/lib/apt/lists/*",
    "ENV LANG=en_US.UTF-8",
  )
}

/**
 * Configures a Terminal `@ParameterizedClass` test to run across Local, Docker, WSL, and SSH Eel environments.
 *
 * This annotation lives in `intellij.terminal.tests` so Community runs execute on `LocalEel`.
 * Ultimate runs execute on the environment that `-Deel.test.fixtures` selects.
 *
 * `osesMayNotHaveRemoteEels` includes all host OSes until https://youtrack.jetbrains.com/issue/MRI-4594 is resolved.
 * Local runs without `IJent` binaries (see https://youtrack.jetbrains.com/issue/IJPL-197291) or remote providers skip unavailable environments.
 */
@TestOnly
@Target(AnnotationTarget.CLASS)
@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
@DockerTest(imageProvider = TerminalDockerTestImageProvider::class, mandatory = false)
@WslTest(mandatory = false)
@SshTest(mandatory = false)
annotation class TerminalTestApplicationWithEel
