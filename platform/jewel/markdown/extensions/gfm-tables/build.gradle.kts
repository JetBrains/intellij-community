import org.jetbrains.kotlin.compose.compiler.gradle.ComposeFeatureFlag

plugins {
    jewel
    `jewel-check-public-api`
    alias(libs.plugins.composeDesktop)
    alias(libs.plugins.compose.compiler)
}

dependencies {
    implementation(projects.markdown.core)
    implementation(libs.commonmark.ext.gfm.tables)

    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(projects.markdown.testing)
    testImplementation(compose.desktop.currentOs)
}

publicApiValidation { excludedClassRegexes = setOf("org.jetbrains.jewel.markdown.extensions.github.tables.*") }

composeCompiler { featureFlags.add(ComposeFeatureFlag.OptimizeNonSkippingGroups) }

tasks.test { useJUnitPlatform() }
