package com.intellij.configurationScript

import com.intellij.execution.application.JvmMainMethodRunConfigurationOptions
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class JavaConfigurationFileTest {
  @Test
   fun `one java`() {
     val result = collectRunConfigurations("""
     runConfigurations:
       java:
         isAlternativeJrePathEnabled: true
     """)
     val options = JvmMainMethodRunConfigurationOptions()
     options.isAlternativeJrePathEnabled = true
     assertThat(result).containsExactly(options)
   }

   @Test
   fun `one java as list`() {
     val result = collectRunConfigurations("""
     runConfigurations:
       java:
         - isAlternativeJrePathEnabled: true
     """)
     val options = JvmMainMethodRunConfigurationOptions()
     options.isAlternativeJrePathEnabled = true
     assertThat(result).containsExactly(options)
   }

   @Test
   fun `one v as list - template`() {
     val result = collectRunConfigurations("""
     runConfigurations:
       templates:
         java:
           - isAlternativeJrePathEnabled: true
     """, isTemplatesOnly = true)
     val options = JvmMainMethodRunConfigurationOptions()
     options.isAlternativeJrePathEnabled = true
     assertThat(result).containsExactly(options)
   }
}