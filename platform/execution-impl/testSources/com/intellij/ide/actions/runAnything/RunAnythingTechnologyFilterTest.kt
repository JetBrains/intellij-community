// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions.runAnything

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.filters.TextConsoleBuilder
import com.intellij.ide.actions.runAnything.activity.RunAnythingProvider
import com.intellij.ide.actions.runAnything.activity.RunAnythingProviderBase
import com.intellij.ide.actions.runAnything.commands.RunAnythingCommandCustomizer
import com.intellij.ide.actions.runAnything.groups.RunAnythingCompletionGroup
import com.intellij.ide.actions.runAnything.groups.RunAnythingHelpGroup
import com.intellij.ide.actions.runAnything.handlers.RunAnythingCommandHandler
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.FakeTechnologyFilterBase
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Run Anything reads its providers, help groups, command handlers and command customizers with the project,
 * so [TechnologyFilter] applies to them.
 *
 * The tests register extensions of [excludedModule] and [applicableModule] with different commands and titles.
 * An extension of [applicableModule] shows that the filtered read keeps the extensions that apply.
 */
@TestApplication
internal class RunAnythingTechnologyFilterTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project: Project
    get() = projectFixture.get()

  private val excludedModule = DefaultPluginDescriptor("runAnything.technology.excluded")
  private val applicableModule = DefaultPluginDescriptor("runAnything.technology.applicable")

  @TestDisposable
  lateinit var testDisposable: Disposable

  @BeforeEach
  fun restrictProject() {
    installFilter(ExcludingFilter(project, excludedModule))
  }

  @Test
  fun providersSkipProviderOfExcludedModule() {
    val excluded = registerExcluded(RunAnythingProvider.EP_NAME, excludedProvider())
    val applicable = registerApplicable(RunAnythingProvider.EP_NAME, applicableProvider())

    assertThat(RunAnythingUtil.getProviders(dataContext())).contains(applicable).doesNotContain(excluded)
  }

  @Test
  fun providersIncludeProviderWithoutRestriction() {
    val provider = registerExcluded(RunAnythingProvider.EP_NAME, excludedProvider())
    installFilter(ExcludingFilter(project, null))

    assertThat(RunAnythingUtil.getProviders(dataContext())).contains(provider)
  }

  @Test
  fun matchedProviderSkipsProviderOfExcludedModule() {
    val excluded = registerExcluded(RunAnythingProvider.EP_NAME, excludedProvider())
    val applicable = registerApplicable(RunAnythingProvider.EP_NAME, applicableProvider())

    assertThat(RunAnythingProvider.findMatchedProvider(dataContext(), APPLICABLE_COMMAND)).isSameAs(applicable)
    assertThat(RunAnythingProvider.findMatchedProvider(dataContext(), EXCLUDED_COMMAND)).isNotSameAs(excluded)
  }

  @Test
  fun helpListSkipsProviderOfExcludedModule() {
    registerExcluded(RunAnythingProvider.EP_NAME, excludedProvider())
    registerApplicable(RunAnythingProvider.EP_NAME, applicableProvider())

    val titles = RunAnythingSearchListModel.RunAnythingHelpListModel(project).groups.map { it.title }

    assertThat(titles).contains(APPLICABLE_HELP_TITLE).doesNotContain(EXCLUDED_HELP_TITLE)
  }

  @Test
  fun helpListSkipsHelpGroupOfExcludedModule() {
    val excluded = registerExcluded(RunAnythingHelpGroup.EP_NAME, helpGroup(EXCLUDED_HELP_GROUP_TITLE))
    val applicable = registerApplicable(RunAnythingHelpGroup.EP_NAME, helpGroup(APPLICABLE_HELP_GROUP_TITLE))

    val groups = RunAnythingSearchListModel.RunAnythingHelpListModel(project).groups

    assertThat(groups).anyMatch { it === applicable }.noneMatch { it === excluded }
  }

  @Test
  fun completionGroupsSkipProviderOfExcludedModule() {
    registerExcluded(RunAnythingProvider.EP_NAME, excludedProvider())
    registerApplicable(RunAnythingProvider.EP_NAME, applicableProvider())

    val titles = RunAnythingCompletionGroup.createCompletionGroups(project).map { it.title }

    assertThat(titles).contains(APPLICABLE_COMPLETION_TITLE).doesNotContain(EXCLUDED_COMPLETION_TITLE)
  }

  @Test
  fun matchedHandlerSkipsHandlerOfExcludedModule() {
    registerExcluded(RunAnythingCommandHandler.EP_NAME, TestHandler(EXCLUDED_COMMAND))
    val applicable = registerApplicable(RunAnythingCommandHandler.EP_NAME, TestHandler(APPLICABLE_COMMAND))

    assertThat(RunAnythingCommandHandler.getMatchedHandler(project, APPLICABLE_COMMAND)).isSameAs(applicable)
    assertThat(RunAnythingCommandHandler.getMatchedHandler(project, EXCLUDED_COMMAND)).isNull()
  }

  @Test
  fun commandLineSkipsCustomizerOfExcludedModule() {
    registerExcluded(RunAnythingCommandCustomizer.EP_NAME, TestCustomizer(EXCLUDED_PARAMETER))
    registerApplicable(RunAnythingCommandCustomizer.EP_NAME, TestCustomizer(APPLICABLE_PARAMETER))

    val commandLine = GeneralCommandLine(APPLICABLE_COMMAND)

    val result = RunAnythingCommandCustomizer.customizeCommandLine(dataContext(), LightVirtualFile("work"), commandLine)

    assertThat(result.parametersList.parameters).contains(APPLICABLE_PARAMETER).doesNotContain(EXCLUDED_PARAMETER)
  }

  @Test
  fun dataContextSkipsCustomizerOfExcludedModule() {
    val customized = ArrayList<String>()
    registerExcluded(RunAnythingCommandCustomizer.EP_NAME, TestCustomizer(EXCLUDED_PARAMETER, customized))
    registerApplicable(RunAnythingCommandCustomizer.EP_NAME, TestCustomizer(APPLICABLE_PARAMETER, customized))

    RunAnythingCommandCustomizer.customizeContext(dataContext())

    assertThat(customized).contains(APPLICABLE_PARAMETER).doesNotContain(EXCLUDED_PARAMETER)
  }

  private fun dataContext(): DataContext = SimpleDataContext.getProjectContext(project)

  private fun installFilter(filter: TechnologyFilter) {
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(TechnologyFilter::class.java, filter, testDisposable)
  }

  private fun <T : Any, E : T> registerExcluded(pointName: ExtensionPointName<T>, extension: E): E {
    pointName.point.registerExtension(extension, excludedModule, testDisposable)
    return extension
  }

  private fun <T : Any, E : T> registerApplicable(pointName: ExtensionPointName<T>, extension: E): E {
    pointName.point.registerExtension(extension, applicableModule, testDisposable)
    return extension
  }
}

private const val EXCLUDED_COMMAND = "technology-test-excluded"
private const val APPLICABLE_COMMAND = "technology-test-applicable"
private const val EXCLUDED_HELP_TITLE = "Technology Test Excluded Help"
private const val APPLICABLE_HELP_TITLE = "Technology Test Applicable Help"
private const val EXCLUDED_HELP_GROUP_TITLE = "Technology Test Excluded Help Group"
private const val APPLICABLE_HELP_GROUP_TITLE = "Technology Test Applicable Help Group"
private const val EXCLUDED_COMPLETION_TITLE = "Technology Test Excluded Completion"
private const val APPLICABLE_COMPLETION_TITLE = "Technology Test Applicable Completion"
private const val EXCLUDED_PARAMETER = "--excluded"
private const val APPLICABLE_PARAMETER = "--applicable"

private fun excludedProvider(): TestProvider = TestProvider(EXCLUDED_COMMAND, EXCLUDED_HELP_TITLE, EXCLUDED_COMPLETION_TITLE)

private fun applicableProvider(): TestProvider = TestProvider(APPLICABLE_COMMAND, APPLICABLE_HELP_TITLE, APPLICABLE_COMPLETION_TITLE)

private fun helpGroup(title: String): RunAnythingHelpGroup<RunAnythingProvider<*>> = RunAnythingHelpGroup(title, emptyList())

/** Excludes the extensions of [excluded] from [project]. A `null` value means no restriction. */
private class ExcludingFilter(private val project: Project, private val excluded: PluginDescriptor?) : FakeTechnologyFilterBase() {
  override fun isRestricted(project: Project): Boolean = project === this.project && excluded != null

  override fun isApplicable(module: PluginDescriptor, project: Project): Boolean {
    return project !== this.project || module.pluginId != excluded?.pluginId
  }
}

private class TestProvider(
  private val command: String,
  private val helpTitle: String,
  private val completionTitle: String,
) : RunAnythingProviderBase<String>() {
  override fun getValues(dataContext: DataContext, pattern: String): Collection<String> = listOf(command)

  override fun getCommand(value: String): String = value

  override fun execute(dataContext: DataContext, value: String) {}

  override fun getHelpCommand(): String = command

  override fun getHelpGroupTitle(): String = helpTitle

  override fun getCompletionGroupTitle(): String = completionTitle
}

private class TestHandler(private val command: String) : RunAnythingCommandHandler() {
  override fun isMatched(project: Project, commandLine: String): Boolean = commandLine == command

  override fun getConsoleBuilder(project: Project): TextConsoleBuilder = throw UnsupportedOperationException()
}

/** Adds [parameter] to the command line, and records [parameter] in [customized] for each customized data context. */
private class TestCustomizer(
  private val parameter: String,
  private val customized: MutableList<String> = ArrayList(),
) : RunAnythingCommandCustomizer() {
  override fun customizeCommandLine(
    workDirectory: VirtualFile,
    dataContext: DataContext,
    commandLine: GeneralCommandLine,
  ): GeneralCommandLine {
    return commandLine.withParameters(parameter)
  }

  override fun customizeDataContext(dataContext: DataContext): DataContext {
    customized.add(parameter)
    return dataContext
  }
}
