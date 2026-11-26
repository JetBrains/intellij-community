// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.intentions;

import com.google.common.collect.Sets;
import com.intellij.codeInspection.util.IntentionName;
import com.intellij.lang.ASTNode;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.search.PsiElementProcessor;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyImportStatement;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyStarImportElement;
import com.jetbrains.python.psi.PyStatement;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import com.jetbrains.python.psi.types.PyModuleType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.jetbrains.python.psi.PyUtil.sure;

/**
 * Transforms:<ul>
 * <li>{@code from module_name import names} into {@code import module_name};</li>
 * <li>{@code from ...module_name import names} into {@code from ... import module_name};</li>
 * <li>{@code from ...moduleA.moduleB import names} into {@code from ...moduleA import moduleB}.</li>
 * Qualifies any names imported from that module by module name.
 * <br><small>
 * </small>
 */
@ApiStatus.Internal
public final class ImportFromToImportIntention implements ModCommandAction {
  /**
   * This class exists to extract bunches of info we can't store in our stateless instance.
   * Instead, we store it per thread.
   */
  private static class InfoHolder {
    PyFromImportStatement myFromImportStatement = null;
    PyReferenceExpression myModuleReference = null;
    String myModuleName = null;
    int myRelativeLevel = 0;

    public @NotNull @IntentionName String getText() {
      String name = myModuleName != null ? myModuleName : "...";
      if (myRelativeLevel > 0) {
        String[] relative_names = getRelativeNames(false, this);
        return PyPsiBundle.message("INTN.convert.to.from.import", relative_names[0], relative_names[1]);
      }
      else {
        return PyPsiBundle.message("INTN.convert.to.plain.import", name);
      }
    }

    public static InfoHolder collect(final PsiElement position) {
      InfoHolder ret = new InfoHolder();
      ret.myModuleReference = null;
      ret.myFromImportStatement = PsiTreeUtil.getParentOfType(position, PyFromImportStatement.class);
      PyPsiUtils.assertValid(ret.myFromImportStatement);
      if (ret.myFromImportStatement != null && !ret.myFromImportStatement.isFromFuture()) {
        ret.myRelativeLevel = ret.myFromImportStatement.getRelativeLevel();
        ret.myModuleReference = ret.myFromImportStatement.getImportSource();
      }
      if (ret.myModuleReference != null) {
        ret.myModuleName = PyPsiUtils.toPath(ret.myModuleReference);
      }
      return ret;
    }
  }

  // given module "...foo.bar". returns "...foo" and "bar"; if not strict, undefined names become "?".
  private static String @Nullable [] getRelativeNames(boolean strict, InfoHolder info) {
    String remaining_name = "?";
    String separated_name = "?";
    boolean failure = true;
    if (info.myModuleReference != null) {
      PyExpression remaining_module = info.myModuleReference.getQualifier();
      if (remaining_module instanceof PyQualifiedExpression) {
        remaining_name = PyPsiUtils.toPath((PyQualifiedExpression)remaining_module);
      }
      else {
        remaining_name = ""; // unqualified name: "...module"
      }
      separated_name = info.myModuleReference.getReferencedName();
      failure = false;
      if (separated_name == null) {
        separated_name = "?";
        failure = true;
      }
    }
    if (strict && failure) {
      return null;
    }
    else {
      return new String[]{getDots(info.myRelativeLevel) + remaining_name, separated_name};
    }
  }

  private static String getDots(int level) {
    String dots = "";
    for (int i = 0; i < level; i += 1) dots += "."; // this generally runs 1-2 times, so it's cheaper than allocating a StringBuilder
    return dots;
  }

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("INTN.NAME.convert.import.qualify");
  }

  @Override
  public @Nullable Presentation getPresentation(@NotNull ActionContext context) {
    final PsiFile psiFile = context.file();
    if (!(psiFile instanceof PyFile)) {
      return null;
    }

    final PsiElement position = psiFile.findElementAt(context.offset());
    InfoHolder info = InfoHolder.collect(position);
    info.myModuleReference = null;
    info.myFromImportStatement = PsiTreeUtil.getParentOfType(position, PyFromImportStatement.class);
    PyPsiUtils.assertValid(info.myFromImportStatement);
    if (info.myFromImportStatement != null && !info.myFromImportStatement.isFromFuture()) {
      info.myRelativeLevel = info.myFromImportStatement.getRelativeLevel();
      info.myModuleReference = info.myFromImportStatement.getImportSource();
      if (info.myRelativeLevel > 0) {
        // make sure we aren't importing a module from the relative path
        for (PyImportElement import_element : info.myFromImportStatement.getImportElements()) {
          PyReferenceExpression ref = import_element.getImportReferenceExpression();
          PyPsiUtils.assertValid(ref);
          if (ref != null) {
            PsiElement target = ref.getReference().resolve();
            final TypeEvalContext typeEvalContext = TypeEvalContext.codeAnalysis(psiFile.getProject(), psiFile);
            if (target instanceof PyTypedElement && typeEvalContext.getType((PyTypedElement)target) instanceof PyModuleType) {
              return null;
            }
          }
        }
      }
    }
    if (info.myModuleReference != null) {
      info.myModuleName = PyPsiUtils.toPath(info.myModuleReference);
    }
    if (info.myModuleReference != null && info.myFromImportStatement != null) {
      return Presentation.of(info.getText());
    }
    return null;
  }

  /**
   * Adds myModuleName as a qualifier to target.
   *
   * @param target_node what to qualify
   */
  private static void qualifyTarget(ASTNode target_node, Project project, String qualifier) {
    final PyElementGenerator generator = PyElementGenerator.getInstance(project);
    target_node.addChild(generator.createDot(), target_node.getFirstChildNode());
    target_node.addChild(
      sure(generator.createFromText(LanguageLevel.getDefault(), PyReferenceExpression.class, qualifier, new int[]{0, 0}).getNode()),
      target_node.getFirstChildNode());
  }

  @Override
  public @NotNull ModCommand perform(@NotNull ActionContext context) {
    final PsiFile file = context.file();
    final InfoHolder info = InfoHolder.collect(file.findElementAt(context.offset()));
    try {
      String qualifier; // we don't always qualify with module name
      sure(info.myModuleReference);
      sure(info.myModuleName);
      String[] relative_names = null; // [0] is remaining import path, [1] is imported module name
      if (info.myRelativeLevel > 0) {
        relative_names = getRelativeNames(true, info);
        if (relative_names == null) throw new IncorrectOperationException("failed to get relative names");
        qualifier = relative_names[1];
      }
      else {
        qualifier = info.myModuleName;
      }
      // find all unqualified references that lead to one of our import elements
      final PyImportElement[] ielts = info.myFromImportStatement.getImportElements();
      final PyStarImportElement star_ielt = info.myFromImportStatement.getStarImportElement();
      final Map<PsiReference, PyImportElement> references = new LinkedHashMap<>();
      final List<PsiReference> star_references = new ArrayList<>();
      PsiTreeUtil.processElements(file, new PsiElementProcessor<>() {
        @Override
        public boolean execute(@NotNull PsiElement element) {
          PyPsiUtils.assertValid(element);
          if (element instanceof PyReferenceExpression ref && PsiTreeUtil.getParentOfType(element, PyImportElement.class) == null) {
            if (!ref.isQualified()) {
              ResolveResult[] resolved = ref.getReference().multiResolve(false);
              for (ResolveResult rr : resolved) {
                if (rr.isValidResult()) {
                  if (rr.getElement() == star_ielt) star_references.add(ref.getReference());
                  for (PyImportElement ielt : ielts) {
                    if (rr.getElement() == ielt) references.put(ref.getReference(), ielt);
                  }
                }
              }
            }
          }
          return true;
        }
      });

      // check that at every replacement site our topmost qualifier name is visible
      PyQualifiedExpression top_qualifier;
      PyExpression feeler = info.myModuleReference;
      do {
        sure(feeler instanceof PyQualifiedExpression); // if for some crazy reason module name refers to numbers, etc, no point to continue.
        top_qualifier = (PyQualifiedExpression)feeler;
        feeler = top_qualifier.getQualifier();
      }
      while (feeler != null);
      String top_name = top_qualifier.getName();
      Collection<PsiReference> possible_targets = references.keySet();
      if (!star_references.isEmpty()) {
        possible_targets = new ArrayList<>(references.size() + star_references.size());
        possible_targets.addAll(references.keySet());
        possible_targets.addAll(star_references);
      }
      final Set<PsiElement> ignored = Sets.newHashSet(Arrays.asList(info.myFromImportStatement.getImportElements()));
      if (top_name != null) {
        final List<Pair<PsiElement, PsiElement>> conflicts = DeclarationConflictChecker.findDefinitions(top_name, possible_targets, ignored);
        if (!conflicts.isEmpty()) {
          final PsiElement[] definitions = ContainerUtil.map2Array(conflicts, PsiElement.class, pair -> pair.getSecond());
          return ModCommand.highlight(definitions)
            .andThen(ModCommand.error(PyPsiBundle.message("INTN.convert.import.qualify.name.obscured", top_name)));
        }
      }

      // the real name replaces an alias; null keeps the name
      final Map<PsiElement, String> qualifiedElements = new LinkedHashMap<>();
      for (Map.Entry<PsiReference, PyImportElement> entry : references.entrySet()) {
        PyImportElement ielt = entry.getValue();
        String real_name = null;
        if (ielt.getAsNameElement() != null) {
          PyReferenceExpression refex = ielt.getImportReferenceExpression();
          assert refex != null; // else we won't resolve to this ielt
          real_name = refex.getReferencedName();
        }
        qualifiedElements.put(entry.getKey().getElement(), real_name);
      }
      for (PsiReference reference : star_references) {
        qualifiedElements.putIfAbsent(reference.getElement(), null);
      }
      final String[] relativeNames = relative_names;
      return ModCommand.psiUpdate(context, updater -> {
        try {
          replace(info, qualifier, relativeNames, qualifiedElements, context.project(), updater);
        }
        catch (IncorrectOperationException e) {
          updater.cancel(PyPsiBundle.message("QFIX.action.failed"));
        }
      });
    }
    catch (IncorrectOperationException ignored) {
      return ModCommand.error(PyPsiBundle.message("QFIX.action.failed"));
    }
  }

  private static void replace(@NotNull InfoHolder info,
                              @NotNull String qualifier,
                              String @Nullable [] relative_names,
                              @NotNull Map<PsiElement, String> originalQualifiedElements,
                              @NotNull Project project,
                              @NotNull ModPsiUpdater updater) {
    final PyFromImportStatement fromImportStatement = updater.getWritable(info.myFromImportStatement);
    final Map<PsiElement, String> qualifiedElements = new LinkedHashMap<>();
    originalQualifiedElements.forEach((element, realName) -> qualifiedElements.put(updater.getWritable(element), realName));

    // add qualifiers
    PyElementGenerator generator = PyElementGenerator.getInstance(project);
    final LanguageLevel level = LanguageLevel.forElement(fromImportStatement);
    for (Map.Entry<PsiElement, String> entry : qualifiedElements.entrySet()) {
      PsiElement referring_elt = entry.getKey();
      assert referring_elt.isValid(); // else we won't add it
      ASTNode target_node = referring_elt.getNode();
      assert target_node != null; // else it won't be valid
      String real_name = entry.getValue();
      if (real_name != null) {
        // we have an alias, replace it with real name
        ASTNode new_qualifier = generator.createExpressionFromText(level, real_name).getNode();
        assert new_qualifier != null;
        target_node.getTreeParent().replaceChild(target_node, new_qualifier);
        target_node = new_qualifier;
      }
      qualifyTarget(target_node, project, qualifier);
    }
    // transform the import statement
    PyStatement new_import;
    if (info.myRelativeLevel == 0) {
      new_import = sure(generator.createFromText(level, PyImportStatement.class, "import " + info.myModuleName));
    }
    else {
      sure(relative_names);
      new_import =
        sure(generator.createFromText(level, PyFromImportStatement.class, "from " + relative_names[0] + " import " + relative_names[1]));
    }
    ASTNode parent = sure(fromImportStatement.getParent().getNode());
    ASTNode old_node = sure(fromImportStatement.getNode());
    parent.replaceChild(old_node, sure(new_import.getNode()));
  }
}
