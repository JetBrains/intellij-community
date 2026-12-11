// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInspection;

import com.intellij.JavaTestUtil;
import com.intellij.codeHighlighting.HighlightDisplayLevel;
import com.intellij.codeInsight.JavaProjectCodeInsightSettings;
import com.intellij.codeInsight.daemon.HighlightDisplayKey;
import com.intellij.codeInspection.CastCanBeReplacedWithVariableInspection;
import com.intellij.codeInspection.CharsetObjectCanBeUsedInspection;
import com.intellij.codeInspection.DeconstructionCanBeUsedInspection;
import com.intellij.codeInspection.ForEachWithRecordPatternCanBeUsedInspection;
import com.intellij.codeInspection.InspectionEP;
import com.intellij.codeInspection.InspectionProfileEntry;
import com.intellij.codeInspection.PatternVariableCanBeUsedInspection;
import com.intellij.codeInspection.RedundantCompareCallInspection;
import com.intellij.codeInspection.StaticImportCanBeUsedInspection;
import com.intellij.codeInspection.VariableTypeCanBeExplicitInspection;
import com.intellij.codeInspection.accessStaticViaInstance.AccessStaticViaInstance;
import com.intellij.codeInspection.classCanBeRecord.ClassCanBeRecordInspection;
import com.intellij.codeInspection.duplicateThrows.DuplicateThrowsInspection;
import com.intellij.codeInspection.ex.GlobalInspectionContextBase;
import com.intellij.codeInspection.ex.InspectionToolRegistrar;
import com.intellij.codeInspection.ex.InspectionToolWrapper;
import com.intellij.codeInspection.localCanBeFinal.LocalCanBeFinal;
import com.intellij.codeInspection.miscGenerics.RedundantArrayForVarargsCallInspection;
import com.intellij.codeInspection.miscGenerics.RedundantTypeArgsInspection;
import com.intellij.codeInspection.redundantCast.RedundantCastInspection;
import com.intellij.execution.junit.codeInspection.JUnitAssertEqualsMayBeAssertSameInspection;
import com.intellij.execution.junit.codeInspection.JUnitAssertEqualsOnArrayInspection;
import com.intellij.execution.junit.codeInspection.MultipleExceptionsDeclaredOnTestMethodInspection;
import com.intellij.execution.junit.codeInspection.UseOfObsoleteAssertInspection;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Pair;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ReflectionUtil;
import com.siyeh.ig.assignment.IncrementDecrementUsedAsExpressionInspection;
import com.siyeh.ig.assignment.ReplaceAssignmentWithOperatorAssignmentInspection;
import com.siyeh.ig.bugs.InnerClassReferencedViaSubclassInspection;
import com.siyeh.ig.bugs.StaticCallOnSubclassInspection;
import com.siyeh.ig.bugs.StaticFieldReferenceOnSubclassInspection;
import com.siyeh.ig.bugs.UseOfPropertiesAsHashtableInspection;
import com.siyeh.ig.classlayout.FinalMethodInFinalClassInspection;
import com.siyeh.ig.classlayout.ProtectedMemberInFinalClassInspection;
import com.siyeh.ig.classlayout.UtilityClassCanBeEnumInspection;
import com.siyeh.ig.controlflow.BooleanExpressionMayBeConditionalInspection;
import com.siyeh.ig.controlflow.ConditionalExpressionWithIdenticalBranchesInspection;
import com.siyeh.ig.controlflow.ConfusingElseInspection;
import com.siyeh.ig.controlflow.ConstantConditionalExpressionInspection;
import com.siyeh.ig.controlflow.DefaultNotLastCaseInSwitchInspection;
import com.siyeh.ig.controlflow.DoubleNegationInspection;
import com.siyeh.ig.controlflow.ForLoopReplaceableByWhileInspection;
import com.siyeh.ig.controlflow.NegatedConditionalExpressionInspection;
import com.siyeh.ig.controlflow.NegatedEqualityExpressionInspection;
import com.siyeh.ig.controlflow.PointlessBooleanExpressionInspection;
import com.siyeh.ig.controlflow.PointlessNullCheckInspection;
import com.siyeh.ig.controlflow.SimplifiableBooleanExpressionInspection;
import com.siyeh.ig.controlflow.SimplifiableConditionalExpressionInspection;
import com.siyeh.ig.controlflow.SimplifiableEqualsExpressionInspection;
import com.siyeh.ig.controlflow.TrivialIfInspection;
import com.siyeh.ig.controlflow.UnnecessaryLabelOnBreakStatementInspection;
import com.siyeh.ig.controlflow.UnnecessaryReturnInspection;
import com.siyeh.ig.dataflow.ConstantValueVariableUseInspection;
import com.siyeh.ig.errorhandling.EmptyFinallyBlockInspection;
import com.siyeh.ig.errorhandling.UnnecessaryInitCauseInspection;
import com.siyeh.ig.finalization.FinalizeNotProtectedInspection;
import com.siyeh.ig.imports.JavaLangImportInspection;
import com.siyeh.ig.imports.SamePackageImportInspection;
import com.siyeh.ig.inheritance.MissingOverrideAnnotationInspection;
import com.siyeh.ig.inheritance.NonProtectedConstructorInAbstractClassInspection;
import com.siyeh.ig.inheritance.TypeParameterExtendsFinalClassInspection;
import com.siyeh.ig.initialization.DoubleBraceInitializationInspection;
import com.siyeh.ig.internationalization.ImplicitDefaultCharsetUsageInspection;
import com.siyeh.ig.javadoc.HtmlTagCanBeJavadocTagInspection;
import com.siyeh.ig.javadoc.MissingDeprecatedAnnotationInspection;
import com.siyeh.ig.javadoc.UnnecessaryInheritDocInspection;
import com.siyeh.ig.javadoc.UnnecessaryJavaDocLinkInspection;
import com.siyeh.ig.memory.UnnecessaryEmptyArrayUsageInspection;
import com.siyeh.ig.migration.BigDecimalLegacyMethodInspection;
import com.siyeh.ig.migration.CollectionsFieldAccessReplaceableByMethodCallInspection;
import com.siyeh.ig.migration.EnumerationCanBeIterationInspection;
import com.siyeh.ig.migration.EqualsReplaceableByObjectsCallInspection;
import com.siyeh.ig.numeric.CachedNumberConstructorCallInspection;
import com.siyeh.ig.numeric.ConfusingFloatingPointLiteralInspection;
import com.siyeh.ig.numeric.ConstantMathCallInspection;
import com.siyeh.ig.numeric.DoubleLiteralMayBeFloatLiteralInspection;
import com.siyeh.ig.numeric.IntLiteralMayBeLongLiteralInspection;
import com.siyeh.ig.numeric.IntegerMultiplicationImplicitCastToLongInspection;
import com.siyeh.ig.numeric.LongLiteralsEndingWithLowercaseLInspection;
import com.siyeh.ig.numeric.PointlessArithmeticExpressionInspection;
import com.siyeh.ig.numeric.UnnecessaryExplicitNumericCastInspection;
import com.siyeh.ig.numeric.UnpredictableBigDecimalConstructorCallInspection;
import com.siyeh.ig.performance.ArraysAsListWithZeroOrOneArgumentInspection;
import com.siyeh.ig.performance.BooleanConstructorInspection;
import com.siyeh.ig.performance.BoxingBoxedValueInspection;
import com.siyeh.ig.performance.CallToSimpleGetterInClassInspection;
import com.siyeh.ig.performance.CallToSimpleSetterInClassInspection;
import com.siyeh.ig.performance.IfStatementMissingBreakInLoopInspection;
import com.siyeh.ig.performance.LengthOneStringInIndexOfInspection;
import com.siyeh.ig.performance.LengthOneStringsInConcatenationInspection;
import com.siyeh.ig.performance.ManualArrayCopyInspection;
import com.siyeh.ig.performance.ManualArrayToCollectionCopyInspection;
import com.siyeh.ig.performance.RandomDoubleForRandomIntegerInspection;
import com.siyeh.ig.performance.RedundantStringFormatCallInspection;
import com.siyeh.ig.performance.TailRecursionInspection;
import com.siyeh.ig.performance.TrivialStringConcatenationInspection;
import com.siyeh.ig.performance.UnnecessaryTemporaryOnConversionFromStringInspection;
import com.siyeh.ig.performance.UnnecessaryTemporaryOnConversionToStringInspection;
import com.siyeh.ig.redundancy.OnlyOneElementUsedInspection;
import com.siyeh.ig.redundancy.RedundantClassCallInspection;
import com.siyeh.ig.redundancy.RedundantCollectionOperationInspection;
import com.siyeh.ig.redundancy.RedundantEmbeddedExpressionInspection;
import com.siyeh.ig.redundancy.RedundantJavaTimeOperationsInspection;
import com.siyeh.ig.redundancy.RedundantLengthCheckInspection;
import com.siyeh.ig.redundancy.RedundantStringOperationInspection;
import com.siyeh.ig.redundancy.UnnecessaryStringEscapeInspection;
import com.siyeh.ig.redundancy.UnusedLabelInspection;
import com.siyeh.ig.serialization.ComparatorNotSerializableInspection;
import com.siyeh.ig.serialization.TransientFieldInNonSerializableClassInspection;
import com.siyeh.ig.style.CStyleArrayDeclarationInspection;
import com.siyeh.ig.style.CallToStringConcatCanBeReplacedByOperatorInspection;
import com.siyeh.ig.style.ConstantOnWrongSideOfComparisonInspection;
import com.siyeh.ig.style.ControlFlowStatementWithoutBracesInspection;
import com.siyeh.ig.style.EqualsCalledOnEnumConstantInspection;
import com.siyeh.ig.style.EscapedSpaceInspection;
import com.siyeh.ig.style.ExtendsObjectInspection;
import com.siyeh.ig.style.FieldMayBeFinalInspection;
import com.siyeh.ig.style.ListIndexOfReplaceableByContainsInspection;
import com.siyeh.ig.style.LiteralAsArgToStringEqualsInspection;
import com.siyeh.ig.style.MissortedModifiersInspection;
import com.siyeh.ig.style.RedundantFieldInitializationInspection;
import com.siyeh.ig.style.RedundantImplementsInspection;
import com.siyeh.ig.style.SimplifiableAnnotationInspection;
import com.siyeh.ig.style.SimplifiableIfStatementInspection;
import com.siyeh.ig.style.SingleStatementInBlockInspection;
import com.siyeh.ig.style.StringBufferReplaceableByStringInspection;
import com.siyeh.ig.style.UnclearBinaryExpressionInspection;
import com.siyeh.ig.style.UnnecessarilyQualifiedInnerClassAccessInspection;
import com.siyeh.ig.style.UnnecessarilyQualifiedStaticUsageInspection;
import com.siyeh.ig.style.UnnecessarilyQualifiedStaticallyImportedElementInspection;
import com.siyeh.ig.style.UnnecessaryBlockStatementInspection;
import com.siyeh.ig.style.UnnecessaryCallToStringValueOfInspection;
import com.siyeh.ig.style.UnnecessaryConstantArrayCreationExpressionInspection;
import com.siyeh.ig.style.UnnecessaryFinalOnLocalVariableOrParameterInspection;
import com.siyeh.ig.style.UnnecessaryFullyQualifiedNameInspection;
import com.siyeh.ig.style.UnnecessaryModifierInspection;
import com.siyeh.ig.style.UnnecessaryParenthesesInspection;
import com.siyeh.ig.style.UnnecessaryQualifierForThisInspection;
import com.siyeh.ig.style.UnnecessarySemicolonInspection;
import com.siyeh.ig.style.UnnecessarySuperConstructorInspection;
import com.siyeh.ig.style.UnnecessarySuperQualifierInspection;
import com.siyeh.ig.style.UnnecessaryThisInspection;
import com.siyeh.ig.style.UnnecessaryToStringCallInspection;
import com.siyeh.ig.style.UnqualifiedFieldAccessInspection;
import com.siyeh.ig.style.UnqualifiedInnerClassAccessInspection;
import com.siyeh.ig.style.UnqualifiedMethodAccessInspection;
import com.siyeh.ig.style.UnqualifiedStaticUsageInspection;
import com.siyeh.ig.testFrameworks.SimplifiableAssertionInspection;
import com.siyeh.ig.visibility.AmbiguousFieldAccessInspection;
import com.siyeh.ig.visibility.AmbiguousMethodCallInspection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Checks that {@link GlobalInspectionContextBase#cleanupElementsInCopy} applies the fix of every cleanup inspection for Java.
 */
@TestApplication
public final class CleanupElementsInCopyTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST_WITH_LATEST_JDK);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  private sealed interface CleanupCase permits FixCase, NotModCommand {}

  /**
   * @param setup prepares the project for the inspection, for example, adds library stubs or sets the language level
   */
  private record FixCase(String before, String after, Consumer<LightJavaCodeInsightTestFixture> setup) implements CleanupCase {
    FixCase(String before, String after) {
      this(before, after, fixture -> {});
    }
  }

  /**
   * The fix of the inspection is not a {@link ModCommandQuickFix}, so the cleanup in a copy skips it.
   */
  private record NotModCommand() implements CleanupCase {}

  private static final Map<Class<? extends InspectionProfileEntry>, CleanupCase> CASES = Map.<Class<? extends InspectionProfileEntry>, CleanupCase>ofEntries(
    entry(UnnecessaryThisInspection.class, new FixCase(
      testData("/codeInsight/daemonCodeAnalyzer/unnecessaryThis/beforeComments.java"),
      testData("/codeInsight/daemonCodeAnalyzer/unnecessaryThis/afterComments.java"))),
    entry(DoubleNegationInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/controlflow/double_negation/DoubleDoubleNegation.java"),
      testData("/ig/com/siyeh/igfixes/controlflow/double_negation/DoubleDoubleNegation.after.java"))),
    entry(FinalMethodInFinalClassInspection.class, new FixCase(
      """
        final class Test {
          public final void foo() {}
        }
        """,
      """
        final class Test {
          public void foo() {}
        }
        """)),
    entry(CastCanBeReplacedWithVariableInspection.class, new FixCase(
      testData("/inspection/castCanBeReplacedWithVariable/beforeSimple.java"),
      testData("/inspection/castCanBeReplacedWithVariable/afterSimple.java"))),
    entry(CharsetObjectCanBeUsedInspection.class, new FixCase(
      testData("/inspection/charsetObjectCanBeUsed/beforeNameCall.java"),
      testData("/inspection/charsetObjectCanBeUsed/afterNameCall.java"))),
    entry(DeconstructionCanBeUsedInspection.class, new FixCase(
      testData("/inspection/deconstructionCanBeUsed/beforeSimple.java"),
      testData("/inspection/deconstructionCanBeUsed/afterSimple.java"))),
    entry(ForEachWithRecordPatternCanBeUsedInspection.class, new FixCase(
      """
        import java.util.List;
        class Test {
          record Point(int x, int y) {}
          void foo(List<Point> list) {
            for (Point point : list) {
              System.out.println(point.x());
              System.out.println(point.y());
            }
          }
        }
        """,
      """
        import java.util.List;
        class Test {
          record Point(int x, int y) {}
          void foo(List<Point> list) {
              for (Point(int x, int y) : list) {
                  System.out.println(x);
                  System.out.println(y);
              }
          }
        }
        """,
      CleanupElementsInCopyTest::setLanguageLevelX)),
    entry(PatternVariableCanBeUsedInspection.class, new FixCase(
      testData("/inspection/patternVariableCanBeUsed/beforeIfReturn.java"),
      testData("/inspection/patternVariableCanBeUsed/afterIfReturn.java"))),
    entry(RedundantCompareCallInspection.class, new FixCase(
      """
        class Test {
          boolean foo(int a, int b) {
            return Integer.compare(a, b) > 0;
          }
        }
        """,
      """
        class Test {
          boolean foo(int a, int b) {
            return a > b;
          }
        }
        """)),
    entry(StaticImportCanBeUsedInspection.class, new FixCase(
      """
        import java.util.Arrays;

        class Test {
          void foo(String[] a) {
            Arrays.sort(a);
          }
        }
        """,
      """
        import static java.util.Arrays.sort;

        class Test {
          void foo(String[] a) {
            sort(a);
          }
        }
        """,
      CleanupElementsInCopyTest::addArraysToAutoStaticImports)),
    entry(VariableTypeCanBeExplicitInspection.class, new FixCase(
      """
        class Test {
          void foo() {
            var s = "a";
          }
        }
        """,
      """
        class Test {
          void foo() {
              String s = "a";
          }
        }
        """)),
    entry(AccessStaticViaInstance.class, new FixCase(
      """
        class Test {
            static void foo() {}
            void bar(Test t) {
                t.foo();
            }
        }
        """,
      """
        class Test {
            static void foo() {}
            void bar(Test t) {
                foo();
            }
        }
        """)),
    entry(ClassCanBeRecordInspection.class, new NotModCommand()),
    entry(DuplicateThrowsInspection.class, new FixCase(
      testData("/inspection/duplicateThrows/quickFix/beforeSimple.java"),
      testData("/inspection/duplicateThrows/quickFix/afterSimple.java"))),
    entry(LocalCanBeFinal.class, new FixCase(
      """
        class Test {
          void foo() {
            int x = 1;
            System.out.println(x);
          }
        }
        """,
      """
        class Test {
          void foo() {
            final int x = 1;
            System.out.println(x);
          }
        }
        """)),
    entry(RedundantArrayForVarargsCallInspection.class, new FixCase(
      """
        class Test {
          static void foo(String... a) {}

          void bar() {
            foo(new String[]{"a", "b"});
          }
        }
        """,
      """
        class Test {
          static void foo(String... a) {}

          void bar() {
            foo("a", "b");
          }
        }
        """)),
    entry(RedundantTypeArgsInspection.class, new FixCase(
      """
        import java.util.Collections;
        import java.util.List;

        class Test {
          List<String> foo() {
            return Collections.<String>emptyList();
          }
        }
        """,
      """
        import java.util.Collections;
        import java.util.List;

        class Test {
          List<String> foo() {
            return Collections.emptyList();
          }
        }
        """)),
    entry(RedundantCastInspection.class, new FixCase(
      """
        class Test {
          String foo(String s) {
            return (String)s;
          }
        }
        """,
      """
        class Test {
          String foo(String s) {
            return s;
          }
        }
        """)),
    entry(JUnitAssertEqualsMayBeAssertSameInspection.class, new FixCase(
      """
        import org.junit.Assert;
        class MyTest {
          static final class A {}
          void foo(A a, A b) {
            Assert.assertEquals(a, b);
          }
        }
        """,
      """
        import org.junit.Assert;
        class MyTest {
          static final class A {}
          void foo(A a, A b) {
            Assert.assertSame(a, b);
          }
        }
        """,
      CleanupElementsInCopyTest::addJUnit4Stubs)),
    entry(JUnitAssertEqualsOnArrayInspection.class, new FixCase(
      """
        import org.junit.Assert;
        class MyTest {
          void foo(int[] a, int[] b) {
            Assert.assertEquals(a, b);
          }
        }
        """,
      """
        import org.junit.Assert;
        class MyTest {
          void foo(int[] a, int[] b) {
            Assert.assertArrayEquals(a, b);
          }
        }
        """,
      CleanupElementsInCopyTest::addJUnit4Stubs)),
    entry(MultipleExceptionsDeclaredOnTestMethodInspection.class, new FixCase(
      """
        public class Test {
          @org.junit.Test
          public void foo() throws java.io.IOException, InterruptedException {}
        }
        """,
      """
        public class Test {
          @org.junit.Test
          public void foo() throws Exception {}
        }
        """,
      CleanupElementsInCopyTest::addJUnit4Stubs)),
    entry(UseOfObsoleteAssertInspection.class, new FixCase(
      """
        import junit.framework.Assert;

        class MyTest {
          void foo(int s) {
            Assert.assertEquals(1, s);
          }
        }
        """,
      """
        import org.junit.Assert;

        class MyTest {
          void foo(int s) {
            Assert.assertEquals(1, s);
          }
        }
        """,
      CleanupElementsInCopyTest::addObsoleteJUnitStubs)),
    entry(IncrementDecrementUsedAsExpressionInspection.class, new FixCase(
      """
        class Test {
            void foo(int i) {
                int j = i++;
            }
        }
        """,
      """
        class Test {
            void foo(int i) {
                int j = i;
                i++;
            }
        }
        """)),
    entry(ReplaceAssignmentWithOperatorAssignmentInspection.class, new FixCase(
      """
        class Test {
          void foo(int i) {
            i = i + 1;
          }
        }
        """,
      """
        class Test {
          void foo(int i) {
              i += 1;
          }
        }
        """)),
    entry(InnerClassReferencedViaSubclassInspection.class, new FixCase(
      """
        class Base {
          static class Inner {}
        }

        class Derived extends Base {}

        class Test {
          Derived.Inner inner;
        }
        """,
      """
        class Base {
          static class Inner {}
        }

        class Derived extends Base {}

        class Test {
          Base.Inner inner;
        }
        """)),
    entry(StaticCallOnSubclassInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/bugs/staticCallOnSubclass/preserveTypeArgs.java"),
      testData("/ig/com/siyeh/igfixes/bugs/staticCallOnSubclass/preserveTypeArgs.after.java"))),
    entry(StaticFieldReferenceOnSubclassInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/bugs/staticFieldRefOnSubclass/preserveComments.java"),
      testData("/ig/com/siyeh/igfixes/bugs/staticFieldRefOnSubclass/preserveComments.after.java"))),
    entry(UseOfPropertiesAsHashtableInspection.class, new FixCase(
      """
        import java.util.Properties;
        class Test {
            void foo(Properties p) {
                p.put("a", "b");
            }
        }
        """,
      """
        import java.util.Properties;
        class Test {
            void foo(Properties p) {
                p.setProperty("a", "b");
            }
        }
        """)),
    entry(ProtectedMemberInFinalClassInspection.class, new FixCase(
      """
        final class Test {
          protected void foo() {}
        }
        """,
      """
        final class Test {
          private void foo() {}
        }
        """)),
    entry(UtilityClassCanBeEnumInspection.class, new FixCase(
      """
        class Test {
            private Test() {}
            static void foo() {}
        }
        """,
      """
        enum Test {
            ;

            static void foo() {}
        }
        """)),
    entry(BooleanExpressionMayBeConditionalInspection.class, new FixCase(
      """
        class Test {
          boolean foo(boolean a, boolean b, boolean c) {
            return a && b || !a && c;
          }
        }
        """,
      """
        class Test {
          boolean foo(boolean a, boolean b, boolean c) {
            return a ? b : c;
          }
        }
        """)),
    entry(ConditionalExpressionWithIdenticalBranchesInspection.class, new FixCase(
      """
        class Test {
          int foo(boolean a) {
            return a ? 1 : 1;
          }
        }
        """,
      """
        class Test {
          int foo(boolean a) {
            return 1;
          }
        }
        """)),
    entry(ConfusingElseInspection.class, new FixCase(
      """
        class Test {
          int foo(boolean a) {
            if (a) {
              return 1;
            }
            else {
              System.out.println();
            }
            return 2;
          }
        }
        """,
      """
        class Test {
          int foo(boolean a) {
            if (a) {
              return 1;
            }
              System.out.println();
              return 2;
          }
        }
        """)),
    entry(ConstantConditionalExpressionInspection.class, new FixCase(
      """
        class Test {
          int foo() {
            return true ? 1 : 2;
          }
        }
        """,
      """
        class Test {
          int foo() {
            return 1;
          }
        }
        """)),
    entry(DefaultNotLastCaseInSwitchInspection.class, new FixCase(
      """
        class Test {
            void foo(int i) {
                switch (i) {
                    default -> System.out.println();
                    case 1 -> System.out.println(1);
                }
            }
        }
        """,
      """
        class Test {
            void foo(int i) {
                switch (i) {
                    case 1 -> System.out.println(1);
                    default -> System.out.println();
                }
            }
        }
        """)),
    entry(ForLoopReplaceableByWhileInspection.class, new FixCase(
      """
        class Test {
            void foo(int i) {
                for (; i < 10; ) {
                    i++;
                }
            }
        }
        """,
      """
        class Test {
            void foo(int i) {
                while (i < 10) {
                    i++;
                }
            }
        }
        """)),
    entry(NegatedConditionalExpressionInspection.class, new FixCase(
      """
        class Test {
          boolean foo(boolean a, boolean b, boolean c) {
            return !(a ? b : c);
          }
        }
        """,
      """
        class Test {
          boolean foo(boolean a, boolean b, boolean c) {
            return a ? !b : !c;
          }
        }
        """)),
    entry(NegatedEqualityExpressionInspection.class, new FixCase(
      """
        class Test {
          boolean foo(int a, int b) {
            return !(a == b);
          }
        }
        """,
      """
        class Test {
          boolean foo(int a, int b) {
            return a != b;
          }
        }
        """)),
    entry(PointlessBooleanExpressionInspection.class, new FixCase(
      """
        class Test {
          boolean foo(boolean a) {
            return a && true;
          }
        }
        """,
      """
        class Test {
          boolean foo(boolean a) {
            return a;
          }
        }
        """)),
    entry(PointlessNullCheckInspection.class, new FixCase(
      """
        class Test {
            boolean foo(String str) {
                return str != null && "foo".equals(str);
            }
        }
        """,
      """
        class Test {
            boolean foo(String str) {
                return "foo".equals(str);
            }
        }
        """)),
    entry(SimplifiableBooleanExpressionInspection.class, new FixCase(
      """
        class Test {
          boolean foo(boolean a, boolean b) {
            return !(a ^ b);
          }
        }
        """,
      """
        class Test {
          boolean foo(boolean a, boolean b) {
            return a == b;
          }
        }
        """)),
    entry(SimplifiableConditionalExpressionInspection.class, new FixCase(
      """
        class Test {
          boolean foo(boolean a, boolean b) {
            return a ? true : b;
          }
        }
        """,
      """
        class Test {
          boolean foo(boolean a, boolean b) {
            return a || b;
          }
        }
        """)),
    entry(SimplifiableEqualsExpressionInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/controlflow/simplifiable_equals_expression/Normal.java"),
      testData("/ig/com/siyeh/igfixes/controlflow/simplifiable_equals_expression/Normal.after.java"))),
    entry(TrivialIfInspection.class, new FixCase(
      """
        class Test {
            boolean foo(boolean a) {
                if (a) {
                    return true;
                }
                else {
                    return false;
                }
            }
        }
        """,
      """
        class Test {
            boolean foo(boolean a) {
                return a;
            }
        }
        """)),
    entry(UnnecessaryLabelOnBreakStatementInspection.class, new FixCase( // CHECK: PSI delete of the label may leave "break ;" or whitespace
      """
        class Test {
          void foo() {
            label:
            for (int i = 0; i < 10; i++) {
              break label;
            }
          }
        }
        """,
      """
        class Test {
          void foo() {
            label:
            for (int i = 0; i < 10; i++) {
              break;
            }
          }
        }
        """)),
    entry(UnnecessaryReturnInspection.class, new FixCase(
      """
        class Test {
          void foo() {
            System.out.println();
            return;
          }
        }
        """,
      """
        class Test {
          void foo() {
            System.out.println();
          }
        }
        """)),
    entry(ConstantValueVariableUseInspection.class, new FixCase(
      """
        class Test {
          void foo(int a) {
            if (a == 1) {
              System.out.println(a);
            }
          }
        }
        """,
      """
        class Test {
          void foo(int a) {
            if (a == 1) {
              System.out.println(1);
            }
          }
        }
        """)),
    entry(EmptyFinallyBlockInspection.class, new FixCase(
      """
        class Test {
            void foo() {
                try {
                    System.out.println();
                }
                finally {
                }
            }
        }
        """,
      """
        class Test {
            void foo() {
                System.out.println();
            }
        }
        """)),
    entry(UnnecessaryInitCauseInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/errorhandling/unnecessary_init_cause/Simple.java"),
      testData("/ig/com/siyeh/igfixes/errorhandling/unnecessary_init_cause/Simple.after.java"))),
    entry(FinalizeNotProtectedInspection.class, new FixCase(
      """
        class Test {
          void finalize() {}
        }
        """,
      """
        class Test {
          protected void finalize() {}
        }
        """)),
    entry(JavaLangImportInspection.class, new FixCase(
      """
        import java.lang.String;

        class Test {
          String s;
        }
        """,
      """
        class Test {
          String s;
        }
        """)),
    entry(SamePackageImportInspection.class, new FixCase(
      """
        package p;
        import p.*;
        class Test {
        }
        """,
      """
        package p;

        class Test {
        }
        """)),
    entry(MissingOverrideAnnotationInspection.class, new FixCase( // CHECK: annotation placement (own line) depends on the code style
      """
        class Base {
          void foo() {}
        }

        class Test extends Base {
          void foo() {}
        }
        """,
      """
        class Base {
          void foo() {}
        }

        class Test extends Base {
          @Override
          void foo() {}
        }
        """)),
    entry(NonProtectedConstructorInAbstractClassInspection.class, new FixCase(
      """
        abstract class Test {
          public Test() {}
        }
        """,
      """
        abstract class Test {
          protected Test() {}
        }
        """)),
    entry(TypeParameterExtendsFinalClassInspection.class, new FixCase(
      """
        class Test {
          java.util.List<? extends String> list;
        }
        """,
      """
        class Test {
          java.util.List<String> list;
        }
        """)),
    entry(DoubleBraceInitializationInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/initialization/double_brace_initialization/Field.java"),
      testData("/ig/com/siyeh/igfixes/initialization/double_brace_initialization/Field.after.java"))),
    entry(ImplicitDefaultCharsetUsageInspection.class, new FixCase(
      """
        class Test {
            byte[] foo(String s) {
                return s.getBytes();
            }
        }
        """,
      """
        import java.nio.charset.StandardCharsets;

        class Test {
            byte[] foo(String s) {
                return s.getBytes(StandardCharsets.UTF_8);
            }
        }
        """)),
    entry(HtmlTagCanBeJavadocTagInspection.class, new FixCase(
      """
        class Test {
          /**
           * <code>foo</code>
           */
          void foo() {}
        }
        """,
      """
        class Test {
          /**
           * {@code foo}
           */
          void foo() {}
        }
        """)),
    entry(MissingDeprecatedAnnotationInspection.class, new FixCase(
      """
        class Test {
          /**
           * @deprecated
           */
          void foo() {}
        }
        """,
      """
        class Test {
          /**
           * @deprecated
           */
          @Deprecated
          void foo() {}
        }
        """)),
    entry(UnnecessaryInheritDocInspection.class, new FixCase( // CHECK: whitespace left after deleting the whole doc comment
      """
        class Test {
          /** {@inheritDoc} */
          int x;
        }
        """,
      """
        class Test {
          int x;
        }
        """)),
    entry(UnnecessaryJavaDocLinkInspection.class, new FixCase( // CHECK: whitespace left after deleting the @see tag
      """
        class Test {
          /**
           * Does it.
           * @see #foo()
           */
          void foo() {}
        }
        """,
      """
        class Test {
          /**
           * Does it.
           */
          void foo() {}
        }
        """)),
    entry(UnnecessaryEmptyArrayUsageInspection.class, new FixCase(
      """
        class Item {
          public static final Item[] EMPTY = new Item[0];
        }

        class Test {
          Item[] items = new Item[0];
        }
        """,
      """
        class Item {
          public static final Item[] EMPTY = new Item[0];
        }

        class Test {
          Item[] items = Item.EMPTY;
        }
        """)),
    entry(BigDecimalLegacyMethodInspection.class, new FixCase(
      """
        import java.math.BigDecimal;
        class Test {
          BigDecimal foo(BigDecimal d) {
            return d.setScale(2, 4);
          }
        }
        """,
      """
        import java.math.BigDecimal;
        import java.math.RoundingMode;

        class Test {
          BigDecimal foo(BigDecimal d) {
            return d.setScale(2, RoundingMode.HALF_UP);
          }
        }
        """)),
    entry(CollectionsFieldAccessReplaceableByMethodCallInspection.class, new FixCase(
      """
        import java.util.Collections;
        import java.util.List;
        class Test {
            List<String> list = Collections.EMPTY_LIST;
        }
        """,
      """
        import java.util.Collections;
        import java.util.List;
        class Test {
            List<String> list = Collections.emptyList();
        }
        """)),
    entry(EnumerationCanBeIterationInspection.class, new FixCase(
      """
        import java.util.Enumeration;
        import java.util.Iterator;
        import java.util.Vector;
        class Test {
            void foo(Vector<String> v) {
                Enumeration<String> e = v.elements();
                while (e.hasMoreElements()) {
                    System.out.println(e.nextElement());
                }
            }
        }
        """,
      """
        import java.util.Enumeration;
        import java.util.Iterator;
        import java.util.Vector;
        class Test {
            void foo(Vector<String> v) {
                Iterator<String> iterator = v.iterator();
                while (iterator.hasNext()) {
                    System.out.println(iterator.next());
                }
            }
        }
        """)),
    entry(EqualsReplaceableByObjectsCallInspection.class, new FixCase(
      """
        class T {
            boolean eq(Object a, Object b) {
                return a == null ? b == null : a.equals(b);
            }
        }
        """,
      """
        import java.util.Objects;

        class T {
            boolean eq(Object a, Object b) {
                return Objects.equals(a, b);
            }
        }
        """)),
    entry(CachedNumberConstructorCallInspection.class, new FixCase( // CHECK: default option reportOnlyWhenDeprecated needs Integer(int) to be @Deprecated in the mock JDK
      """
        class Test {
          Integer foo() {
            return new Integer(42);
          }
        }
        """,
      """
        class Test {
          Integer foo() {
            return Integer.valueOf(42);
          }
        }
        """)),
    entry(ConfusingFloatingPointLiteralInspection.class, new FixCase(
      """
        class Test {
          double d = .5;
        }
        """,
      """
        class Test {
          double d = 0.5;
        }
        """)),
    entry(ConstantMathCallInspection.class, new FixCase(
      """
        class Test {
          double d = Math.sqrt(4.0);
        }
        """,
      """
        class Test {
          double d = 2.0;
        }
        """)),
    entry(DoubleLiteralMayBeFloatLiteralInspection.class, new FixCase(
      """
        class Test {
          float f = (float)1.0;
        }
        """,
      """
        class Test {
          float f = 1.0f;
        }
        """)),
    entry(IntLiteralMayBeLongLiteralInspection.class, new FixCase(
      """
        class Test {
          long l = (long)1;
        }
        """,
      """
        class Test {
          long l = 1L;
        }
        """)),
    entry(IntegerMultiplicationImplicitCastToLongInspection.class, new FixCase(
      """
        class Test {
          long foo(int a, int b) {
            return a * b;
          }
        }
        """,
      """
        class Test {
          long foo(int a, int b) {
            return (long) a * b;
          }
        }
        """)),
    entry(LongLiteralsEndingWithLowercaseLInspection.class, new FixCase(
      """
        class Test {
          long x = 1l;
        }
        """,
      """
        class Test {
          long x = 1L;
        }
        """)),
    entry(PointlessArithmeticExpressionInspection.class, new FixCase(
      """
        class Test {
          int foo(int a) {
            return a + 0;
          }
        }
        """,
      """
        class Test {
          int foo(int a) {
            return a;
          }
        }
        """)),
    entry(UnnecessaryExplicitNumericCastInspection.class, new FixCase(
      """
        class Test {
          long foo(int a, long b) {
            return (long) a * b;
          }
        }
        """,
      """
        class Test {
          long foo(int a, long b) {
            return a * b;
          }
        }
        """)),
    entry(UnpredictableBigDecimalConstructorCallInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/numeric/unpredictable_big_decimal/Literal.java"),
      testData("/ig/com/siyeh/igfixes/numeric/unpredictable_big_decimal/Literal.after.java"))),
    entry(ArraysAsListWithZeroOrOneArgumentInspection.class, new FixCase(
      """
        import java.util.*;

        class Test {
          List<String> foo() {
            return Arrays.asList();
          }
        }
        """,
      """
        import java.util.*;

        class Test {
          List<String> foo() {
            return List.of();
          }
        }
        """)),
    entry(BooleanConstructorInspection.class, new FixCase(
      """
        class Test {
          Boolean foo() {
            return new Boolean(true);
          }
        }
        """,
      """
        class Test {
          Boolean foo() {
            return Boolean.TRUE;
          }
        }
        """)),
    entry(BoxingBoxedValueInspection.class, new FixCase(
      """
        class Test {
          Integer foo(Integer i) {
            return Integer.valueOf(i);
          }
        }
        """,
      """
        class Test {
          Integer foo(Integer i) {
            return i;
          }
        }
        """)),
    entry(CallToSimpleGetterInClassInspection.class, new FixCase(
      """
        class Test {
          private int value;

          private int getValue() {
            return value;
          }

          int foo() {
            return getValue();
          }
        }
        """,
      """
        class Test {
          private int value;

          private int getValue() {
            return value;
          }

          int foo() {
            return value;
          }
        }
        """)),
    entry(CallToSimpleSetterInClassInspection.class, new FixCase(
      """
        class Test {
          private int value;

          private void setValue(int v) {
            value = v;
          }

          void foo() {
            setValue(1);
          }
        }
        """,
      """
        class Test {
          private int value;

          private void setValue(int v) {
            value = v;
          }

          void foo() {
            value = 1;
          }
        }
        """)),
    entry(IfStatementMissingBreakInLoopInspection.class, new FixCase(
      """
        class Test {
            boolean foo(String[] arr) {
                boolean flag = false;
                for (String s : arr) {
                    if (s == null) {
                        flag = true;
                    }
                }
                return flag;
            }
        }
        """,
      """
        class Test {
            boolean foo(String[] arr) {
                boolean flag = false;
                for (String s : arr) {
                    if (s == null) {
                        flag = true;
                        break;
                    }
                }
                return flag;
            }
        }
        """)),
    entry(LengthOneStringInIndexOfInspection.class, new FixCase(
      """
        class Test {
          int foo(String s) {
            return s.indexOf("a");
          }
        }
        """,
      """
        class Test {
          int foo(String s) {
            return s.indexOf('a');
          }
        }
        """)),
    entry(LengthOneStringsInConcatenationInspection.class, new FixCase(
      """
        class Test {
            void foo(StringBuilder sb) {
                sb.append("a");
            }
        }
        """,
      """
        class Test {
            void foo(StringBuilder sb) {
                sb.append('a');
            }
        }
        """)),
    entry(ManualArrayCopyInspection.class, new FixCase(
      """
        class Test {
            void foo(int[] a, int[] b) {
                for (int i = 0; i < a.length; i++) {
                    b[i] = a[i];
                }
            }
        }
        """,
      """
        class Test {
            void foo(int[] a, int[] b) {
                System.arraycopy(a, 0, b, 0, a.length);
            }
        }
        """)),
    entry(ManualArrayToCollectionCopyInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/performance/replace_with_add_all/SimpleFor.java"),
      testData("/ig/com/siyeh/igfixes/performance/replace_with_add_all/SimpleFor.after.java"))),
    entry(RandomDoubleForRandomIntegerInspection.class, new FixCase(
      """
        import java.util.Random;

        class Test {
          int foo(Random r) {
            return (int) (r.nextDouble() * 10);
          }
        }
        """,
      """
        import java.util.Random;

        class Test {
          int foo(Random r) {
            return r.nextInt((int) 10);
          }
        }
        """)),
    entry(RedundantStringFormatCallInspection.class, new FixCase(
      """
        class Test {
          String foo() {
            return String.format("abc");
          }
        }
        """,
      """
        class Test {
          String foo() {
            return "abc";
          }
        }
        """)),
    entry(TailRecursionInspection.class, new FixCase(
      """
        class Test {
          private static int find(int[] a, int i, int x) {
            if (i == a.length) {
              return -1;
            }
            if (a[i] == x) {
              return i;
            }
            return find(a, i + 1, x);
          }
        }
        """,
      """
        class Test {
          private static int find(int[] a, int i, int x) {
              while (true) {
                  if (i == a.length) {
                      return -1;
                  }
                  if (a[i] == x) {
                      return i;
                  }
                  i = i + 1;
              }
          }
        }
        """)),
    entry(TrivialStringConcatenationInspection.class, new FixCase(
      """
        class Test {
            String foo(String s) {
                return "" + s;
            }
        }
        """,
      """
        class Test {
            String foo(String s) {
                return s;
            }
        }
        """)),
    entry(UnnecessaryTemporaryOnConversionFromStringInspection.class, new FixCase(
      """
        class Test {
          int foo(String s) {
            return new Integer(s).intValue();
          }
        }
        """,
      """
        class Test {
          int foo(String s) {
            return Integer.parseInt(s);
          }
        }
        """)),
    entry(UnnecessaryTemporaryOnConversionToStringInspection.class, new FixCase(
      """
        class Test {
          String foo(int i) {
            return new Integer(i).toString();
          }
        }
        """,
      """
        class Test {
          String foo(int i) {
            return Integer.toString(i);
          }
        }
        """)),
    entry(OnlyOneElementUsedInspection.class, new FixCase(
      testData("/codeInsight/daemonCodeAnalyzer/quickFix/onlyOneElementUsed/beforeChar.java"),
      testData("/codeInsight/daemonCodeAnalyzer/quickFix/onlyOneElementUsed/afterChar.java"))),
    entry(RedundantClassCallInspection.class, new FixCase(
      testData("/codeInsight/daemonCodeAnalyzer/quickFix/redundantClassCall/beforeInstanceOf.java"),
      testData("/codeInsight/daemonCodeAnalyzer/quickFix/redundantClassCall/afterInstanceOf.java"))),
    entry(RedundantCollectionOperationInspection.class, new FixCase(
      """
        import java.util.*;
        class Test {
            void test() {
                final boolean ff = Collections.singleton("foo").contains("bar");
            }
        }
        """,
      """
        import java.util.*;
        class Test {
            void test() {
                final boolean ff = Objects.equals("foo", "bar");
            }
        }
        """)),
    entry(RedundantEmbeddedExpressionInspection.class, new FixCase(
      """
        class Test {
          String foo() {
            return STR."hello|\\{"str"}|world";
          }
        }
        """,
      """
        class Test {
          String foo() {
            return STR."hello|str|world";
          }
        }
        """,
      CleanupElementsInCopyTest::setStringTemplatesLevel)),
    entry(RedundantJavaTimeOperationsInspection.class, new FixCase(
      """
        import java.time.LocalDate;

        class Test {
          LocalDate foo(LocalDate d) {
            return LocalDate.from(d);
          }
        }
        """,
      """
        import java.time.LocalDate;

        class Test {
          LocalDate foo(LocalDate d) {
            return d;
          }
        }
        """)),
    entry(RedundantLengthCheckInspection.class, new FixCase(
      """
        class Test {
          void foo(String[] a) {
            if (a.length > 0) {
              for (String s : a) {
                System.out.println(s);
              }
            }
          }
        }
        """,
      """
        class Test {
          void foo(String[] a) {
              for (String s : a) {
                  System.out.println(s);
              }
          }
        }
        """)),
    entry(RedundantStringOperationInspection.class, new FixCase(
      testData("/codeInsight/daemonCodeAnalyzer/quickFix/redundantStringOperation/beforeStringStartsWithZero.java"),
      testData("/codeInsight/daemonCodeAnalyzer/quickFix/redundantStringOperation/afterStringStartsWithZero.java"))),
    entry(UnnecessaryStringEscapeInspection.class, new FixCase(
      """
        class Test {
          String s = "\\'";
        }
        """,
      """
        class Test {
          String s = "'";
        }
        """)),
    entry(UnusedLabelInspection.class, new FixCase(
      """
        class Test {
            void foo() {
                label:
                for (int i = 0; i < 10; i++) {}
            }
        }
        """,
      """
        class Test {
            void foo() {
                for (int i = 0; i < 10; i++) {
                }
            }
        }
        """)),
    entry(ComparatorNotSerializableInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/serialization/comparator/ImplementsClass.java"),
      testData("/ig/com/siyeh/igfixes/serialization/comparator/ImplementsClass.after.java"))),
    entry(TransientFieldInNonSerializableClassInspection.class, new FixCase(
      """
        class Test {
          transient int x;
        }
        """,
      """
        class Test {
          int x;
        }
        """)),
    entry(CStyleArrayDeclarationInspection.class, new FixCase(
      """
        class Test {
          int foo[];
        }
        """,
      """
        class Test {
          int[] foo;
        }
        """)),
    entry(CallToStringConcatCanBeReplacedByOperatorInspection.class, new FixCase(
      """
        class Test {
          String foo(String a, String b) {
            return a.concat(b);
          }
        }
        """,
      """
        class Test {
          String foo(String a, String b) {
            return a + b;
          }
        }
        """)),
    entry(ConstantOnWrongSideOfComparisonInspection.class, new FixCase(
      """
        class Test {
          boolean foo(int x) {
            return x == 1;
          }
        }
        """,
      """
        class Test {
          boolean foo(int x) {
            return 1 == x;
          }
        }
        """)),
    entry(ControlFlowStatementWithoutBracesInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/statement_without_braces/While.java"),
      testData("/ig/com/siyeh/igfixes/statement_without_braces/While.after.java"))),
    entry(EqualsCalledOnEnumConstantInspection.class, new FixCase(
      """
        enum Test {
          A, B;
          boolean foo(Test t) {
            return A.equals(t);
          }
        }
        """,
      """
        enum Test {
          A, B;
          boolean foo(Test t) {
            return A == t;
          }
        }
        """)),
    entry(EscapedSpaceInspection.class, new FixCase(
      """
        class Test {
          String s = "a\\sb";
        }
        """,
      """
        class Test {
          String s = "a b";
        }
        """)),
    // CHECK: whitespace left after deleting the extends reference
    entry(ExtendsObjectInspection.class, new FixCase(
      """
        class Test extends Object {
        }
        """,
      """
        class Test {
        }
        """)),
    entry(FieldMayBeFinalInspection.class, new FixCase(
      """
        class Test {
          private int x = 1;
          int foo() {
            return x;
          }
        }
        """,
      """
        class Test {
          private final int x = 1;
          int foo() {
            return x;
          }
        }
        """)),
    entry(ListIndexOfReplaceableByContainsInspection.class, new FixCase(
      """
        import java.util.List;

        class Test {
          boolean foo(List<String> l) {
            return l.indexOf("a") >= 0;
          }
        }
        """,
      """
        import java.util.List;

        class Test {
          boolean foo(List<String> l) {
            return l.contains("a");
          }
        }
        """)),
    entry(LiteralAsArgToStringEqualsInspection.class, new FixCase(
      """
        class Test {
          boolean foo(String s) {
            return s.equals("a");
          }
        }
        """,
      """
        class Test {
          boolean foo(String s) {
            return "a".equals(s);
          }
        }
        """)),
    entry(MissortedModifiersInspection.class, new FixCase(
      """
        class Test {
          static public void foo() {}
        }
        """,
      """
        class Test {
          public static void foo() {}
        }
        """)),
    entry(RedundantFieldInitializationInspection.class, new FixCase(
      """
        class Test {
          int x = 0;
        }
        """,
      """
        class Test {
          int x;
        }
        """)),
    entry(RedundantImplementsInspection.class, new FixCase(
      """
        interface A {}
        interface B extends A {}
        class Test implements A, B {}
        """,
      """
        interface A {}
        interface B extends A {}
        class Test implements B {}
        """)),
    entry(SimplifiableAnnotationInspection.class, new FixCase(
      """
        @Deprecated()
        class Test {}
        """,
      """
        @Deprecated
        class Test {}
        """)),
    // CHECK: assumes the cleanup (not on the fly) reports this "||" problem, and the shape of the resulting return
    entry(SimplifiableIfStatementInspection.class, new FixCase(
      """
        class Test {
          boolean foo(boolean a, boolean b) {
            if (a) return true;
            return b;
          }
        }
        """,
      """
        class Test {
          boolean foo(boolean a, boolean b) {
              return a || b;
          }
        }
        """)),
    entry(SingleStatementInBlockInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/single_statement_block/While.java"),
      testData("/ig/com/siyeh/igfixes/single_statement_block/While.after.java"))),
    entry(StringBufferReplaceableByStringInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/style/replace_with_string/StringBuilderAppend.java"),
      testData("/ig/com/siyeh/igfixes/style/replace_with_string/StringBuilderAppend.after.java"))),
    entry(UnclearBinaryExpressionInspection.class, new FixCase(
      """
        class Test {
          int foo(int a, int b, int c) {
            return a / b * c;
          }
        }
        """,
      """
        class Test {
          int foo(int a, int b, int c) {
            return (a / b) * c;
          }
        }
        """)),
    entry(UnnecessarilyQualifiedInnerClassAccessInspection.class, new FixCase(
      """
        class Test {
          static class Inner {}
          Test.Inner field;
        }
        """,
      """
        class Test {
          static class Inner {}
          Inner field;
        }
        """)),
    entry(UnnecessarilyQualifiedStaticUsageInspection.class, new FixCase(
      """
        class Test {
          static void bar() {}
          void foo() {
            Test.bar();
          }
        }
        """,
      """
        class Test {
          static void bar() {}
          void foo() {
            bar();
          }
        }
        """)),
    entry(UnnecessarilyQualifiedStaticallyImportedElementInspection.class, new FixCase(
      """
        import static java.lang.Integer.MAX_VALUE;

        class Test {
          int x = Integer.MAX_VALUE;
        }
        """,
      """
        import static java.lang.Integer.MAX_VALUE;

        class Test {
          int x = MAX_VALUE;
        }
        """)),
    // CHECK: whitespace/indentation of the unwrapped statement
    entry(UnnecessaryBlockStatementInspection.class, new FixCase(
      """
        class Test {
          void foo() {
            {
              System.out.println();
            }
          }
        }
        """,
      """
        class Test {
          void foo() {
              System.out.println();
          }
        }
        """)),
    entry(UnnecessaryCallToStringValueOfInspection.class, new FixCase(
      """
        class Test {
          String foo(int a) {
            return "x" + String.valueOf(a);
          }
        }
        """,
      """
        class Test {
          String foo(int a) {
            return "x" + a;
          }
        }
        """)),
    entry(UnnecessaryConstantArrayCreationExpressionInspection.class, new FixCase(
      testData("/ig/com/siyeh/igfixes/style/unnecessary_constant_array_creation_expression/Primitive.java"),
      testData("/ig/com/siyeh/igfixes/style/unnecessary_constant_array_creation_expression/Primitive.after.java"))),
    entry(UnnecessaryFinalOnLocalVariableOrParameterInspection.class, new FixCase(
      """
        abstract class Test {
          abstract void foo(final int x);
        }
        """,
      """
        abstract class Test {
          abstract void foo(int x);
        }
        """)),
    entry(UnnecessaryFullyQualifiedNameInspection.class, new FixCase(
      """
        import java.util.List;

        class Test {
          java.util.List<String> list;
        }
        """,
      """
        import java.util.List;

        class Test {
          List<String> list;
        }
        """)),
    entry(UnnecessaryModifierInspection.class, new FixCase(
      """
        interface Test {
          public void foo();
        }
        """,
      """
        interface Test {
          void foo();
        }
        """)),
    entry(UnnecessaryParenthesesInspection.class, new FixCase(
      """
        class Test {
          int foo(int a) {
            return (a);
          }
        }
        """,
      """
        class Test {
          int foo(int a) {
            return a;
          }
        }
        """)),
    entry(UnnecessaryQualifierForThisInspection.class, new FixCase(
      """
        class Test {
            void bar() {}
            void foo() {
                Test.this.bar();
            }
        }
        """,
      """
        class Test {
            void bar() {}
            void foo() {
                this.bar();
            }
        }
        """)),
    entry(UnnecessarySemicolonInspection.class, new FixCase(
      """
        class Test {
          void foo() {};
        }
        """,
      """
        class Test {
          void foo() {}
        }
        """)),
    entry(UnnecessarySuperConstructorInspection.class, new FixCase(
      """
        class Test {
            Test() {
                super();
                foo();
            }
            void foo() {}
        }
        """,
      """
        class Test {
            Test() {
                foo();
            }
            void foo() {}
        }
        """)),
    entry(UnnecessarySuperQualifierInspection.class, new FixCase(
      """
        class Base {
          void foo() {}
        }
        class Test extends Base {
          void bar() {
            super.foo();
          }
        }
        """,
      """
        class Base {
          void foo() {}
        }
        class Test extends Base {
          void bar() {
            foo();
          }
        }
        """)),
    entry(UnnecessaryToStringCallInspection.class, new FixCase(
      """
        class Test {
          String foo() {
            return "a" + "b".toString();
          }
        }
        """,
      """
        class Test {
          String foo() {
            return "a" + "b";
          }
        }
        """)),
    entry(UnqualifiedFieldAccessInspection.class, new FixCase(
      """
        class Test {
          int x;
          int foo() {
            return x;
          }
        }
        """,
      """
        class Test {
          int x;
          int foo() {
            return this.x;
          }
        }
        """)),
    // CHECK: result of replacing the import with a qualified reference (import list and layout) is a guess
    entry(UnqualifiedInnerClassAccessInspection.class, new FixCase(
      """
        import java.util.Map.Entry;
        class Test {
            Entry<String, String> entry;
        }
        """,
      """
        import java.util.Map;

        class Test {
            Map.Entry<String, String> entry;
        }
        """)),
    entry(UnqualifiedMethodAccessInspection.class, new FixCase(
      """
        class Test {
            void bar() {}
            void foo() {
                bar();
            }
        }
        """,
      """
        class Test {
            void bar() {}
            void foo() {
                this.bar();
            }
        }
        """)),
    entry(UnqualifiedStaticUsageInspection.class, new FixCase(
      """
        class Test {
          static int x;
          int foo() {
            return x;
          }
        }
        """,
      """
        class Test {
          static int x;
          int foo() {
            return Test.x;
          }
        }
        """)),
    // CHECK: needs JUnit library (org.junit.Assert is absent in the light project)
    entry(SimplifiableAssertionInspection.class, new FixCase(
      """
        import org.junit.Assert;
        class Test {
            void foo(Object a) {
                Assert.assertTrue(a == null);
            }
        }
        """,
      """
        import org.junit.Assert;
        class Test {
            void foo(Object a) {
                Assert.assertNull(a);
            }
        }
        """,
      CleanupElementsInCopyTest::addJUnit4Stubs)),
    entry(AmbiguousFieldAccessInspection.class, new FixCase(
      """
        class Test {
          int x;
          static class Base {
            int x;
          }
          class Inner extends Base {
            int foo() {
              return x;
            }
          }
        }
        """,
      """
        class Test {
          int x;
          static class Base {
            int x;
          }
          class Inner extends Base {
            int foo() {
              return super.x;
            }
          }
        }
        """)),
    entry(AmbiguousMethodCallInspection.class, new FixCase(
      """
        class Test {
            void foo() {}
            class Base {
                void foo() {}
            }
            class Inner extends Base {
                void bar() {
                    foo();
                }
            }
        }
        """,
      """
        class Test {
            void foo() {}
            class Base {
                void foo() {}
            }
            class Inner extends Base {
                void bar() {
                    super.foo();
                }
            }
        }
        """))
  );

  /**
   * The plugins whose cleanup inspections must have a case. CI can add other plugins, such as DevKit, to the test classpath.
   */
  private static final Set<PluginId> TESTED_PLUGINS = Set.of(PluginId.getId("com.intellij.java"), PluginId.getId("JUnit"));

  @Test
  void allCleanupInspectionsHaveCase() {
    Set<String> cleanupInspections = InspectionToolRegistrar.getInstance().createTools().stream()
      .filter(wrapper -> wrapper.isCleanupTool() && wrapper.isApplicable(JavaLanguage.INSTANCE))
      .filter(wrapper -> {
        InspectionEP extension = wrapper.getExtension();
        return extension != null && TESTED_PLUGINS.contains(extension.getPluginDescriptor().getPluginId());
      })
      .map(InspectionToolWrapper::getTool)
      .map(tool -> tool.getClass().getName())
      .collect(Collectors.toCollection(TreeSet::new));
    Set<String> inspectionsWithCase = CASES.keySet().stream().map(Class::getName).collect(Collectors.toCollection(TreeSet::new));
    assertEquals(String.join("\n", cleanupInspections), String.join("\n", inspectionsWithCase));
  }

  static Stream<Arguments> cases() {
    return CASES.entrySet().stream()
      .filter(entry -> entry.getValue() instanceof FixCase)
      .map(entry -> Arguments.argumentSet(entry.getKey().getSimpleName(), entry.getKey(), entry.getValue()));
  }

  @ParameterizedTest
  @MethodSource("cases")
  void cleanupAppliesFix(Class<? extends InspectionProfileEntry> inspectionClass, FixCase fixCase) {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    InspectionProfileEntry inspection = ReflectionUtil.newInstance(inspectionClass);
    fixture.enableInspections(inspection);
    // The cleanup skips the tools of the INFORMATION level, as the code cleanup action does
    ProjectInspectionProfileManager.getInstance(fixture.getProject()).getCurrentProfile()
      .setErrorLevel(HighlightDisplayKey.find(inspection.getShortName()), HighlightDisplayLevel.WARNING, fixture.getProject());
    fixCase.setup().accept(fixture);
    fixture.configureByText("Test.java", fixCase.before());
    Pair<ActionContext, ModCommand> pair = ReadAction.computeBlocking(() -> Pair.create(
      ActionContext.from(fixture.getEditor(), fixture.getFile()),
      ModCommand.psiUpdate(fixture.getFile(), copy -> GlobalInspectionContextBase.cleanupElementsInCopy(copy))));
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(
      fixture.getProject(),
      () -> ModCommandExecutor.getInstance().executeInteractively(pair.first, pair.second, fixture.getEditor()),
      null, null));
    String result = ReadAction.computeBlocking(() -> fixture.getEditor().getDocument().getText());
    assertNotEquals(fixCase.before().replace("<caret>", ""), result, "The cleanup did not change the file");
    assertEquals(fixCase.after().replace("<caret>", ""), result);
  }

  /**
   * Stubs of the JUnit 4 classes that the JUnit inspections resolve.
   */
  private static void addJUnit4Stubs(LightJavaCodeInsightTestFixture fixture) {
    fixture.addClass("package org.junit; public @interface Test {}");
    fixture.addClass("""
      package org.junit;
      public class Assert {
        public static void assertEquals(Object expected, Object actual) {}
        public static void assertEquals(long expected, long actual) {}
        public static void assertArrayEquals(Object[] expected, Object[] actual) {}
        public static void assertSame(Object expected, Object actual) {}
        public static void assertTrue(boolean condition) {}
        public static void assertNull(Object object) {}
      }
      """);
  }

  /**
   * JUnit 4 stubs plus the obsolete {@code junit.framework.Assert}.
   */
  private static void addObsoleteJUnitStubs(LightJavaCodeInsightTestFixture fixture) {
    addJUnit4Stubs(fixture);
    fixture.addClass("""
      package junit.framework;
      public class Assert {
        public static void assertEquals(int expected, int actual) {}
      }
      """);
  }

  private static void setLanguageLevelX(LightJavaCodeInsightTestFixture fixture) {
    IdeaTestUtil.setModuleLanguageLevel(fixture.getModule(), LanguageLevel.JDK_X, fixture.getTestRootDisposable());
  }

  /**
   * String templates exist at the language levels 21 preview to 22 preview. The latest mock JDK has no {@code java.lang.StringTemplate},
   * and the implicit import of {@code STR} resolves to it, so the stub gives it.
   */
  private static void setStringTemplatesLevel(LightJavaCodeInsightTestFixture fixture) {
    IdeaTestUtil.setModuleLanguageLevel(fixture.getModule(), LanguageLevel.JDK_21_PREVIEW, fixture.getTestRootDisposable());
    fixture.addClass("""
      package java.lang;
      public interface StringTemplate {
        Processor<String, RuntimeException> STR = null;
        interface Processor<R, E extends Throwable> {}
      }
      """);
  }

  private static void addArraysToAutoStaticImports(LightJavaCodeInsightTestFixture fixture) {
    List<String> names = JavaProjectCodeInsightSettings.getSettings(fixture.getProject()).includedAutoStaticNames;
    names.add("java.util.Arrays");
    Disposer.register(fixture.getTestRootDisposable(), () -> names.remove("java.util.Arrays"));
  }


  private static String testData(String path) {
    try {
      return Files.readString(Path.of(JavaTestUtil.getJavaTestDataPath(), path));
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
