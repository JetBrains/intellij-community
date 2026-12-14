// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleFindUsagesTestUtil")

package org.jetbrains.plugins.gradle.importing

import com.intellij.find.FindManager
import com.intellij.find.impl.FindManagerImpl
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.psi.PsiElement
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.usageView.UsageInfo
import com.intellij.util.CommonProcessors
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertNotNull

/**
 * Collects the usages of [element] and of its primary and secondary elements with the find usages handler of the element.
 */
@TestOnly
fun findUsages(element: PsiElement): Collection<UsageInfo> {
  return ProgressManager.getInstance().run(object : Task.WithResult<Collection<UsageInfo>, Exception>(null, "", false) {
    override fun compute(indicator: ProgressIndicator): Collection<UsageInfo> {
      return runInEdtAndGet {
        val findUsagesManager = (FindManager.getInstance(element.project) as FindManagerImpl).findUsagesManager
        val handler = findUsagesManager.getFindUsagesHandler(element, false)
        assertNotNull(handler)
        val options = handler!!.findUsagesOptions
        val processor = CommonProcessors.CollectProcessor<UsageInfo>()
        for (e in handler.primaryElements) {
          handler.processElementUsages(e, processor, options)
        }
        for (e in handler.secondaryElements) {
          handler.processElementUsages(e, processor, options)
        }
        processor.results
      }
    }
  })
}
