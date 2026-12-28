package com.intellij.driver.sdk

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote

/** The application-level properties. For example, `RunOnceUtil.runOnceForApp` keeps its markers there. */
fun Driver.getApplicationProperties(): PropertiesComponent = utility(PropertiesComponent::class).getInstance()

@Remote("com.intellij.ide.util.PropertiesComponent")
interface PropertiesComponent {
  fun getInstance(): PropertiesComponent
  fun getBoolean(name: String): Boolean
  fun getValue(name: String): String?
}
