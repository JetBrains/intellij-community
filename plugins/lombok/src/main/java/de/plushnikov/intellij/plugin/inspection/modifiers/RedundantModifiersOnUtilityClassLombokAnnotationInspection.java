// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.inspection.modifiers;

import com.intellij.lombok.shared.LombokBundle;
import de.plushnikov.intellij.plugin.LombokClassNames;

import static com.intellij.psi.PsiModifier.FINAL;
import static com.intellij.psi.PsiModifier.STATIC;
import static de.plushnikov.intellij.plugin.inspection.modifiers.RedundantModifiersInfoType.CLASS;
import static de.plushnikov.intellij.plugin.inspection.modifiers.RedundantModifiersInfoType.FIELD;
import static de.plushnikov.intellij.plugin.inspection.modifiers.RedundantModifiersInfoType.INNER_CLASS;
import static de.plushnikov.intellij.plugin.inspection.modifiers.RedundantModifiersInfoType.METHOD;

public final class RedundantModifiersOnUtilityClassLombokAnnotationInspection extends LombokRedundantModifierInspection {

  public RedundantModifiersOnUtilityClassLombokAnnotationInspection() {
    super(
      LombokClassNames.UTILITY_CLASS,
      new RedundantModifiersInfo(CLASS, null, LombokBundle.message("inspection.message.utility.class.already.marks.class.final"), FINAL),
      new RedundantModifiersInfo(FIELD, null, LombokBundle.message("inspection.message.utility.class.already.marks.fields.static"), STATIC),
      new RedundantModifiersInfo(METHOD, null, LombokBundle.message("inspection.message.utility.class.already.marks.methods.static"), STATIC),
      new RedundantModifiersInfo(INNER_CLASS, null,
                                 LombokBundle.message("inspection.message.utility.class.already.marks.inner.classes.static"), STATIC)
    );
  }
}
