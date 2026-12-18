// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.psi.impl.statements.typedef;

import com.intellij.lang.ASTNode;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.psi.PsiElement;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.groovy.lang.lexer.GroovyTokenTypes;
import org.jetbrains.plugins.groovy.lang.parser.GroovyEmptyStubElementTypes;
import org.jetbrains.plugins.groovy.lang.parser.GroovyStubElementTypes;
import org.jetbrains.plugins.groovy.lang.psi.GroovyElementVisitor;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.params.GrParameter;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.params.GrParameterList;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrRecordDefinition;
import org.jetbrains.plugins.groovy.lang.psi.impl.PsiImplUtil;
import org.jetbrains.plugins.groovy.lang.psi.stubs.GrTypeDefinitionStub;

public class GrRecordDefinitionImpl extends GrTypeDefinitionImpl implements GrRecordDefinition {

  public GrRecordDefinitionImpl(@NotNull ASTNode node) {
    super(node);
  }

  public GrRecordDefinitionImpl(GrTypeDefinitionStub stub) {
    super(stub, GroovyStubElementTypes.CLASS_TYPE_DEFINITION);
  }

  @Override
  public String toString() {
    return "Class definition";
  }

  @Override
  public void accept(@NotNull GroovyElementVisitor visitor) {
    visitor.visitRecordDefinition(this);
  }

  @Override
  public GrParameter @NotNull [] getParameters() {
    return this.getParameterList().getParameters();
  }

  @Override
  public @NotNull GrParameterList getParameterList() {
    return getRequiredStubOrPsiChild(GroovyEmptyStubElementTypes.PARAMETER_LIST);
  }

  @Override
  public boolean isVarArgs() {
    return PsiImplUtil.isVarArgs(getParameters());
  }

  @Override
  public @NotNull PsiElement getNameIdentifierGroovy() {
    return getNameIdentifierAfter(GroovyTokenTypes.kRECORD);
  }
}
