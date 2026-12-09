// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.mcp.imports;

import com.intellij.codeInsight.daemon.impl.quickfix.JavaMissingImports;
import com.intellij.mcpserver.imports.McpImportCandidate;
import com.intellij.mcpserver.imports.McpImportChange;
import com.intellij.mcpserver.imports.McpMissingImport;
import com.intellij.mcpserver.imports.McpMissingImportProvider;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.roots.OrderEntry;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.util.PsiUtilCore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Adds a missing Java import.
 */
public final class JavaMissingImportProvider implements McpMissingImportProvider {
  @Override
  public @Nullable McpImportChange addMissingImports(@NotNull PsiFile file, boolean takeBestCandidate, boolean optimize) {
    if (!(file instanceof PsiJavaFile javaFile)) return null;
    JavaMissingImports.Result result = JavaMissingImports.addMissingImports(javaFile, takeBestCandidate, optimize);
    List<McpMissingImport> missingImports = new ArrayList<>();
    for (JavaMissingImports.FoundName found : result.foundNames()) {
      List<@NotNull McpImportCandidate> candidates = new ArrayList<>();
      for (PsiMember target : found.targets()) {
        McpImportCandidate candidate = target instanceof PsiClass psiClass ? createClassCandidate(psiClass) : createStaticCandidate(target);
        if (candidate == null) continue;
        candidates.add(candidate);
      }
      missingImports.add(new McpMissingImport(found.name(), found.offset(), candidates));
    }
    return new McpImportChange(missingImports, result.command(), result.remainingNames());
  }

  private static @Nullable McpImportCandidate createClassCandidate(@NotNull PsiClass psiClass) {
    String qualifiedName = psiClass.getQualifiedName();
    if (qualifiedName == null) return null;
    return new McpImportCandidate(qualifiedName, findSource(psiClass), psiClass.isDeprecated(), false);
  }

  private static @Nullable McpImportCandidate createStaticCandidate(@NotNull PsiMember member) {
    PsiClass aClass = member.getContainingClass();
    if (aClass == null) return null;
    String className = aClass.getQualifiedName();
    boolean deprecated = member instanceof PsiMethod method ? method.isDeprecated()
                                                            : member instanceof PsiField field && field.isDeprecated();
    return new McpImportCandidate(className + "." + member.getName(), findSource(member), deprecated, true);
  }

  /** Returns the module or the library that holds {@code member}, or null when neither is known. */
  private static @Nullable String findSource(@NotNull PsiMember member) {
    Module module = ModuleUtilCore.findModuleForPsiElement(member);
    if (module != null) return module.getName();

    VirtualFile virtualFile = PsiUtilCore.getVirtualFile(member);
    if (virtualFile == null) return null;
    List<OrderEntry> orderEntries = ProjectFileIndex.getInstance(member.getProject()).getOrderEntriesForFile(virtualFile);
    return orderEntries.isEmpty() ? null : orderEntries.getFirst().getPresentableName();
  }
}
