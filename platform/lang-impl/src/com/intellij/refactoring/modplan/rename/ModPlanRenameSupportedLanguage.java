// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.rename;

import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.extensions.RequiredElement;
import com.intellij.util.xmlb.annotations.Attribute;
import org.jetbrains.annotations.ApiStatus;

/**
 * States that the ModPlan rename supports a language, see {@link ModPlanRenameLanguages}.
 * <p>
 * <b>This is temporary.</b> It exists while the conversion runs language by language. Remove this extension point when every language
 * has its providers.
 */
@ApiStatus.Internal
public final class ModPlanRenameSupportedLanguage {
  public static final ExtensionPointName<ModPlanRenameSupportedLanguage> EP_NAME =
    ExtensionPointName.create("com.intellij.refactoring.modPlanRenameSupportedLanguage");

  /** The id of the language, as {@link com.intellij.lang.Language#getID} reports it. A dialect of the language is supported too. */
  @Attribute("language")
  @RequiredElement
  public String language;
}
