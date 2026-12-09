// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.javaFacade;

import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.LightProjectDescriptor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.kotlin.asJava.LightClassUtil;
import org.jetbrains.kotlin.asJava.classes.KtLightClass;
import org.jetbrains.kotlin.asJava.elements.KtLightMethod;
import org.jetbrains.kotlin.idea.base.test.TestRoot;

import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor;
import org.jetbrains.kotlin.name.SpecialNames;
import org.jetbrains.kotlin.psi.KtClass;
import org.jetbrains.kotlin.psi.KtDeclaration;
import org.jetbrains.kotlin.psi.KtElement;
import org.jetbrains.kotlin.psi.KtNamedFunction;
import org.jetbrains.kotlin.psi.KtParameter;
import org.jetbrains.kotlin.psi.KtProperty;
import org.jetbrains.kotlin.psi.KtPropertyAccessor;
import org.jetbrains.kotlin.test.TestMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static org.jetbrains.kotlin.asJava.LightClassUtilsKt.toLightClass;
import static org.jetbrains.kotlin.idea.test.KotlinCodeInsightFixturesKt.kotlinLightCodeInsightFixture;
import static org.jetbrains.kotlin.idea.test.KotlinCodeInsightFixturesKt.kotlinProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestRoot("idea/tests")
@TestMetadata("testData/javaFacade")
@TestApplication
public class KotlinJavaFacadeTest {
    private static final LightProjectDescriptor DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance();
    private static final TestFixture<LightJavaProject> projectFixture = kotlinProjectFixture(DESCRIPTOR);
    private final TestFixture<LightJavaCodeInsightTestFixture> fixture = kotlinLightCodeInsightFixture(projectFixture, DESCRIPTOR, DESCRIPTOR, null);

    private String testName;

    @BeforeEach
    void setUp(TestInfo testInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().get().getName(), false);
    }

    private String fileName() {
        return testName + ".kt";
    }

    @Test
    public void testDoNotWrapFunFromLocalClass() {
        doTestWrapMethod(true);
    }

    @Test
    public void testObjectSubclassing() {
        doTestWrapMethod(true);
    }

    @Test
    public void testDoNotWrapFunInAnonymousObject() {
        doTestWrapMethod(true);
    }

    @Test
    public void testWrapFunInClassWithoutBody() {
        doTestWrapMethod(true);
    }

    @Test
    public void testLocalClassSubclass() {
        doTestWrapClass();
    }

    @Test
    public void testClassWithObjectLiteralInClassObjectField() {
        doTestWrapClass();
    }

    @Test
    public void testClassWithObjectLiteralInConstructorProperty() {
        doTestWrapClass();
    }

    @Test
    public void testClassWithObjectLiteralInFun() {
        doTestWrapClass();
    }

    @Test
    public void testClassWithObjectLiteralInField() {
        doTestWrapClass();
    }

    @Test
    public void testWrapFunInClassObject() {
        doTestWrapMethod(true);
    }

    @Test
    public void testWrapTopLevelFun() {
        doTestWrapMethod(true);
    }

    @Test
    public void testWrapFunWithDefaultParam() {
        doTestWrapMethod(true);
    }

    @Test
    public void testWrapFunWithImplInInterface() {
        doTestWrapMethod(true);
    }

    @Test
    public void testWrapFunWithoutImplInInterface() {
        doTestWrapMethod(true);
    }

    @Test
    public void testWrapFunInObject() {
        doTestWrapMethod(true);
    }

    @Test
    public void testWrapFunInObjectInObject() {
        doTestWrapMethod(true);
    }

    @Test
    public void testKt2764() {
        doTestWrapClass();
    }

    @Test
    public void testEa37034() {
        doTestWrapClass();
    }

    @Test
    public void testEa46019() {
        doTestWrapClass();
    }

    @Test
    public void testEa68569() {
        doTestWrapClass();
    }

    @Test
    public void testWrapTopLevelFunWithDefaultParams() {
        doTestWrapMethod(true);
    }

    @Test
    public void testWrapValTopLevelProperty() {
        doTestWrapProperty(true, false);
    }

    @Test
    public void testWrapVarPropertyInClass() {
        doTestWrapProperty(true, true);
    }

    @Test
    public void testWrapVarPropertyWithAccessorsInInterface() {
        doTestWrapProperty(true, true);
    }

    @Test
    public void testWrapVarTopLevelProperty() {
        doTestWrapProperty(true, true);
    }

    @Test
    public void testWrapVarPropertyInLocalClass() {
        doTestWrapProperty(true, true);
    }

    @Test
    public void testWrapVarTopLevelAccessor() {
        doTestWrapPropertyAccessor(true);
    }

    @Test
    public void testWrapConstructorField() {
        doTestWrapParameter(true, true);
    }

    @Test
    public void testWrapConstructorParameter() {
        doTestWrapParameter(false, false);
    }

    @Test
    public void testWrapFunctionParameter() {
        doTestWrapParameter(false, false);
    }

    @Test
    public void testInnerClass() throws Exception {
        LightJavaCodeInsightTestFixture myFixture = fixture.get();
        myFixture.configureByFile(fileName());

        ReadAction.run(() -> {
            JavaPsiFacade facade = myFixture.getJavaFacade();
            PsiClass mirrorClass = facade.findClass("foo.Outer.Inner", GlobalSearchScope.allScope(myFixture.getProject()));

            assertNotNull(mirrorClass);
            PsiMethod[] fun = mirrorClass.findMethodsByName("innerFun", false);

            assertEquals(fun[0].getReturnType(), PsiTypes.voidType());
        });
    }

    @Test
    public void testClassObject() throws Exception {
        LightJavaCodeInsightTestFixture myFixture = fixture.get();
        myFixture.configureByFile(fileName());

        ReadAction.run(() -> {
            JavaPsiFacade facade = myFixture.getJavaFacade();
            PsiClass theClass = facade.findClass("foo.TheClass", GlobalSearchScope.allScope(myFixture.getProject()));

            assertNotNull(theClass);

            PsiField classobjField = theClass.findFieldByName("$classobj", false);
            assertNull(classobjField);

            String defaultCompanionObjectName = SpecialNames.DEFAULT_NAME_FOR_COMPANION_OBJECT.asString();
            PsiClass classObjectClass = theClass.findInnerClassByName(defaultCompanionObjectName, false);
            assertNotNull(classObjectClass);
            assertEquals("foo.TheClass." + defaultCompanionObjectName, classObjectClass.getQualifiedName());
            assertTrue(classObjectClass.hasModifierProperty(PsiModifier.STATIC));

            PsiField instance = theClass.findFieldByName(defaultCompanionObjectName, false);
            assertNotNull(instance);
            assertEquals("foo.TheClass." + defaultCompanionObjectName, instance.getType().getCanonicalText());
            assertTrue(instance.hasModifierProperty(PsiModifier.PUBLIC));
            assertTrue(instance.hasModifierProperty(PsiModifier.STATIC));
            assertTrue(instance.hasModifierProperty(PsiModifier.FINAL));

            PsiMethod[] methods = classObjectClass.findMethodsByName("getOut", false);

            assertEquals("java.io.PrintStream", methods[0].getReturnType().getCanonicalText());
        });
    }

    @Test
    public void testLightClassIsNotCreatedForBuiltins() throws Exception {
        LightJavaCodeInsightTestFixture myFixture = fixture.get();
        myFixture.configureByFile(fileName());

        ReadAction.run(() -> {
            PsiReference reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset());
            assert reference != null;
            PsiElement element = reference.resolve();
            assertInstanceOf(KtClass.class, element);
            KtClass aClass = (KtClass) element;

            PsiClass createdByWrapDelegate = toLightClass(aClass);
            assertNull(createdByWrapDelegate);
        });
    }

    private void doTestWrapMethod(boolean shouldBeWrapped) {
        KtNamedFunction ktNamedFunction = getPreparedElement(KtNamedFunction.class);

        ReadAction.run(() -> {
            // Should not fail!
            PsiMethod psiMethod = LightClassUtil.INSTANCE.getLightClassMethod(ktNamedFunction);

            checkDeclarationMethodWrapped(shouldBeWrapped, ktNamedFunction, psiMethod);
        });
    }

    private void doTestWrapParameter(boolean shouldWrapGetter, boolean shouldWrapSetter) {
        KtParameter ktParameter = getPreparedElement(KtParameter.class);

        ReadAction.run(() -> {
            // Should not fail!
            LightClassUtil.PropertyAccessorsPsiMethods propertyAccessors = LightClassUtil.INSTANCE.getLightClassPropertyMethods(ktParameter);

            checkDeclarationMethodWrapped(shouldWrapGetter, ktParameter, propertyAccessors.getGetter());
            checkDeclarationMethodWrapped(shouldWrapSetter, ktParameter, propertyAccessors.getSetter());
        });
    }

    private void doTestWrapProperty(boolean shouldWrapGetter, boolean shouldWrapSetter) {
        KtProperty ktProperty = getPreparedElement(KtProperty.class);

        ReadAction.run(() -> {
            // Should not fail!
            LightClassUtil.PropertyAccessorsPsiMethods propertyAccessors = LightClassUtil.INSTANCE.getLightClassPropertyMethods(ktProperty);

            checkDeclarationMethodWrapped(shouldWrapGetter, ktProperty, propertyAccessors.getGetter());
            checkDeclarationMethodWrapped(shouldWrapSetter, ktProperty, propertyAccessors.getSetter());
        });
    }

    private void doTestWrapPropertyAccessor(boolean shouldWrapAccessor) {
        KtPropertyAccessor ktPropertyAccessor = getPreparedElement(KtPropertyAccessor.class);

        ReadAction.run(() -> {
            // Should not fail!
            PsiMethod propertyAccessors = LightClassUtil.INSTANCE.getLightClassAccessorMethod(ktPropertyAccessor);
            checkDeclarationMethodWrapped(shouldWrapAccessor,
                                          PsiTreeUtil.getParentOfType(ktPropertyAccessor, KtProperty.class),
                                          propertyAccessors);
        });
    }

    @NotNull
    private <T extends KtElement> T getPreparedElement(Class<T> elementClass) {
        LightJavaCodeInsightTestFixture myFixture = fixture.get();
        myFixture.configureByFile(fileName());

        return ReadAction.compute(() -> {
            int offset = myFixture.getEditor().getCaretModel().getOffset();
            PsiElement elementAt = myFixture.getFile().findElementAt(offset);

            assertNotNull(elementAt, "Caret should be set for tested file");

            T caretElement = PsiTreeUtil.getParentOfType(elementAt, elementClass);
            assertNotNull(
                    caretElement,
                    String.format("Caret should be placed to element of type: %s, but was at element '%s' of type %s",
                                  elementClass, elementAt, elementAt.getClass()));

            return caretElement;
        });
    }

    private static void checkDeclarationMethodWrapped(boolean shouldBeWrapped, KtDeclaration declaration, PsiMethod psiMethod) {
        if (shouldBeWrapped) {
            assertNotNull(psiMethod, String.format("Failed to wrap declaration '%s' to method", declaration.getText()));
            assertInstanceOf(KtLightMethod.class, psiMethod);
            assertEquals(((KtLightMethod) psiMethod).getKotlinOrigin(), declaration, "Invalid original element for generated method");
        } else {
            assertNull(psiMethod, "There should be no wrapper for given method");
        }
    }

    private void doTestWrapClass() {
        LightJavaCodeInsightTestFixture myFixture = fixture.get();
        myFixture.configureByFile(fileName());

        ReadAction.run(() -> {
            int offset = myFixture.getEditor().getCaretModel().getOffset();
            PsiElement elementAt = myFixture.getFile().findElementAt(offset);

            assertNotNull(elementAt, "Caret should be set for tested file");

            KtClass ktClass = PsiTreeUtil.getParentOfType(elementAt, KtClass.class);
            assertNotNull(ktClass, "Caret should be placed to class definition");

            // Should not fail!
            KtLightClass lightClass = toLightClass(ktClass);

            assertNotNull(lightClass, String.format("Failed to wrap ktClass '%s' to class", ktClass.getText()));
        });
    }
}
