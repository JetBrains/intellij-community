// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection;

import com.intellij.codeInspection.util.InspectionMessage;
import com.intellij.java.JavaBundle;
import com.intellij.java.codeserver.core.JavaPsiSwitchUtil;
import com.intellij.java.syntax.parser.JavaKeywords;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.PsiUpdateModCommandQuickFix;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.pom.java.JavaFeature;
import com.intellij.psi.JavaElementVisitor;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiAssignmentExpression;
import com.intellij.psi.PsiBlockStatement;
import com.intellij.psi.PsiBreakStatement;
import com.intellij.psi.PsiCaseLabelElement;
import com.intellij.psi.PsiCaseLabelElementList;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiContinueStatement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiMethodReferenceExpression;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiParenthesizedExpression;
import com.intellij.psi.PsiPattern;
import com.intellij.psi.PsiPatternVariable;
import com.intellij.psi.PsiQualifiedExpression;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiReturnStatement;
import com.intellij.psi.PsiStatement;
import com.intellij.psi.PsiSwitchBlock;
import com.intellij.psi.PsiSwitchExpression;
import com.intellij.psi.PsiSwitchLabelStatement;
import com.intellij.psi.PsiSwitchLabelStatementBase;
import com.intellij.psi.PsiSwitchLabeledRuleStatement;
import com.intellij.psi.PsiSwitchStatement;
import com.intellij.psi.PsiThrowStatement;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeTestPattern;
import com.intellij.psi.PsiUnaryExpression;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.PsiYieldStatement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.impl.source.tree.JavaElementType;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.JavaPsiPatternUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.refactoring.extractMethod.InputVariables;
import com.intellij.refactoring.util.duplicates.DuplicatesFinder;
import com.intellij.refactoring.util.duplicates.Match;
import com.intellij.refactoring.util.duplicates.ReturnValue;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.migration.TryWithIdenticalCatchesInspection;
import com.siyeh.ig.psiutils.CommentTracker;
import com.siyeh.ig.psiutils.ControlFlowUtils;
import com.siyeh.ig.psiutils.ExpressionUtils;
import com.siyeh.ig.psiutils.SwitchUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;


public final class DuplicateBranchesInSwitchInspection extends LocalInspectionTool {
  private static final Logger LOG = Logger.getInstance(DuplicateBranchesInSwitchInspection.class);

  @Override
  public @NotNull PsiElementVisitor buildVisitor(@NotNull ProblemsHolder holder, boolean isOnTheFly) {
    return new DuplicateBranchesVisitor(holder);
  }

  private static class DuplicateBranchesVisitor extends JavaElementVisitor {
    private final ProblemsHolder myHolder;

    DuplicateBranchesVisitor(ProblemsHolder holder) { myHolder = holder; }

    @Override
    public void visitSwitchStatement(@NotNull PsiSwitchStatement switchStatement) {
      super.visitSwitchStatement(switchStatement);

      visitSwitchBlock(switchStatement);
    }

    @Override
    public void visitSwitchExpression(@NotNull PsiSwitchExpression switchExpression) {
      super.visitSwitchExpression(switchExpression);

      visitSwitchBlock(switchExpression);
    }

    private void visitSwitchBlock(PsiSwitchBlock switchBlock) {
      if (SwitchUtils.isRuleFormatSwitch(switchBlock)) {
        visitEnhancedSwitch(switchBlock);
        return;
      }

      for (List<Branch> branches : collectProbablySimilarBranches(switchBlock)) {
        registerProblems(branches);
      }
    }

    private void visitEnhancedSwitch(@NotNull PsiSwitchBlock switchBlock) {
      Collection<List<Rule>> probablySimilarRules = collectProbablySimilarRules(switchBlock);
      for (List<Rule> rules : probablySimilarRules) {
        registerProblems(rules);
      }
    }

    void registerProblems(List<? extends BranchBase<?>> branches) {
      int size = branches.size();
      if (size > 1) {
        boolean[] isDuplicate = new boolean[size];

        int defaultIndex = ContainerUtil.indexOf(branches, BranchBase::isDefault);
        if (defaultIndex >= 0) {
          BranchBase<?> defaultBranch = branches.get(defaultIndex);
          for (int index = 0; index < size; index++) {
            if (index != defaultIndex) {
              BranchBase<?> branch = branches.get(index);
              LevelType state = canBeJoined(defaultBranch, branch);
              if (state != LevelType.NO) {
                isDuplicate[index] = isDuplicate[defaultIndex] = true;
                highlightDefaultDuplicate(branch, defaultBranch, state);
              }
            }
          }
        }

        int compareCount = 0;
        for (int index = 0; index < size - 1; index++) {
          if (isDuplicate[index]) continue;
          BranchBase<?> branch = branches.get(index);

          for (int otherIndex = index + 1; otherIndex < size; otherIndex++) {
            if (isDuplicate[otherIndex]) continue;
            if (++compareCount > 200) return; // avoid quadratic loop over too large list, but at least try to do something in that case
            BranchBase<?> otherBranch = branches.get(otherIndex);

            LevelType state = canBeJoined(branch, otherBranch);
            if (state != LevelType.NO) {
              isDuplicate[otherIndex] = true;
              LocalQuickFix fix = branch.mergeCasesFix(otherBranch);
              if (fix != null) {
                registerProblem(otherBranch, otherBranch.getCaseBranchMessage(), state, fix);
              }
            }
            state = canDominateAndJoin(branch, otherBranch);
            if (state != LevelType.NO) {
              isDuplicate[otherIndex] = true;
              PsiSwitchLabelStatementBase otherLabel = otherBranch.myFirstLabel;
              LocalQuickFix fix = new DeleteRedundantRuleFix(SmartPointerManager.createPointer(otherLabel));
              registerProblem(branch, branch.getCaseBranchMessage(), state, fix);
            }
          }
        }
      }
    }

    @NotNull
    private static LevelType canDominateAndJoin(@NotNull BranchBase<?> branch, @NotNull BranchBase<?> otherBranch) {
      if (branch.isDefault() || otherBranch.isDefault()) return LevelType.NO;
      if (branch.canFallThrough() || otherBranch.canFallThrough()) return LevelType.NO;
      if (branch.isSimpleExit() != otherBranch.isSimpleExit() ||
          branch.effectiveLength() != otherBranch.effectiveLength()) {
        return LevelType.NO;
      }
      if (branch.effectiveLength() == 0) return LevelType.NO;
      if (!branch.isNearby(otherBranch)) return LevelType.NO;
      if (!(branch instanceof Rule branchRule)) return LevelType.NO;
      if (!(otherBranch instanceof Rule otherBranchRule)) return LevelType.NO;
      if (branchRule.myFirstLabel.getGuardExpression() != null) return LevelType.NO;
      if (otherBranchRule.myFirstLabel.getGuardExpression() != null) return LevelType.NO;

      PsiCaseLabelElementList branchList = branchRule.myFirstLabel.getCaseLabelElementList();
      if (branchList == null) return LevelType.NO;
      if (branchList.getElementCount() != 1) return LevelType.NO;
      if (!(branchList.getElements()[0] instanceof PsiTypeTestPattern branchPattern) ||
          branchPattern.getPatternVariable() == null) {
        return LevelType.NO;
      }

      PsiCaseLabelElementList otherBranchList = otherBranchRule.myFirstLabel.getCaseLabelElementList();
      if (otherBranchList == null) return LevelType.NO;
      if (otherBranchList.getElementCount() != 1) return LevelType.NO;
      if (!(otherBranchList.getElements()[0] instanceof PsiTypeTestPattern otherBranchPattern) ||
          otherBranchPattern.getPatternVariable() == null) {
        return LevelType.NO;
      }

      if (!JavaPsiPatternUtil.dominates(otherBranchPattern, branchPattern)) return LevelType.NO;

      Match match = isRuleDuplicate(branchRule, otherBranchRule, branchPattern, otherBranchPattern);
      if (match == null) return LevelType.NO;

      Match otherMatch = isRuleDuplicate(otherBranchRule, branchRule, otherBranchPattern, branchPattern);
      if (otherMatch == null) return LevelType.NO;

      if (!ReturnValue.areEquivalent(match.getReturnValue(), otherMatch.getReturnValue())) return LevelType.NO;

      if (!Arrays.equals(branch.myCommentTexts, otherBranch.myCommentTexts)) {
        return LevelType.INFO;
      }
      return LevelType.WARN;
    }

    private static @Nullable Match isRuleDuplicate(@NotNull Rule branchRule,
                                                   @NotNull Rule otherBranchRule,
                                                   @NotNull PsiTypeTestPattern branchPattern,
                                                   @NotNull PsiTypeTestPattern otherBranchPattern) {
      PsiPatternVariable patternVariable = branchPattern.getPatternVariable();
      if (patternVariable == null) return null;
      PsiPatternVariable otherPatternVariable = otherBranchPattern.getPatternVariable();
      if (otherPatternVariable == null) return null;
      DuplicatesFinder finder = createFinder(branchRule.myStatements, List.of(patternVariable));
      Match match = finder.isDuplicate(otherBranchRule.myStatements[0], true);
      if (match == null) return null;
      List<PsiElement> values = match.getParameterValues(patternVariable);
      if (values != null) {
        for (PsiElement value : values) {
          if (!(value instanceof PsiReferenceExpression referenceExpression &&
                referenceExpression.resolve() == otherPatternVariable)) {
            return null;
          }
        }
      }
      return match;
    }

    private void highlightDefaultDuplicate(@NotNull BranchBase<?> branch, BranchBase<?> defaultBranch, LevelType state) {
      List<LocalQuickFix> fixes = new ArrayList<>();
      LocalQuickFix deleteCaseFix = branch.deleteCaseFix();
      ContainerUtil.addIfNotNull(fixes, deleteCaseFix);
      LocalQuickFix mergeWithDefaultFix = branch.mergeWithDefaultFix(defaultBranch);
      ContainerUtil.addIfNotNull(fixes, mergeWithDefaultFix);
      if (!fixes.isEmpty()) {
        registerProblem(branch, branch.getDefaultBranchMessage(), state, fixes.toArray(LocalQuickFix.EMPTY_ARRAY));
      }
    }

    private void registerProblem(@NotNull BranchBase<?> duplicate,
                                 @NotNull @InspectionMessage String message,
                                 @NotNull DuplicateBranchesInSwitchInspection.LevelType state,
                                 @NotNull LocalQuickFix @NotNull ... fixes) {
      PsiElement[] elements = duplicate.myStatements;
      if (state == LevelType.NO) {
        return;
      }
      if (state == LevelType.INFO && !myHolder.isOnTheFly()) {
        return;
      }
      InspectionManager inspectionManager = InspectionManager.getInstance(myHolder.getProject());
      ProblemDescriptor descriptor;
      if (state == LevelType.INFO) {
        descriptor = inspectionManager
          .createProblemDescriptor(elements[0], elements[elements.length - 1],
                                   message, ProblemHighlightType.INFORMATION, myHolder.isOnTheFly(), fixes);
      }
      else {
        descriptor = inspectionManager
          .createProblemDescriptor(elements[0],
                                   message, myHolder.isOnTheFly(), fixes, ProblemHighlightType.GENERIC_ERROR_OR_WARNING);
      }
      myHolder.registerProblem(descriptor);
    }
  }

  private static @NotNull Collection<List<Rule>> collectProbablySimilarRules(@NotNull PsiSwitchBlock switchBlock) {
    PsiCodeBlock switchBody = switchBlock.getBody();
    if (switchBody == null) {
      return Collections.emptyList();
    }

    Int2ObjectMap<List<Rule>> rulesByHash = new Int2ObjectOpenHashMap<>();
    List<String> commentTexts = new ArrayList<>();
    for (PsiElement element = switchBody.getFirstChild(); element != null; element = element.getNextSibling()) {
      TryWithIdenticalCatchesInspection.collectCommentTexts(element, commentTexts);
      if (element instanceof PsiSwitchLabeledRuleStatement ruleStatement) {
        PsiStatement body = ruleStatement.getBody();
        if (body != null) {
          //noinspection AssignmentToForLoopParameter
          element = collectCommentsUntilNewLine(commentTexts, element);
          Rule rule = new Rule(ruleStatement, ruleStatement, body, ArrayUtilRt.toStringArray(commentTexts));
          commentTexts.clear();
          rulesByHash.computeIfAbsent(rule.hash(), _ -> new ArrayList<>()).add(rule);
        }
      }
    }
    return new ArrayList<>(rulesByHash.values());
  }

  private static @NotNull PsiElement collectCommentsUntilNewLine(List<String> commentTexts, PsiElement element) {
    List<String> mightBeCommentTexts = new ArrayList<>();
    for (PsiElement currentSibling = element.getNextSibling(); currentSibling != null; currentSibling = currentSibling.getNextSibling()) {
      if (currentSibling instanceof PsiWhiteSpace whiteSpace) {
        if (whiteSpace.textContains('\n')) {
          commentTexts.addAll(mightBeCommentTexts);
          return currentSibling;
        }
        else {
          continue;
        }
      }
      else if (currentSibling instanceof PsiComment) {
        TryWithIdenticalCatchesInspection.collectCommentTexts(currentSibling, mightBeCommentTexts);
        continue;
      }
      return currentSibling;
    }
    return element;
  }

  static @NotNull Collection<List<Branch>> collectProbablySimilarBranches(@NotNull PsiSwitchBlock switchBlock) {
    PsiCodeBlock body = switchBlock.getBody();
    if (body == null) return Collections.emptyList();

    List<PsiStatement> statementList = null;
    Comments comments = new Comments();

    Branch previousBranch = null;
    Int2ObjectMap<List<Branch>> branchesByHash = new Int2ObjectOpenHashMap<>();
    for (PsiElement child = body.getFirstChild(); child != null; child = child.getNextSibling()) {
      if (child instanceof PsiSwitchLabelStatement switchLabel) {
        previousBranch = addBranchToMap(branchesByHash, statementList, hasImplicitBreak(switchLabel), comments, previousBranch);

        statementList = null;
        comments.addFrom(switchLabel);
      }
      else if (child instanceof PsiStatement statement) {
        if (statementList == null) {
          statementList = new ArrayList<>();
        }
        statementList.add(statement);
        comments.addFrom(statement);
      }
      else {
        comments.addPending(child);
      }
    }

    addBranchToMap(branchesByHash, statementList, true, comments, previousBranch);
    return List.copyOf(branchesByHash.values());
  }

  private static @Nullable Branch addBranchToMap(@NotNull Int2ObjectMap<List<Branch>> branchesByHash,
                                                 @Nullable List<PsiStatement> statementList,
                                                 boolean hasImplicitBreak,
                                                 @NotNull Comments comments,
                                                 @Nullable Branch previousBranch) {
    if (statementList == null || statementList.isEmpty()) {
      return previousBranch;
    }
    PsiStatement first = statementList.getFirst();
    PsiSwitchLabelStatement[] labels = Branch.collectLabels(first);
    if (labels.length == 0) {
      return previousBranch; // the code without a label is not allowed in 'switch', just ignore it
    }
    Branch branch = new Branch(first, labels, statementList, hasImplicitBreak, comments.fetchTexts());
    if (!branch.canFallThrough() && (previousBranch == null || !previousBranch.canFallThrough())) {
      int hash = branch.hash();
      List<Branch> branches = branchesByHash.get(hash);
      if (branches == null) branchesByHash.put(hash, branches = new ArrayList<>());
      branches.add(branch);
    }
    return branch;
  }


  static LevelType canBeJoined(@NotNull BranchBase<?> branch, @NotNull BranchBase<?> otherBranch) {
    if (branch.isSimpleExit() != otherBranch.isSimpleExit() ||
        branch.canFallThrough() != otherBranch.canFallThrough() ||
        branch.effectiveLength() != otherBranch.effectiveLength()) {
      return LevelType.NO;
    }
    if (!branch.canBeJoinedWith(otherBranch)) return LevelType.NO;

    Match match = branch.match(otherBranch);
    if (match != null) {
      Match otherMatch = otherBranch.match(branch);
      if (otherMatch != null) {
        if (!Arrays.equals(branch.myCommentTexts, otherBranch.myCommentTexts)) {
          return LevelType.INFO;
        }
        return ReturnValue.areEquivalent(match.getReturnValue(), otherMatch.getReturnValue()) ? LevelType.WARN : LevelType.NO;
      }
    }
    return LevelType.NO;
  }

  private static boolean hasImplicitBreak(@NotNull PsiStatement statement) {
    while (statement instanceof PsiSwitchLabelStatement) {
      statement = PsiTreeUtil.getNextSiblingOfType(statement, PsiStatement.class);
    }
    return statement == null || isBreakWithoutLabel(statement);
  }

  @Contract("null -> false")
  private static boolean isBreakWithoutLabel(@Nullable PsiStatement statement) {
    return statement instanceof PsiBreakStatement breakStatement && breakStatement.getLabelIdentifier() == null;
  }

  @Contract("_,null -> false")
  private static boolean isRedundantComment(@NotNull @Unmodifiable Set<String> existingComments, @Nullable PsiElement element) {
    if (element instanceof PsiComment comment) {
      String text = TryWithIdenticalCatchesInspection.getCommentText(comment);
      return text.isEmpty() || existingComments.contains(text);
    }
    return false;
  }

  private static class MergeBranchesFix extends PsiUpdateModCommandQuickFix {
    private final @NotNull String mySwitchLabelText;

    MergeBranchesFix(@NotNull String switchLabelText) {
      mySwitchLabelText = switchLabelText;
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getFamilyName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.merge.fix.family.name");
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.merge.fix.name", mySwitchLabelText);
    }

    @Override
    protected void applyFix(@NotNull Project project, @NotNull PsiElement element, @NotNull ModPsiUpdater updater) {
      BranchFixContext context = new BranchFixContext();
      if (context.prepare(element, branch -> mySwitchLabelText.equals(branch.getSwitchLabelText()))) {
        context.moveBranchLabel();
        context.deleteRedundantComments();
        context.deleteStatements();
      }
    }
  }

  private static class MergeWithDefaultBranchFix extends PsiUpdateModCommandQuickFix {
    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getFamilyName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.merge.with.default.fix.name");
    }

    @Override
    protected void applyFix(@NotNull Project project, @NotNull PsiElement element, @NotNull ModPsiUpdater updater) {
      BranchFixContext context = new BranchFixContext();
      if (context.prepare(element, Branch::isDefault)) {
        context.moveBranchLabel();
        context.deleteRedundantComments();
        context.deleteStatements();
      }
    }
  }

  /**
   * Used to merge 'case null -> ...' with 'default -> ...' to get as a result 'case null, default -> ...'
   */
  private static class MergeWithDefaultRuleFix extends MergeWithDefaultBranchFix {
    @Override
    protected void applyFix(@NotNull Project project, @NotNull PsiElement element, @NotNull ModPsiUpdater updater) {
      RuleFixContext context = new RuleFixContext();
      if (context.prepare(element, BranchBase::isDefault)) {
        context.copyCaseValues(true);
        context.deleteRedundantComments();
        context.deleteRule();
      }
    }
  }

  private static class DeleteRedundantBranchFix extends PsiUpdateModCommandQuickFix {

    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.delete.fix.name");
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getFamilyName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.delete.fix.family.name");
    }

    @Override
    protected void applyFix(@NotNull Project project, @NotNull PsiElement element, @NotNull ModPsiUpdater updater) {
      BranchFixContext context = new BranchFixContext();
      if (context.prepare(element, BranchBase::isDefault)) {
        context.deleteBranchLabel();
        if (!context.myBranchToDelete.hasSingleNullCase()) {
          /*
           switch (obj) {
             case R():
             case null:
             case S():
               <caret>return 42; // Branch in 'switch' is a duplicate of the default branch
             case String s:
               return 0;
             default:
               return 42;
           }

           The 'case R():' and 'case S():' statements can be removed as redundant,
           because the corresponding branch is a duplicate of the default branch.
           But the 'default' case does not handle null values, so we cannot delete
           the 'case null:' and the 'return 42;' statement.

           See com.intellij.java.codeInspection.DuplicateBranchesInSwitchFixTest [DeleteRedundantBranch7.java]
          */
          context.deleteStatements();
        }
      }
    }
  }

  private static class BranchFixContext {
    private Branch myBranchToDelete;
    private Branch myBranchToMergeWith;
    private List<PsiElement> myBranchPrefixToMove;
    private PsiSwitchLabelStatement myLabelToMergeWith;
    private @Unmodifiable Set<String> myCommentsToMergeWith;
    private PsiElement myNextFromLabelToMergeWith;

    private boolean prepare(PsiElement startElement, Predicate<? super Branch> shouldMergeWith) {
      PsiSwitchBlock switchBlock = PsiTreeUtil.getParentOfType(startElement, PsiSwitchBlock.class);
      if (switchBlock == null) return false;

      List<Branch> candidateBranches = null;
      for (List<Branch> branches : collectProbablySimilarBranches(switchBlock)) {
        myBranchToDelete = ContainerUtil.find(branches, branch -> branch.myStatements[0] == startElement);
        if (myBranchToDelete != null) {
          candidateBranches = branches;
          break;
        }
      }
      if (myBranchToDelete == null || candidateBranches == null) return false;

      for (Branch branch : candidateBranches) {
        if (shouldMergeWith.test(branch) && canBeJoined(myBranchToDelete, branch) != LevelType.NO) {
          myBranchToMergeWith = branch;
          break;
        }
      }
      if (myBranchToMergeWith == null) return false;

      myBranchPrefixToMove = myBranchToDelete.getBranchPrefix();
      if (myBranchPrefixToMove.isEmpty()) return false;

      myLabelToMergeWith = PsiTreeUtil.getPrevSiblingOfType(myBranchToMergeWith.myStatements[0], PsiSwitchLabelStatement.class);
      if (myLabelToMergeWith == null) return false;

      myNextFromLabelToMergeWith = PsiTreeUtil.skipWhitespacesForward(myLabelToMergeWith);

      myCommentsToMergeWith = Collections.unmodifiableSet(ContainerUtil.newHashSet(myBranchToMergeWith.myCommentTexts));
      return true;
    }

    void moveBranchLabel() {
      PsiElement firstElementToMove = myBranchPrefixToMove.getFirst();
      PsiElement lastElementToMove = myBranchPrefixToMove.getLast();

      PsiElement moveTarget = myLabelToMergeWith;
      if (myLabelToMergeWith.isDefaultCase()) {
        PsiElement prevElement = PsiTreeUtil.skipWhitespacesAndCommentsBackward(myLabelToMergeWith);
        if (prevElement != null) moveTarget = prevElement;
      }
      if (PsiUtil.isAvailable(JavaFeature.SWITCH_EXPRESSION, moveTarget) && moveTarget instanceof PsiSwitchLabelStatement labelStatement &&
          myBranchToDelete.canCopyCaseValues(myBranchToMergeWith) && !SwitchUtils.isCaseNull(labelStatement) &&
          !SwitchUtils.isDefaultLabel(labelStatement)) {
        for (PsiElement element : myBranchPrefixToMove) {
          if (element instanceof PsiSwitchLabelStatement statement) {
            if (SwitchUtils.isCaseNull(statement) && myLabelToMergeWith.isDefaultCase()) {
              copyCaseValues(statement, myLabelToMergeWith, true);
            }
            else {
              copyCaseValues(statement, labelStatement, false);
            }
          }
        }
      }
      else {
        if (myBranchToMergeWith.isDefault()) {
          for (PsiElement current = lastElementToMove; current != firstElementToMove; current = current.getPrevSibling()) {
            if (current instanceof PsiWhiteSpace) continue;
            if (current instanceof PsiSwitchLabelStatement labelStatement && SwitchUtils.isCaseNull(labelStatement)) {
              copyCaseValues(labelStatement, myLabelToMergeWith, true);
            }
            else {
              moveTarget.getParent().addAfter(current, moveTarget);
            }
          }
        }
        else {
          moveTarget.getParent().addRangeAfter(firstElementToMove, lastElementToMove, moveTarget);
        }
      }
      firstElementToMove.getParent().deleteChildRange(firstElementToMove, lastElementToMove);
    }

    void deleteStatements() {
      CommentTracker tracker = new CommentTracker();
      PsiStatement[] statementsToDelete = myBranchToDelete.getStatementsToDelete();
      for (PsiStatement statement : statementsToDelete) {
        PsiTreeUtil.processElements(statement, child -> {
          if (isRedundantComment(myCommentsToMergeWith, child)) {
            tracker.markUnchanged(child);
          }
          return true;
        });
      }
      for (int i = 0; i < statementsToDelete.length - 1; i++) {
        tracker.delete(statementsToDelete[i]);
      }
      tracker.deleteAndRestoreComments(statementsToDelete[statementsToDelete.length - 1]);
    }

    void deleteRedundantComments() {
      List<PsiElement> redundantComments = new ArrayList<>();
      for (PsiElement element = myLabelToMergeWith.getNextSibling();
           element != null && element != myNextFromLabelToMergeWith;
           element = element.getNextSibling()) {
        PsiTreeUtil.processElements(element, child -> {
          if (isRedundantComment(myCommentsToMergeWith, child)) {
            redundantComments.add(child);
          }
          return true;
        });
      }
      redundantComments.forEach(PsiElement::delete);
    }

    void deleteBranchLabel() {
      List<PsiElement> toDelete = new ArrayList<>();
      CommentTracker tracker = new CommentTracker();

      for (PsiElement element : myBranchPrefixToMove) {
        if (element instanceof PsiWhiteSpace) {
          continue;
        }
        toDelete.add(element);
        PsiTreeUtil.processElements(element, child -> {
          if (isRedundantComment(myCommentsToMergeWith, child)) {
            tracker.markUnchanged(child);
          }
          return true;
        });
      }
      int size = toDelete.size();
      if (size != 0) {
        for (int i = 0; i < size - 1; i++) {
          deleteKeepingCaseNull(toDelete.get(i), tracker, false);
        }
        deleteKeepingCaseNull(toDelete.get(size - 1), tracker, true);
      }
    }

    /**
     * Deletes the given PsiElement if it's not 'case null:'. The 'default' label does not handle null values,
     * so 'case null' is not redundant and cannot be removed.
     * <p>
     * We cannot get labels like 'case String s, null' or 'case "hello", null' here.
     *
     * @param element             element to delete
     * @param ct                  CommentTracker to use
     * @param needRestoreComments if {@code true} {@link CommentTracker#deleteAndRestoreComments(PsiElement)} is called,
     *                            {@link CommentTracker#delete(PsiElement)} otherwise
     */
    private static void deleteKeepingCaseNull(@NotNull PsiElement element, @NotNull CommentTracker ct, boolean needRestoreComments) {
      if (!(element instanceof PsiSwitchLabelStatement labelStatement) || !SwitchUtils.isCaseNull(labelStatement)) {
        if (needRestoreComments) {
          ct.delete(element);
        }
        else {
          new CommentTracker().deleteAndRestoreComments(element);
        }
      }
    }

    private static @Nullable PsiCaseLabelElementList getCaseLabelElementList(@NotNull PsiSwitchLabelStatement label) {
      if (label.isDefaultCase()) {
        PsiElementFactory factory = PsiElementFactory.getInstance(label.getProject());
        PsiSwitchLabelStatement labelStatement = (PsiSwitchLabelStatement)factory.createStatementFromText("case default:", null);
        PsiSwitchLabelStatement newLabelStatement = (PsiSwitchLabelStatement)label.replace(labelStatement);
        return newLabelStatement.getCaseLabelElementList();
      }
      return label.getCaseLabelElementList();
    }

    private static void copyCaseValues(@NotNull PsiSwitchLabelStatement from,
                                       @NotNull PsiSwitchLabelStatement to,
                                       boolean mergeWithDefault) {
      @Nullable PsiCaseLabelElementList fromCaseLabelElementList = getCaseLabelElementList(from);
      @Nullable PsiCaseLabelElementList toCaseLabelElementList = getCaseLabelElementList(to);
      DuplicateBranchesInSwitchInspection.copyCaseValues(fromCaseLabelElementList, toCaseLabelElementList, mergeWithDefault);
    }
  }

  private abstract static class BranchBase<T extends PsiSwitchLabelStatementBase> {
    protected final @NotNull T myFirstLabel;
    protected final PsiStatement @NotNull [] myStatements;
    protected final String @NotNull [] myCommentTexts;
    private final boolean myIsDefault;
    private DuplicatesFinder myFinder;
    protected final boolean myCanDeleteRedundantBranch;
    /**
     * Represents the context in which this branch is defined.
     * It can contain any element inside the current branch.
     */
    private final PsiElement myContext;

    BranchBase(@NotNull PsiElement context, T @NotNull [] labels, PsiStatement @NotNull [] statements, String @NotNull [] commentTexts) {
      LOG.assertTrue(labels.length != 0, "labels.length");
      LOG.assertTrue(statements.length != 0, "statements.length");
      myContext = context;
      myFirstLabel = labels[0];
      myStatements = statements;
      myCommentTexts = commentTexts;
      myIsDefault = ContainerUtil.exists(labels, label -> label.isDefaultCase() || SwitchUtils.isCaseNullDefault(label));
      myCanDeleteRedundantBranch = labels.length > 1 || !ContainerUtil.exists(labels, BranchBase::hasNullCase);
    }

    private static boolean hasNullCase(@NotNull PsiSwitchLabelStatementBase label) {
      PsiCaseLabelElementList labelElementList = label.getCaseLabelElementList();
      if (labelElementList == null) return false;
      PsiCaseLabelElement[] elements = labelElementList.getElements();
      return ContainerUtil.exists(elements, el -> el instanceof PsiExpression expr && ExpressionUtils.isNullLiteral(expr));
    }

    boolean isDefault() {
      return myIsDefault;
    }

    @Nullable
    String getSwitchLabelText() {
      return getSwitchLabelText(myFirstLabel);
    }

    abstract boolean isSimpleExit();

    abstract boolean canFallThrough();

    abstract boolean canMergeBranch();

    abstract PsiSwitchLabelStatementBase[] getLabels();

    private boolean canBeJoinedWith(@NotNull BranchBase<?> other) {
      if (isDefault() && !hasDominanceAfter(other, this)) return true;
      if (other.isDefault() && !hasDominanceAfter(this, other)) return true;

      //fast exist
      if (!this.canMergeBranch()) return false;
      if (!other.canMergeBranch()) return false;
      boolean thisPattern = hasPattern(getLabels());
      boolean otherPattern = hasPattern(other.getLabels());
      if (otherPattern != thisPattern) return false;
      //usual switch, it doesn't have guards and dominance
      if (!thisPattern) return true;


      if (this instanceof Rule) {
        PsiExpression thisGuard = myFirstLabel.getGuardExpression();
        PsiExpression otherGuard = other.myFirstLabel.getGuardExpression();
        //it's impossible to merge if one case has guard, but another doesn't
        if ((thisGuard == null && otherGuard != null) ||
            (thisGuard != null && otherGuard == null)) {
          return false;
        }

        if (thisGuard != null) {
          //IDEA always moves to upper position, so it cannot be dominated
          return createFinder(new PsiElement[]{thisGuard}, Collections.emptyList()).isDuplicate(otherGuard, true) != null;
        }
      }

      if (this instanceof Branch) {
        PsiExpression thisGuard = myFirstLabel.getGuardExpression();
        PsiExpression otherGuard = other.myFirstLabel.getGuardExpression();
        if (thisGuard != null && otherGuard != null) {
          //IDEA always moves to upper position, so it cannot be dominated
          return true;
        }
      }

      return isNearby(other);
    }

    /**
     * @return true if the given BranchBase is right next or previous from current
     * It is a simplification, not to check dominance of intermediate labels every time
     */
    boolean isNearby(@NotNull BranchBase<?> other) {
      PsiSwitchLabelStatementBase[] thisLabels = getLabels();
      PsiSwitchLabelStatementBase[] otherLabels = other.getLabels();
      IElementType baseElementType = other instanceof Rule ? JavaElementType.SWITCH_LABELED_RULE : JavaElementType.SWITCH_LABEL_STATEMENT;
      return PsiTreeUtil.findSiblingBackward(thisLabels[0], baseElementType, true, null) == otherLabels[otherLabels.length - 1] ||
             PsiTreeUtil.findSiblingForward(thisLabels[thisLabels.length - 1], baseElementType, true, null) == otherLabels[0];
    }

    private static boolean hasDominanceAfter(@NotNull BranchBase<?> branch,
                                             @NotNull BranchBase<?> other) {
      PsiElement context = branch.myContext;
      PsiSwitchLabelStatementBase overWhom = PsiTreeUtil.getParentOfType(branch.myContext, PsiSwitchLabelStatementBase.class, false);
      if (overWhom == null) return false;
      PsiCaseLabelElementList whomCaseLabelElementList = overWhom.getCaseLabelElementList();
      if (whomCaseLabelElementList == null) return false;
      PsiSwitchLabelStatementBase until = PsiTreeUtil.getParentOfType(other.myContext, PsiSwitchLabelStatementBase.class, false);
      PsiSwitchBlock switchBlock = PsiTreeUtil.getParentOfType(context, PsiSwitchBlock.class, false);
      if (switchBlock == null) return false;
      boolean start = false;
      PsiExpression switchBlockExpression = switchBlock.getExpression();
      if (switchBlockExpression == null) return false;
      PsiType expressionType = switchBlockExpression.getType();
      if (expressionType == null) return false;
      for (PsiElement switchBranch : JavaPsiSwitchUtil.getSwitchBranches(switchBlock)) {
        if (!start) {
          if (PsiTreeUtil.isAncestor(context, switchBranch, false)) {
            start = true;
          }
          continue;
        }
        if (PsiTreeUtil.isAncestor(until, switchBranch, false)) {
          return false;
        }
        if (ContainerUtil.or(whomCaseLabelElementList.getElements(),
                             element ->
                               JavaPsiSwitchUtil.isDominated(element, switchBranch, expressionType))) {
          return true;
        }
      }
      return false;
    }

    int effectiveLength() {
      return myStatements.length == 1 && myStatements[0] instanceof PsiBlockStatement blockStatement
             ? blockStatement.getCodeBlock().getStatementCount()
             : myStatements.length;
    }

    int hash() {
      return hashStatements(myStatements);
    }

    abstract @Nullable LocalQuickFix mergeCasesFix(BranchBase<?> otherBranch);

    abstract @Nullable LocalQuickFix deleteCaseFix();

    abstract @Nullable LocalQuickFix mergeWithDefaultFix(BranchBase<?> defaultBranch);

    @Nullable
    Match match(@NotNull BranchBase<?> other) {
      return getFinder().isDuplicate(other.myStatements[0], true);
    }

    private @NotNull DuplicatesFinder getFinder() {
      if (myFinder == null) {
        myFinder = createFinder(myStatements, Collections.emptyList());
      }
      return myFinder;
    }

    @InspectionMessage
    String getCaseBranchMessage() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.message");
    }

    @InspectionMessage
    String getDefaultBranchMessage() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.default.message");
    }

    @Override
    public String toString() {
      return StringUtil.notNullize(getSwitchLabelText());
    }

    static @Nullable String getSwitchLabelText(@Nullable PsiSwitchLabelStatementBase switchLabel) {
      if (switchLabel != null) {
        if (switchLabel.isDefaultCase()) {
          return JavaKeywords.DEFAULT;
        }
        PsiCaseLabelElementList labelElementList = switchLabel.getCaseLabelElementList();
        if (labelElementList != null) {
          PsiCaseLabelElement[] expressions = labelElementList.getElements();
          if (expressions.length != 0) {
            return JavaKeywords.CASE + ' ' + expressions[0].getText();
          }
        }
      }
      return null;
    }

    private static int hashElement(@Nullable PsiElement element, int depth) {
      if (element == null) {
        return 0;
      }
      if (element instanceof PsiExpression expression) {
        return hashExpression(expression);
      }
      if (element instanceof PsiBlockStatement blockStatement) {
        return hashStatements(blockStatement.getCodeBlock().getStatements()) * 31 + JavaElementType.BLOCK_STATEMENT.getRegistryIndex();
      }
      int hash = 0;
      if (depth > 0) {
        for (PsiElement child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
          if (child instanceof PsiWhiteSpace || child instanceof PsiComment || child instanceof PsiJavaToken) {
            continue;
          }
          hash = hash * 31 + hashElement(child, depth - 1);
        }
      }
      IElementType type = PsiUtilCore.getElementType(element);
      if (type != null) {
        hash = hash * 31 + type.getRegistryIndex();
      }
      return hash;
    }

    private static int hashExpression(@Nullable PsiExpression expression) {
      if (expression == null) {
        return 0;
      }
      if (expression instanceof PsiParenthesizedExpression parenthesizedExpression) {
        return hashExpression(parenthesizedExpression.getExpression());
      }
      int index = expression.getNode().getElementType().getRegistryIndex();
      if (expression instanceof PsiMethodReferenceExpression methodReferenceExpression) {
        return hashReference(methodReferenceExpression, index) * 31 + hashElement(methodReferenceExpression.getQualifier(), 1);
      }
      if (expression instanceof PsiReferenceExpression referenceExpression) {
        return hashReference(referenceExpression, index);
      }
      if (expression instanceof PsiMethodCallExpression methodCallExpression) {
        return hashReference(methodCallExpression.getMethodExpression(), index);
      }
      if (expression instanceof PsiNewExpression newExpression) {
        PsiJavaCodeReferenceElement reference = newExpression.getClassOrAnonymousClassReference();
        if (reference != null) {
          return hashReference(reference, index);
        }
      }
      if (expression instanceof PsiAssignmentExpression assignmentExpression) {
        PsiExpression lExpression = assignmentExpression.getLExpression();
        PsiExpression rExpression = assignmentExpression.getRExpression();
        return (hashExpression(lExpression) * 31 + hashExpression(rExpression)) * 31 + index;
      }
      return index;
    }

    private static int hashReference(@Nullable PsiJavaCodeReferenceElement reference, int index) {
      return reference == null ? 0 : Objects.hashCode(reference.getReferenceName()) * 31 + index;
    }

    private static int hashStatements(PsiStatement @NotNull [] statements) {
      int hash = statements.length;
      for (PsiStatement statement : statements) {
        hash = hash * 31 + hashElement(statement, 2); // Don't want to hash the whole PSI tree because it might be quite slow
      }
      return hash;
    }
  }

  private static boolean hasPattern(PsiSwitchLabelStatementBase[] labels) {
    return labels != null && Arrays.stream(labels).map(t -> t.getCaseLabelElementList())
      .flatMap(t -> t != null ? Arrays.stream(t.getElements()) : Stream.empty()).anyMatch(e -> e instanceof PsiPattern);
  }

  private static @NotNull DuplicatesFinder createFinder(PsiElement @NotNull [] elements,
                                                        @NotNull List<@NotNull PsiVariable> variables) {
    Project project = elements[0].getProject();
    InputVariables inputVariables =
      new InputVariables(variables, project, new LocalSearchScope(elements), false, Collections.emptySet());
    return new DuplicatesFinder(elements, inputVariables, null, Collections.emptyList());
  }

  private static class Branch extends BranchBase<PsiSwitchLabelStatement> {
    private static final PsiSwitchLabelStatement[] EMPTY_LABELS_ARRAY = new PsiSwitchLabelStatement[0];
    private final boolean myIsSimpleExit;
    private final boolean myCanFallThrough;
    private final boolean myCanMergeBranch;
    private final boolean myHasSingleNullCase;
    private final boolean myCanCopyCaseValues;
    private final PsiSwitchLabelStatement @NotNull [] myLabels;

    Branch(@NotNull PsiElement context,
           PsiSwitchLabelStatement @NotNull [] labels,
           @NotNull List<PsiStatement> statementList,
           boolean hasImplicitBreak,
           String @NotNull [] comments) {
      super(context, labels, statementsWithoutTrailingBreak(statementList), comments);

      int lastIndex = statementList.size() - 1;
      PsiStatement lastStatement = statementList.get(lastIndex);
      myCanFallThrough = !hasImplicitBreak && ControlFlowUtils.statementMayCompleteNormally(lastStatement);
      myIsSimpleExit = lastIndex == 0 && isSimpleExit(lastStatement);
      myCanMergeBranch = calculateCanMergeBranches(labels);
      myHasSingleNullCase = ContainerUtil.exists(labels, SwitchUtils::isCaseNull);
      myCanCopyCaseValues = ContainerUtil.all(labels, label -> Rule.calculateCanMergeBranches(label));
      myLabels = labels;
    }

    @Override
    boolean canFallThrough() {
      return myCanFallThrough;
    }

    private static boolean calculateCanMergeBranches(PsiSwitchLabelStatement @NotNull [] labels) {
      for (PsiSwitchLabelStatement label : labels) {
        PsiCaseLabelElementList labelElementList = label.getCaseLabelElementList();
        if (labelElementList == null) continue;
        PsiCaseLabelElement[] elements = labelElementList.getElements();
        for (PsiCaseLabelElement element : elements) {
          if (element instanceof PsiPattern && JavaPsiPatternUtil.containsNamedPatternVariable(element)) {
            return false;
          }
        }
      }
      return true;
    }

    @Override
    boolean canMergeBranch() {
      return myCanMergeBranch;
    }

    @Override
    PsiSwitchLabelStatementBase[] getLabels() {
      return myLabels;
    }

    boolean canCopyCaseValues(Branch other) {
      if (!myCanCopyCaseValues) return false;
      if (!hasPattern(this.getLabels())) return true;
      if (other.getLabels().length > 1 || this.getLabels().length > 1) {
        return false;
      }
      PsiExpression myGuardExpression = myFirstLabel.getGuardExpression();
      PsiExpression otherGuardExpression = other.myFirstLabel.getGuardExpression();
      if ((myGuardExpression == null && otherGuardExpression != null) ||
          (myGuardExpression != null && otherGuardExpression == null)) {
        return false;
      }
      if (myGuardExpression != null) {
        return createFinder(new PsiElement[]{myGuardExpression}, Collections.emptyList()).isDuplicate(otherGuardExpression, true) != null;
      }
      return true;
    }

    boolean hasSingleNullCase() {
      return myHasSingleNullCase;
    }

    @Override
    boolean isSimpleExit() {
      return myIsSimpleExit;
    }

    @Nullable
    @Override
    LocalQuickFix mergeCasesFix(BranchBase<?> otherBranch) {
      if (!otherBranch.canMergeBranch()) return null;
      String switchLabelText = getSwitchLabelText();
      if (switchLabelText == null) return null;
      return myCanMergeBranch ? new MergeBranchesFix(switchLabelText) : null;
    }

    @Nullable
    @Override
    LocalQuickFix mergeWithDefaultFix(BranchBase<?> defaultBranch) {
      if (!myCanMergeBranch) {
        return null;
      }
      MergeWithDefaultBranchFix fix = new MergeWithDefaultBranchFix();
      if (!hasPattern(defaultBranch.getLabels()) && !hasPattern(this.getLabels())) return fix;
      return isNearby(defaultBranch) ? fix : null;
    }

    @Nullable
    @Override
    LocalQuickFix deleteCaseFix() {
      return myCanDeleteRedundantBranch ? new DeleteRedundantBranchFix() : null;
    }

    // 'switch' labels with comments and spaces
    @NotNull
    List<PsiElement> getBranchPrefix() {
      List<PsiElement> result = new ArrayList<>();
      for (PsiElement element = myStatements[0].getPrevSibling();
           element != null && !isLeftBrace(element) && (element instanceof PsiSwitchLabelStatement || !(element instanceof PsiStatement));
           element = element.getPrevSibling()) {
        result.add(element);
      }
      Collections.reverse(result);
      return result;
    }

    private static boolean isLeftBrace(PsiElement element) {
      return element instanceof PsiJavaToken token && JavaTokenType.LBRACE.equals(token.getTokenType());
    }

    PsiStatement[] getStatementsToDelete() {
      PsiStatement nextStatement = PsiTreeUtil.getNextSiblingOfType(myStatements[myStatements.length - 1], PsiStatement.class);
      if (isBreakWithoutLabel(nextStatement)) {
        PsiStatement[] statements = Arrays.copyOf(myStatements, myStatements.length + 1);
        statements[myStatements.length] = nextStatement; // it's the trailing 'break'
        return statements;
      }
      return myStatements;
    }

    private static boolean isSimpleExit(@Nullable PsiStatement statement) {
      if (statement instanceof PsiBreakStatement ||
          statement instanceof PsiYieldStatement ||
          statement instanceof PsiContinueStatement ||
          statement instanceof PsiThrowStatement) {
        return true;
      }
      if (statement instanceof PsiReturnStatement returnStatement) {
        return isSimpleExpression(returnStatement.getReturnValue());
      }
      return false;
    }

    private static boolean isSimpleExpression(@Nullable PsiExpression expression) {
      expression = PsiUtil.deparenthesizeExpression(expression);
      if (expression == null || expression instanceof PsiLiteralExpression) {
        return true;
      }
      if (expression instanceof PsiReferenceExpression ref) {
        PsiExpression qualifier = ref.getQualifierExpression();
        return qualifier == null || qualifier instanceof PsiQualifiedExpression;
      }
      if (expression instanceof PsiUnaryExpression unaryExpression) {
        return isSimpleExpression(unaryExpression.getOperand());
      }
      return false;
    }

    private static PsiSwitchLabelStatement[] collectLabels(@Nullable PsiStatement statement) {
      if (statement == null) return EMPTY_LABELS_ARRAY;
      List<PsiSwitchLabelStatement> labels = new ArrayList<>();
      for (PsiElement element = PsiTreeUtil.getPrevSiblingOfType(statement, PsiStatement.class);
           element instanceof PsiSwitchLabelStatement;
           element = PsiTreeUtil.getPrevSiblingOfType(element, PsiStatement.class)) {
        labels.add((PsiSwitchLabelStatement)element);
      }
      Collections.reverse(labels);
      return labels.toArray(EMPTY_LABELS_ARRAY);
    }

    private static PsiStatement[] statementsWithoutTrailingBreak(List<? extends PsiStatement> statementList) {
      // trailing 'break' is taken into account in myCanFallThrough
      int lastIndex = statementList.size() - 1;
      PsiStatement lastStatement = statementList.get(lastIndex);
      if (lastIndex > 0 && isBreakWithoutLabel(lastStatement)) {
        statementList = statementList.subList(0, lastIndex);
      }
      return statementList.toArray(PsiStatement.EMPTY_ARRAY);
    }
  }

  private static class Comments {
    private final List<String> myTexts = new ArrayList<>();
    private final List<PsiElement> myPending = new ArrayList<>();

    String[] fetchTexts() {
      String[] result = ArrayUtilRt.toStringArray(myTexts);
      myTexts.clear();
      return result;
    }

    void addFrom(PsiStatement statement) {
      // The comments followed by a switch label are attached to that switch label.
      // They're pending until we know if the next statement is a label or not.
      for (PsiElement pending : myPending) {
        TryWithIdenticalCatchesInspection.collectCommentTexts(pending, myTexts);
      }
      myPending.clear();
      TryWithIdenticalCatchesInspection.collectCommentTexts(statement, myTexts);
    }

    void addPending(PsiElement element) {
      myPending.add(element);
    }
  }

  private static class Rule extends BranchBase<PsiSwitchLabeledRuleStatement> {
    private final boolean myIsSimpleExit;
    private final boolean myCanMergeBranches;
    private final boolean myCanMergeWithDefaultBranch;

    Rule(@NotNull PsiElement context,
         @NotNull PsiSwitchLabeledRuleStatement rule,
         @NotNull PsiStatement body,
         String @NotNull [] commentTexts) {
      super(context, new PsiSwitchLabeledRuleStatement[]{rule}, new PsiStatement[]{body}, commentTexts);
      myIsSimpleExit = body instanceof PsiExpressionStatement || body instanceof PsiThrowStatement;
      myCanMergeBranches = calculateCanMergeBranches(rule);
      myCanMergeWithDefaultBranch = SwitchUtils.isCaseNull(rule);
    }

    static boolean calculateCanMergeBranches(@NotNull PsiSwitchLabelStatementBase rule) {
      PsiCaseLabelElementList labelElementList = rule.getCaseLabelElementList();
      if (labelElementList == null) return false;
      PsiCaseLabelElement[] elements = labelElementList.getElements();
      return !ContainerUtil.exists(elements,
                                   element -> element instanceof PsiPattern && (!PsiUtil.isAvailable(
                                     JavaFeature.UNNAMED_PATTERNS_AND_VARIABLES, element) ||
                                                                                JavaPsiPatternUtil.containsNamedPatternVariable(element)) ||
                                              element instanceof PsiExpression expr && ExpressionUtils.isNullLiteral(expr));
    }

    @Override
    boolean canMergeBranch() {
      return myCanMergeBranches;
    }

    @Override
    PsiSwitchLabelStatementBase[] getLabels() {
      return new PsiSwitchLabeledRuleStatement[]{myFirstLabel};
    }

    @Override
    boolean isSimpleExit() {
      return myIsSimpleExit;
    }

    @Override
    boolean canFallThrough() {
      return false;
    }

    @Nullable
    @Override
    LocalQuickFix mergeCasesFix(BranchBase<?> otherBranch) {
      if (!otherBranch.canMergeBranch()) return null;
      String switchLabelText = getSwitchLabelText();
      if (switchLabelText == null) return null;
      return myCanMergeBranches ? new MergeRulesFix(switchLabelText) : null;
    }

    @Nullable
    @Override
    LocalQuickFix mergeWithDefaultFix(BranchBase<?> defaultBranch) {
      return myCanMergeWithDefaultBranch ? new MergeWithDefaultRuleFix() : null;
    }

    @Nullable
    @Override
    LocalQuickFix deleteCaseFix() {
      return myCanDeleteRedundantBranch ? new DeleteRedundantRuleFix() : null;
    }
  }

  private static class MergeRulesFix extends PsiUpdateModCommandQuickFix {
    private final @NotNull String mySwitchLabelText;

    MergeRulesFix(@NotNull String switchLabelText) {
      mySwitchLabelText = switchLabelText;
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getFamilyName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.merge.fix.family.name");
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.merge.fix.name", mySwitchLabelText);
    }

    @Override
    protected void applyFix(@NotNull Project project, @NotNull PsiElement element, @NotNull ModPsiUpdater updater) {
      RuleFixContext context = new RuleFixContext();
      if (context.prepare(element, rule -> mySwitchLabelText.equals(rule.getSwitchLabelText()))) {
        context.copyCaseValues(false);
        context.deleteRedundantComments();
        context.deleteRule();
      }
    }
  }

  private static class DeleteRedundantRuleFix extends PsiUpdateModCommandQuickFix {

    @Nullable
    private final SmartPsiElementPointer<PsiSwitchLabelStatementBase> mergeWith;

    private DeleteRedundantRuleFix(@Nullable SmartPsiElementPointer<PsiSwitchLabelStatementBase> with) {
      mergeWith = with;
    }

    private DeleteRedundantRuleFix() {
      this(null);
    }


    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.delete.fix.name");
    }

    @Override
    public @Nls(capitalization = Nls.Capitalization.Sentence) @NotNull String getFamilyName() {
      return JavaBundle.message("inspection.duplicate.branches.in.switch.delete.fix.family.name");
    }

    @Override
    protected void applyFix(@NotNull Project project, @NotNull PsiElement element, @NotNull ModPsiUpdater updater) {
      RuleFixContext context = new RuleFixContext();
      PsiSwitchLabelStatementBase ruleMergeWith = null;
      if (mergeWith != null) {
        PsiSwitchLabelStatementBase originalMergeWith = mergeWith.getElement();
        ruleMergeWith = PsiTreeUtil.findSameElementInCopy(originalMergeWith, element.getContainingFile());
      }
      PsiSwitchLabelStatementBase finalRuleMergeWith = ruleMergeWith;
      if (context.prepare(element, rule -> rule.isDefault() ||
                                           finalRuleMergeWith != null && finalRuleMergeWith == rule.myFirstLabel)) {
        context.deleteRedundantComments();
        context.deleteRule();
      }
    }
  }

  private static class RuleFixContext {
    private Rule myRuleToDelete;
    private Rule myRuleToMergeWith;
    private Set<String> myCommentsToMergeWith;

    boolean prepare(PsiElement startElement, Predicate<? super Rule> shouldMergeWith) {
      if (startElement != null) {
        PsiSwitchLabeledRuleStatement ruleStatement = PsiTreeUtil.getParentOfType(startElement, PsiSwitchLabeledRuleStatement.class);
        if (ruleStatement != null) {
          PsiSwitchBlock switchBlock = ruleStatement.getEnclosingSwitchBlock();
          if (switchBlock != null) {
            List<Rule> candidateRules = null;
            for (List<Rule> rules : collectProbablySimilarRules(switchBlock)) {
              myRuleToDelete = ContainerUtil.find(rules, r -> r.myFirstLabel == ruleStatement);
              if (myRuleToDelete != null) {
                candidateRules = rules;
                break;
              }
            }
            if (candidateRules == null) {
              return false;
            }
            for (Rule rule : candidateRules) {
              if (shouldMergeWith.test(rule)) {
                myRuleToMergeWith = rule;
                break;
              }
            }
            if (myRuleToMergeWith == null) {
              return false;
            }
          }
        }
      }
      if (myRuleToMergeWith == null) return false;
      myCommentsToMergeWith = Set.of(myRuleToMergeWith.myCommentTexts);
      return true;
    }

    void deleteRedundantComments() {
      List<PsiElement> redundantComments = new ArrayList<>();

      List<PsiElement> mightBeRedundantComments = new ArrayList<>();
      for (PsiElement element = myRuleToDelete.myFirstLabel.getNextSibling(); element != null; element = element.getNextSibling()) {
        if (element instanceof PsiWhiteSpace whiteSpace) {
          if (whiteSpace.textContains('\n')) {
            redundantComments.addAll(mightBeRedundantComments);
            break;
          }
        }
        else if (element instanceof PsiComment comment) {
          if (isRedundantComment(myCommentsToMergeWith, comment)) {
            mightBeRedundantComments.add(comment);
          }
        }
      }

      mightBeRedundantComments.clear();
      for (PsiElement element = myRuleToDelete.myFirstLabel.getPrevSibling(); element != null; element = element.getPrevSibling()) {
        if (element instanceof PsiWhiteSpace whiteSpace) {
          if (whiteSpace.textContains('\n')) {
            redundantComments.addAll(mightBeRedundantComments);
            mightBeRedundantComments.clear();
          }
          continue;
        }
        else if (element instanceof PsiComment comment) {
          if (isRedundantComment(myCommentsToMergeWith, comment)) {
            mightBeRedundantComments.add(comment);
            continue;
          }
        }
        break;
      }
      redundantComments.forEach(PsiElement::delete);
    }

    @Nullable PsiCaseLabelElementList getCaseLabelElementList(@NotNull PsiSwitchLabeledRuleStatement ruleStatement) {
      if (ruleStatement.isDefaultCase()) {
        PsiElementFactory factory = PsiElementFactory.getInstance(ruleStatement.getProject());
        PsiSwitchLabeledRuleStatement labelStatement =
          (PsiSwitchLabeledRuleStatement)factory.createStatementFromText("case default->{}", null);
        PsiStatement body = ruleStatement.getBody();
        if (body != null) {
          Objects.requireNonNull(labelStatement.getBody()).replace(body);
        }
        PsiSwitchLabeledRuleStatement newLabelStatement = (PsiSwitchLabeledRuleStatement)ruleStatement.replace(labelStatement);
        return newLabelStatement.getCaseLabelElementList();
      }
      return ruleStatement.getCaseLabelElementList();
    }

    void copyCaseValues(boolean mergeWithDefault) {
      @Nullable PsiCaseLabelElementList caseValuesToMergeWith = getCaseLabelElementList(myRuleToMergeWith.myFirstLabel);
      @Nullable PsiCaseLabelElementList caseValuesToDelete = getCaseLabelElementList(myRuleToDelete.myFirstLabel);
      DuplicateBranchesInSwitchInspection.copyCaseValues(caseValuesToDelete, caseValuesToMergeWith, mergeWithDefault);
    }

    void deleteRule() {
      CommentTracker tracker = new CommentTracker();
      PsiTreeUtil.processElements(myRuleToDelete.myFirstLabel, child -> {
        if (isRedundantComment(myCommentsToMergeWith, child)) {
          tracker.markUnchanged(child);
        }
        return true;
      });

      tracker.deleteAndRestoreComments(myRuleToDelete.myFirstLabel);
    }
  }

  static void copyCaseValues(@Nullable PsiCaseLabelElementList from, @Nullable PsiCaseLabelElementList to, boolean mergeWithDefault) {
    if (from == null || to == null) return;
    for (PsiCaseLabelElement caseValue : from.getElements()) {
      if (mergeWithDefault) {
        to.addBefore(caseValue, to.getFirstChild());
      }
      else {
        to.addAfter(caseValue, to.getLastChild());
      }
    }
  }

  private enum LevelType {WARN, NO, INFO}
}