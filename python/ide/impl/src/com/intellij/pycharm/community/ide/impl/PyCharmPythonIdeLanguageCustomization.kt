// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.pycharm.community.ide.impl

import com.intellij.lang.IdeLanguageCustomization
import com.intellij.lang.Language
import com.intellij.util.containers.ContainerUtil

internal class PyCharmPythonIdeLanguageCustomization : IdeLanguageCustomization() {
  override fun getPrimaryIdeLanguages(): List<Language> = ContainerUtil.createMaybeSingletonList(Language.findLanguageByID("Python"))
}
