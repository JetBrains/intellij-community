// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.psi.PsiDirectory
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.testFixture

fun sharedSourceRootFixture(vararg moduleFixtures: TestFixture<Module>): TestFixture<PsiDirectory> = testFixture("shared-source-root-fixture") {
  require(moduleFixtures.isNotEmpty())

  for (fixture in moduleFixtures) {
    fixture.init()
  }

  val firstFixture = moduleFixtures.first()
  val sharedSourceRoot = firstFixture.sourceRootFixture()
  val root = sharedSourceRoot.init().virtualFile

  // make sharedSourceRoot also the root of module 2
  edtWriteAction {
    for (fixture in moduleFixtures) {
      if (fixture === firstFixture) continue

      val module = fixture.get()
      val modifiableModel = module.rootManager.modifiableModel
      val contentRoot = modifiableModel.addContentEntry(root)
      contentRoot.addSourceFolder(root, false)
      modifiableModel.commit()
    }
  }

  initialized(sharedSourceRoot.init()) {
    edtWriteAction {
      for (fixture in moduleFixtures) {
        if (fixture === firstFixture) continue

        val module = fixture.get()
        if (!module.isDisposed) {
          ModuleRootModificationUtil.updateModel(module) { model ->
            val contentRoot = model.contentEntries.firstOrNull { it.file == root }
            if (contentRoot != null) {
              model.removeContentEntry(contentRoot)
            }
          }
        }
      }
    }
  }
}
