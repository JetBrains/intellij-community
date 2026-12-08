plugins {
    jewel
    `jewel-check-public-api`
    `java-test-fixtures`
    alias(libs.plugins.composeDesktop)
    alias(libs.plugins.compose.compiler)
}

dependencies {
    api(projects.ui)
    api(libs.commonmark.core)
    api(libs.jsoup)

    testFixturesImplementation(projects.foundation)

    testImplementation(testFixtures(project))
    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(projects.ui)
    testImplementation(projects.markdown.testing)
    testImplementation(compose.desktop.currentOs)
}

publicApiValidation { excludedClassRegexes = setOf("org.jetbrains.jewel.markdown.MarkdownBlock.*") }

tasks.test { useJUnitPlatform() }
