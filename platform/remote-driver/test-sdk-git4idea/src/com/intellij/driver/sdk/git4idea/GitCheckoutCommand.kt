package com.intellij.driver.sdk.git4idea

import com.intellij.driver.client.Remote
import com.intellij.driver.model.RdTarget

@Remote(value = "com.intellij.vcs.git.performanceTesting.GitCheckoutCommand", plugin = "Git4Idea/intellij.vcs.git.performanceTesting", rdTarget = RdTarget.BACKEND)
interface GitCheckoutCommand {
  fun checkout(branchName: String, newBranchName: String = branchName, alwaysSmartCheckout: Boolean = false): Boolean
}