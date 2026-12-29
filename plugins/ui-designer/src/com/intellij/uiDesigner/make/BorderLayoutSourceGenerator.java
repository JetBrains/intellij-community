// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.uiDesigner.make;

import com.intellij.openapi.util.text.StringUtil;
import com.intellij.uiDesigner.UIDesignerBundle;
import com.intellij.uiDesigner.compiler.CodeGenerationException;
import com.intellij.uiDesigner.lw.LwComponent;
import com.intellij.uiDesigner.lw.LwContainer;
import org.jetbrains.annotations.NonNls;

import java.awt.BorderLayout;
import java.util.Set;


public class BorderLayoutSourceGenerator extends LayoutSourceGenerator {
  private static final @NonNls Set<String> CONSTRAINT_CONSTANTS = Set.of("NORTH", "SOUTH", "EAST", "WEST", "CENTER");

  @Override public void generateContainerLayout(final LwContainer component, final FormSourceCodeGenerator generator, final String variable) {
    generateLayoutWithGaps(component, generator, variable, BorderLayout.class);
  }

  @Override
  public void generateComponentLayout(final LwComponent component,
                                      final @NonNls FormSourceCodeGenerator generator,
                                      final String variable,
                                      final String parentVariable) throws CodeGenerationException {
    final String constraint = (String)component.getCustomLayoutConstraints();
    final String constantName = StringUtil.toUpperCase(constraint);
    if (!CONSTRAINT_CONSTANTS.contains(constantName)) {
      throw new CodeGenerationException(component.getId(), UIDesignerBundle.message("error.invalid.border.constraint", constraint));
    }

    generator.startMethodCall(parentVariable, "add");
    generator.pushVar(variable);
    generator.checkParameter();
    generator.append("BorderLayout." + constantName);
    generator.endMethod();
  }
}
