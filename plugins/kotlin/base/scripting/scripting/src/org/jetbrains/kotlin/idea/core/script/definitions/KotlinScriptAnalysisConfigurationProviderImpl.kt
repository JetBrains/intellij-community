// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.definitions

import org.jetbrains.kotlin.analysis.api.platform.scripting.KaScriptAnalysisConfigurationFactory
import org.jetbrains.kotlin.analysis.api.platform.scripting.KotlinScriptAnalysisConfiguration
import org.jetbrains.kotlin.analysis.api.platform.scripting.KotlinScriptAnalysisConfigurationProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaScriptModule
import org.jetbrains.kotlin.cli.create
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.scriptingHostConfiguration
import org.jetbrains.kotlin.idea.core.script.configurations.ScriptConfigurationsProviderImpl
import org.jetbrains.kotlin.scripting.compiler.plugin.definitions.ScriptCompilationConfigurationProvider
import org.jetbrains.kotlin.scripting.compiler.plugin.definitions.ScriptCompilationConfigurationProviderOverDefinitionProvider
import org.jetbrains.kotlin.scripting.compiler.plugin.definitions.ScriptRefinedCompilationConfigurationCache
import org.jetbrains.kotlin.scripting.compiler.plugin.definitions.scriptCompilationConfigurationProvider
import org.jetbrains.kotlin.scripting.compiler.plugin.definitions.scriptRefinedCompilationConfigurationsCache
import org.jetbrains.kotlin.scripting.resolve.KtFileScriptSource
import kotlin.script.experimental.api.ResultWithDiagnostics
import kotlin.script.experimental.api.ScriptCompilationConfiguration
import kotlin.script.experimental.api.SourceCode
import kotlin.script.experimental.api.asSuccess
import kotlin.script.experimental.api.valueOrNull
import kotlin.script.experimental.host.with
import kotlin.script.experimental.host.withDefaultsFrom
import kotlin.script.experimental.jvm.defaultJvmScriptingHostConfiguration

class KotlinScriptAnalysisConfigurationProviderImpl : KotlinScriptAnalysisConfigurationProvider {
    override fun getConfiguration(module: KaScriptModule): KotlinScriptAnalysisConfiguration? {
        val project = module.project
        val definitionProvider = ScriptDefinitionProviderImpl.getInstance(project)
        val definition = definitionProvider.findDefinition(KtFileScriptSource(module.file)) ?: definitionProvider.getDefaultDefinition()
        val compilationConfigurationProvider = ScriptCompilationConfigurationProviderOverDefinitionProvider(definitionProvider)

        val hostConfiguration = definition.hostConfiguration.withDefaultsFrom(defaultJvmScriptingHostConfiguration).with {
            scriptCompilationConfigurationProvider(compilationConfigurationProvider)
            scriptRefinedCompilationConfigurationsCache(
                RefinedConfigurationsOverConfigurationsProvider(
                    ScriptConfigurationsProviderImpl.getInstance(project),
                    compilationConfigurationProvider,
                )
            )
        }
        val compilerConfiguration = CompilerConfiguration.create().apply { scriptingHostConfiguration = hostConfiguration }
        return KaScriptAnalysisConfigurationFactory.getInstance()?.create(compilerConfiguration)
    }
}

private class RefinedConfigurationsOverConfigurationsProvider(
    private val configurationsProvider: ScriptConfigurationsProviderImpl,
    private val compilationConfigurationProvider: ScriptCompilationConfigurationProvider,
) : ScriptRefinedCompilationConfigurationCache {

    override fun getRefinedCompilationConfiguration(sourceCode: SourceCode): ResultWithDiagnostics<ScriptCompilationConfiguration>? {
        val providedConfiguration = compilationConfigurationProvider.findBaseCompilationConfiguration(sourceCode)?.valueOrNull()
        return when (val result = configurationsProvider.getScriptCompilationConfiguration(sourceCode, providedConfiguration)) {
            null -> null
            // a successful result without a configuration means that the configuration is not available (yet)
            is ResultWithDiagnostics.Success -> result.value.configuration?.asSuccess(result.reports)
            is ResultWithDiagnostics.Failure -> result
        }
    }

    override fun storeRefinedCompilationConfiguration(
        sourceCode: SourceCode,
        configuration: ResultWithDiagnostics<ScriptCompilationConfiguration>,
    ): ResultWithDiagnostics<ScriptCompilationConfiguration>? = null

    override fun clearRefinedCompilationConfiguration(sourceCode: SourceCode): ResultWithDiagnostics<ScriptCompilationConfiguration>? = null
}
