// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl.analysis;

import com.intellij.codeInspection.LocalQuickFix;
import com.intellij.codeInspection.LocalQuickFixProvider;
import com.intellij.codeInspection.ProblemHighlightType;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.codeInspection.XmlSuppressableInspectionTool;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiReference;
import com.intellij.psi.XmlElementVisitor;
import com.intellij.psi.xml.XmlAttribute;
import com.intellij.psi.xml.XmlAttributeValue;
import com.intellij.psi.xml.XmlDoctype;
import com.intellij.psi.xml.XmlElement;
import com.intellij.psi.xml.XmlProcessingInstruction;
import com.intellij.psi.xml.XmlTag;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.xml.util.HtmlUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

public abstract class XmlReferenceInspectionBase extends XmlSuppressableInspectionTool {
  @Override
  public @NotNull PsiElementVisitor buildVisitor(final @NotNull ProblemsHolder holder, final boolean isOnTheFly) {
    return new XmlElementVisitor() {
      @Override
      public void visitXmlAttributeValue(@NotNull XmlAttributeValue value) {
        checkRefs(value, holder, 0);
      }

      @Override
      public void visitXmlAttribute(@NotNull XmlAttribute attribute) {
        int startIndex = !attribute.getNamespacePrefix().isEmpty() ? 2 : 1;
        checkRefs(attribute, holder, startIndex);
      }

      @Override
      public void visitXmlDoctype(@NotNull XmlDoctype xmlDoctype) {
        checkRefs(xmlDoctype, holder, 0);
      }

      @Override
      public void visitXmlTag(@NotNull XmlTag tag) {
        checkRefs(tag, holder, 0);
      }

      @Override
      public void visitXmlProcessingInstruction(@NotNull XmlProcessingInstruction processingInstruction) {
        checkRefs(processingInstruction, holder, 0);
      }
    };
  }

  private void checkRefs(@NotNull XmlElement element, @NotNull ProblemsHolder holder, int startIndex) {
    var references = withIndexFallback(element::getReferences, PsiReference.EMPTY_ARRAY);
    if (references.length <= startIndex) {
      return;
    }

    if (XmlHighlightVisitor.isInjectedWithoutValidation(element)) {
      return;
    }
    boolean isHtml = HtmlUtil.isHtmlTagContainingFile(element);
    if (!checkHtml(element, isHtml)) {
      return;
    }

    var highlightType = isHtml ? ProblemHighlightType.GENERIC_ERROR_OR_WARNING : ProblemHighlightType.LIKE_UNKNOWN_SYMBOL;
    Collection<PsiReference> unresolved = getUnresolvedReferencesToAnnotate(Arrays.copyOfRange(references, startIndex, references.length));
    for (PsiReference reference : unresolved) {
      withIndexFallback(() -> {
        holder.registerProblemForReference(reference, highlightType,
                                           ProblemsHolder.unresolvedReferenceMessage(reference), getAvailableQuickFixes(reference));
        return null;
      }, null);
    }
  }

  private static @NotNull LocalQuickFix @Nullable [] getAvailableQuickFixes(@NotNull PsiReference reference) {
    return reference instanceof LocalQuickFixProvider provider ? withIndexFallback(provider::getQuickFixes, null) : null;
  }

  protected boolean checkHtml(@NotNull XmlElement element, boolean isHtml) {
    if (isHtml ^ isForHtml()) {
      return false;
    }
    if (!isHtml && XmlHighlightVisitor.skipValidation(element)) {
      return false;
    }
    return true;
  }

  private @NotNull @Unmodifiable Collection<PsiReference> getUnresolvedReferencesToAnnotate(PsiReference[] references) {
    Map<TextRange, PsiReference> unresolvedReferences = new HashMap<>();
    for (PsiReference reference : references) {
      if (!needToCheckRef(reference)) {
        continue;
      }

      boolean checkRanges = checkRanges();
      var rangeInElement = withIndexFallback(() -> {
        if (checkRanges) {
          var elementRange = reference.getElement().getTextRange();
          if (elementRange == null || elementRange.isEmpty()) {
            return null;
          }
        }
        else if (!XmlHighlightVisitor.hasBadResolve(reference, false)) {
          return null;
        }
        return reference.getRangeInElement();
      }, null);
      if (rangeInElement == null) {
        continue;
      }

      if (!checkRanges) {
        unresolvedReferences.put(rangeInElement, reference);
        continue;
      }

      if (unresolvedReferences.containsKey(rangeInElement) && unresolvedReferences.get(rangeInElement) == null) {
        continue;
      }

      if (!withIndexFallback(() -> XmlHighlightVisitor.hasBadResolve(reference, true), false)) {
        // Suppress the highlight if a reference resolves or the indexes are unavailable.
        unresolvedReferences.put(rangeInElement, null);
      }
      else if (!reference.isSoft()) {
        unresolvedReferences.putIfAbsent(rangeInElement, reference);
      }
    }

    return ContainerUtil.skipNulls(unresolvedReferences.values());
  }

  private static <T> T withIndexFallback(Supplier<T> action, T fallback) {
    try {
      return action.get();
    }
    catch (IndexNotReadyException ignored) {
      return fallback;
    }
  }

  protected boolean checkRanges() {
    return true;
  }

  protected abstract boolean needToCheckRef(PsiReference reference);

  protected boolean isForHtml() {
    return false;
  }
}
