// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.execution

import com.intellij.openapi.util.UserDataHolder
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.jetbrains.plugins.gradle.settings.GradleExecutionSettings
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
class GradleRunConfigurationTest {

  private val project by projectFixture()

  @Test
  fun `test Once writes no repeat element`() {
    val configuration = createConfiguration()
    configuration.repeatCount = 5

    val element = writeConfiguration(configuration)

    assertThat(element.children.map { it.name })
      .describedAs("the elements of a configuration with the repeat mode Once")
      .doesNotContain(REPEAT_MODE_NAME, REPEAT_COUNT_NAME)
  }

  @Test
  fun `test the repeat mode and the repeat count survive a write and a read`() {
    val configuration = createConfiguration()
    configuration.repeatMode = GradleTestRepeatMode.N_TIMES
    configuration.repeatCount = 5

    val element = writeConfiguration(configuration)

    assertThat(element.getChildText(REPEAT_MODE_NAME)).isEqualTo("N_TIMES")
    assertThat(element.getChildText(REPEAT_COUNT_NAME)).isEqualTo("5")
    val readConfiguration = readConfiguration(element)
    assertThat(readConfiguration.repeatMode).isEqualTo(GradleTestRepeatMode.N_TIMES)
    assertThat(readConfiguration.repeatCount).isEqualTo(5)
  }

  @Test
  fun `test a configuration without the repeat elements reads as Once`() {
    val element = writeConfiguration(createConfiguration())
    val configuration = createConfiguration()
    configuration.repeatMode = GradleTestRepeatMode.N_TIMES
    configuration.repeatCount = 5

    configuration.readExternal(element)

    assertThat(configuration.repeatMode).isEqualTo(GradleTestRepeatMode.ONCE)
    assertThat(configuration.repeatCount).isEqualTo(1)
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "five", "0", "-5"])
  fun `test an invalid repeat count reads as 1`(repeatCount: String) {
    val configuration = createConfiguration()
    configuration.repeatMode = GradleTestRepeatMode.N_TIMES
    configuration.repeatCount = 5
    val element = writeConfiguration(configuration)
    element.getChild(REPEAT_COUNT_NAME).text = repeatCount

    assertThat(readConfiguration(element).repeatCount).isEqualTo(1)
  }

  @Test
  fun `test an unknown repeat mode reads as Once`() {
    val configuration = createConfiguration()
    configuration.repeatMode = GradleTestRepeatMode.N_TIMES
    val element = writeConfiguration(configuration)
    element.getChild(REPEAT_MODE_NAME).text = "UNKNOWN_MODE"

    assertThat(readConfiguration(element).repeatMode).isEqualTo(GradleTestRepeatMode.ONCE)
  }

  @Test
  fun `test a clone keeps the repeat mode and the repeat count`() {
    val configuration = createConfiguration()
    configuration.repeatMode = GradleTestRepeatMode.N_TIMES
    configuration.repeatCount = 5

    val clone = configuration.clone() as GradleRunConfiguration

    assertThat(clone.repeatMode).isEqualTo(GradleTestRepeatMode.N_TIMES)
    assertThat(clone.repeatCount).isEqualTo(5)
  }

  @Test
  fun `test the setters put the repeat mode and the repeat count into the user data`() {
    val configuration = createConfiguration()

    configuration.repeatMode = GradleTestRepeatMode.UNTIL_FAILURE
    configuration.repeatCount = 7

    // GradleRunConfiguration inherits a raw LocatableConfigurationBase, so Kotlin erases the generic getUserData.
    val userData: UserDataHolder = configuration
    assertThat(userData.getUserData(GradleExecutionSettings.TEST_REPEAT_MODE_KEY)).isEqualTo(GradleTestRepeatMode.UNTIL_FAILURE)
    assertThat(userData.getUserData(GradleExecutionSettings.TEST_REPEAT_COUNT_KEY)).isEqualTo(7)
  }

  private fun createConfiguration(): GradleRunConfiguration {
    return GradleExternalTaskConfigurationType.getInstance().factory.createTemplateConfiguration(project) as GradleRunConfiguration
  }

  private fun writeConfiguration(configuration: GradleRunConfiguration): Element {
    val element = Element("configuration")
    configuration.writeExternal(element)
    return element
  }

  private fun readConfiguration(element: Element): GradleRunConfiguration {
    val configuration = createConfiguration()
    configuration.readExternal(element)
    return configuration
  }

  companion object {
    private const val REPEAT_MODE_NAME = "RepeatMode"
    private const val REPEAT_COUNT_NAME = "RepeatCount"
  }
}
