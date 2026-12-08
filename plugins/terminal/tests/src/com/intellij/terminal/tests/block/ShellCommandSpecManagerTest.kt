// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.terminal.completion.spec.ShellName
import com.intellij.terminal.completion.spec.ShellRuntimeContext
import com.intellij.terminal.tests.block.util.TestCommandSpecsProvider
import com.intellij.terminal.tests.block.util.TestJsonCommandSpecsProvider
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.completion.ShellCommandSpecsManagerImpl
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpec
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpecConflictStrategy
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpecInfo
import org.jetbrains.plugins.terminal.block.completion.spec.ShellCommandSpecsProvider
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellMergedCommandSpec
import org.jetbrains.plugins.terminal.block.completion.spec.impl.ShellRuntimeContextImpl
import org.jetbrains.plugins.terminal.testFramework.completion.impl.DummyShellCommandExecutor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class ShellCommandSpecManagerTest {
  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  private val commandName: String = "main"

  private val commandSpecsManager: ShellCommandSpecsManagerImpl
    get() = ShellCommandSpecsManagerImpl.getInstance()

  /** In this test, real context is not required */
  private val runtimeContext: ShellRuntimeContext = createDummyRuntimeContext()

  @Test
  fun `check that there are no subcommands in a light spec`(): Unit = runBlocking {
    mockCommandSpecProviders(TestJsonCommandSpecsProvider())

    val lightSpec = commandSpecsManager.getLightCommandSpec(commandName)
    assertNotNull(lightSpec, "Failed to find $commandName command spec")

    val subcommands = lightSpec!!.subcommandsGenerator.generate(runtimeContext)
    assertThat(subcommands).describedAs("There should be no subcommands in a light spec").isNullOrEmpty()
  }

  @Test
  fun `load command spec for subcommand from separate file`(): Unit = runBlocking {
    mockCommandSpecProviders(TestJsonCommandSpecsProvider())

    val spec = commandSpecsManager.getCommandSpec(commandName)
    assertNotNull(spec, "Failed to load $commandName command spec")

    val subcommands = spec!!.subcommandsGenerator.generate(runtimeContext)
    assertTrue(subcommands.isNotEmpty(), "Subcommands are empty: $spec")

    val subcommand = subcommands.first()
    assertThat(subcommand.allOptionsGenerator.generate(runtimeContext)).describedAs("Subcommand options are not empty in a light spec: $subcommand").isNullOrEmpty()

    val loadedSubcommand = commandSpecsManager.getFullCommandSpec(subcommand)
    assertTrue(loadedSubcommand.allOptionsGenerator.generate(runtimeContext).isNotEmpty(),
               "The subcommand is not fully loaded: $loadedSubcommand")
  }

  @Test
  fun `replace default json-based spec with kotlin-based spec`(): Unit = runBlocking {
    val replacingSpec = ShellCommandSpec(commandName) {}
    val replacingSpecProvider = TestCommandSpecsProvider(ShellCommandSpecInfo.create(replacingSpec, ShellCommandSpecConflictStrategy.REPLACE))
    mockCommandSpecProviders(TestJsonCommandSpecsProvider(), replacingSpecProvider)

    val spec = commandSpecsManager.getCommandSpec(commandName)
    assertEquals(replacingSpec, spec, "Json based spec is not replaced with kotlin-based")
  }

  @Test
  fun `override default spec`(): Unit = runBlocking {
    val defaultDesc = "default"
    val overriddenDesc = "overridden"
    val defaultSpec = ShellCommandSpec(commandName) {
      subcommands {
        subcommand("firstCmd") { description(defaultDesc) }
        subcommand("secondCmd") { description(defaultDesc) }
      }
      option("--firstOpt") { description(defaultDesc) }
      dynamicOptions {
        option("--secondOpt") { description(defaultDesc) }
      }
    }
    val overrideSpec = ShellCommandSpec(commandName) {
      subcommands {
        subcommand("secondCmd") {
          description(overriddenDesc)
          subcommands {
            subcommand("secondCmdNewSubCommand")
          }
          option("--secondCmdNewOpt")
        }
        subcommand("thirdCmd")
      }
      option("--secondOpt") { description(overriddenDesc) }
      dynamicOptions {
        option("--thirdOpt")
      }
      argument()
    }

    val specsProvider = TestCommandSpecsProvider(
      ShellCommandSpecInfo.create(defaultSpec, ShellCommandSpecConflictStrategy.DEFAULT),
      ShellCommandSpecInfo.create(overrideSpec, ShellCommandSpecConflictStrategy.OVERRIDE),
    )
    mockCommandSpecProviders(specsProvider)

    val spec = commandSpecsManager.getCommandSpec(commandName) ?: error("Failed to load $commandName command spec")
    val subcommands = spec.subcommandsGenerator.generate(runtimeContext)

    val firstCommand = subcommands.find { it.name == "firstCmd" } ?: error("Failed to find the first command: $subcommands")
    assertTrue(firstCommand.description == defaultDesc,
               "First command is not from default spec: $subcommands")
    val secondCommand = subcommands.find { it.name == "secondCmd" } ?: error("Failed to find the second command: $subcommands")
    assertTrue(secondCommand.description == overriddenDesc, "Second command is not overridden: $subcommands")
    assertTrue(secondCommand.subcommandsGenerator.generate(runtimeContext).size == 1,
               "No single subcommand in the second command: $secondCommand")
    assertTrue(secondCommand.allOptionsGenerator.generate(runtimeContext).size == 1,
               "No single option in the second command: $secondCommand")
    assertTrue(subcommands.any { it.name == "thirdCmd" }, "Third command is not added: $subcommands")

    val options = spec.allOptionsGenerator.generate(runtimeContext)
    val firstOption = options.find { it.name == "--firstOpt" } ?: error("Failed to find the first option: $spec")
    assertTrue(firstOption.description == defaultDesc, "First option is not from default spec: $spec")
    val secondOption = options.find { it.name == "--secondOpt" } ?: error("Failed to find the second option: $spec")
    assertTrue(secondOption.description == overriddenDesc, "Second option is not overridden: $spec")
    assertTrue(options.any { it.name == "--thirdOpt" }, "Third option is not added: $spec")

    assertTrue(spec.arguments.size == 1, "No single argument: $spec")
  }

  @Test
  fun `override replacing spec`(): Unit = runBlocking {
    val replacingSpec = ShellCommandSpec(commandName) {
      subcommands {
        subcommand("firstCmd")
        subcommand("secondCmd")
      }
    }
    val overrideSpec = ShellCommandSpec(commandName) {
      subcommands {
        subcommand("thirdCmd")
      }
    }

    val specsProvider = TestCommandSpecsProvider(
      ShellCommandSpecInfo.create(replacingSpec, ShellCommandSpecConflictStrategy.REPLACE),
      ShellCommandSpecInfo.create(overrideSpec, ShellCommandSpecConflictStrategy.OVERRIDE),
    )
    mockCommandSpecProviders(specsProvider)

    val spec = commandSpecsManager.getCommandSpec(commandName) ?: error("Failed to load $commandName command spec")
    val subcommands = spec.subcommandsGenerator.generate(runtimeContext)
    assertThat(subcommands.map { it.name }).containsExactlyInAnyOrderElementsOf(listOf("firstCmd", "secondCmd", "thirdCmd"))
  }

  @Test
  fun `override not fully loaded json-based spec`(): Unit = runBlocking {
    val overrideSpec = ShellCommandSpec(commandName) {
      subcommands {
        subcommand("sub") {
          option("--newOpt")
        }
      }
    }

    val overrideSpecProvider = TestCommandSpecsProvider(ShellCommandSpecInfo.create(overrideSpec, ShellCommandSpecConflictStrategy.OVERRIDE))
    mockCommandSpecProviders(TestJsonCommandSpecsProvider(), overrideSpecProvider)

    val spec = commandSpecsManager.getCommandSpec(commandName) ?: error("Failed to load $commandName command spec")
    val subcommands = spec.subcommandsGenerator.generate(runtimeContext)

    val sub = subcommands.find { it.name == "sub" } ?: error("Failed to find the subcommand: $subcommands")
    val fullSub = commandSpecsManager.getFullCommandSpec(sub)
    val options = fullSub.allOptionsGenerator.generate(runtimeContext)
    // if there is no option - then the base spec is not fully loaded
    assertTrue(options.any { it.name == "--someOpt" }, "No option from the base spec: $fullSub")
    assertTrue(options.any { it.name == "--newOpt" }, "No option from the override spec: $fullSub")
  }

  @Test
  fun `check that merged spec is not created for the single overriding spec`(): Unit = runBlocking {
    val overrideSpec = ShellCommandSpec(commandName) {}
    val provider = TestCommandSpecsProvider(ShellCommandSpecInfo.create(overrideSpec, ShellCommandSpecConflictStrategy.OVERRIDE))
    mockCommandSpecProviders(provider)

    val spec = commandSpecsManager.getCommandSpec(commandName) ?: error("Failed to load $commandName command spec")
    assertTrue(spec !is ShellMergedCommandSpec, "Merged command spec is created, while there is only one spec")
  }

  @Test
  fun `check that command spec can be get by name in other case`(): Unit = runBlocking {
    val spec = ShellCommandSpec("Command") {}
    val replacingSpecProvider = TestCommandSpecsProvider(ShellCommandSpecInfo.create(spec, ShellCommandSpecConflictStrategy.DEFAULT))
    mockCommandSpecProviders(replacingSpecProvider)

    assertThat(commandSpecsManager.getCommandSpec("COMMAND")).isNotNull
    assertThat(commandSpecsManager.getLightCommandSpec("COMMAND")).isNotNull
    Unit
  }

  @Test
  fun `restore specs after masking providers with empty list`() = runBlocking {
    val disposable = Disposer.newDisposable()
    ExtensionTestUtil.maskExtensions(ShellCommandSpecsProvider.EP_NAME, emptyList(), disposable)
    try {
      assertThat(commandSpecsManager.getLightCommandSpec("cd")).isNull()
    }
    finally {
      Disposer.dispose(disposable)
    }

    assertThat(commandSpecsManager.getLightCommandSpec("cd")).isNotNull
    Unit
  }

  private fun mockCommandSpecProviders(vararg newProviders: ShellCommandSpecsProvider) {
    ExtensionTestUtil.maskExtensions(ShellCommandSpecsProvider.EP_NAME, newProviders.toList(), testRootDisposable)
  }

  private fun createDummyRuntimeContext(): ShellRuntimeContext {
    return ShellRuntimeContextImpl(
      currentDirectory = "",
      envVariables = emptyMap(),
      commandTokens = listOf(""),
      definedShellName = ShellName("dummy"),
      generatorCommandsRunner = DummyShellCommandExecutor
    )
  }
}
