// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.uast.test.common.kotlin

import com.intellij.lang.jvm.JvmModifier
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runUndoTransparentWriteAction
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.patterns.PlatformPatterns
import com.intellij.platform.uast.testFramework.env.findElementByTextFromPsi
import com.intellij.psi.PsiArrayInitializerMemberValue
import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClassObjectAccessExpression
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiLiteralValue
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.psi.PsiType
import com.intellij.psi.impl.source.resolve.reference.PsiReferenceContributorEP
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.KeyedLazyInstance
import com.intellij.util.ProcessingContext
import org.jetbrains.kotlin.asJava.toLightElements
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.load.java.JvmAnnotationNames
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UField
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParameter
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.visitor.AbstractUastVisitor
import org.junit.jupiter.api.Assertions

// NB: Similar to [UastResolveApiFixtureTestBase], but focusing on light classes, not `resolve`
interface LightClassBehaviorTestBase {
    // NB: ported [LightClassBehaviorTest#testIdentifierOffsets]
    fun checkIdentifierOffsets(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt", """
            class A {
                fun foo() {}
            }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val foo = uFile.findElementByTextFromPsi<UMethod>("foo", strict = false)
                .orFail("can't find fun foo")
            val fooMethodName = foo.javaPsi.nameIdentifier!!

            val offset = fooMethodName.textOffset
            val range = fooMethodName.textRange

            Assertions.assertTrue(offset > 0)
            Assertions.assertEquals(offset, range.startOffset)
        }
    }

    // NB: ported [LightClassBehaviorTest#testPropertyAccessorOffsets]
    fun checkPropertyAccessorOffsets(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt", """
            class A {
                var a: Int
                    get() = 5
                    set(v) {}
            }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val aClass = uFile.findElementByTextFromPsi<UClass>("A", strict = false)
                .orFail("can't find class A")
            val getAMethod = aClass.javaPsi.findMethodsByName("getA").single() as PsiMethod
            val setAMethod = aClass.javaPsi.findMethodsByName("setA").single() as PsiMethod

            val ktClass = aClass.sourcePsi as KtClassOrObject
            val ktProperty = ktClass.declarations.filterIsInstance<KtProperty>().single()

            Assertions.assertNotSame(getAMethod.textOffset, setAMethod.textOffset)

            Assertions.assertTrue(getAMethod.textOffset > 0)
            Assertions.assertNotSame(getAMethod.textOffset, ktProperty.textOffset)
            Assertions.assertEquals(getAMethod.textOffset, ktProperty.getter?.textOffset)
            Assertions.assertEquals(getAMethod.textOffset, getAMethod.textRange.startOffset)

            Assertions.assertTrue(setAMethod.textOffset > 0)
            Assertions.assertNotSame(setAMethod.textOffset, ktProperty.textOffset)
            Assertions.assertEquals(setAMethod.textOffset, ktProperty.setter?.textOffset)
            Assertions.assertEquals(setAMethod.textOffset, setAMethod.textRange.startOffset)
            Assertions.assertEquals("set(v) {}", setAMethod.text)
        }
    }

    fun checkFunctionModifierListOffsets(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt", """
            annotation class MyAnnotation
            class A {
                @MyAnnotation
                fun foo() {}
            }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val foo = uFile.findElementByTextFromPsi<UMethod>("foo", strict = false)
                .orFail("can't find fun foo")
            val fooMethodJavaPsiModifierList = foo.javaPsi.modifierList
            Assertions.assertTrue(fooMethodJavaPsiModifierList.textOffset > 0)
            Assertions.assertFalse(fooMethodJavaPsiModifierList.textRange.isEmpty)
            Assertions.assertEquals(fooMethodJavaPsiModifierList.textOffset, fooMethodJavaPsiModifierList.textRange.startOffset)
            Assertions.assertEquals("@MyAnnotation", fooMethodJavaPsiModifierList.text)

            val fooMethodSourcePsiModifierList = (foo.sourcePsi as KtModifierListOwner).modifierList!!
            Assertions.assertTrue(fooMethodSourcePsiModifierList.textOffset > 0)
            Assertions.assertFalse(fooMethodSourcePsiModifierList.textRange.isEmpty)
            Assertions.assertEquals(fooMethodSourcePsiModifierList.textOffset, fooMethodSourcePsiModifierList.textRange.startOffset)
            Assertions.assertEquals("@MyAnnotation", fooMethodSourcePsiModifierList.text)

            Assertions.assertEquals(fooMethodJavaPsiModifierList.textOffset, fooMethodSourcePsiModifierList.textOffset)
            Assertions.assertEquals(fooMethodJavaPsiModifierList.textRange, fooMethodSourcePsiModifierList.textRange)
        }
    }

    fun checkLocalClassCaching(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt",
            """
            fun foo() {
              class Bar() {
                fun baz() {}
                val property = 43
                constructor(i: Int): this()
                
                init {
                  42
                }
              }
            }
            """.trimIndent()
        )

        val uFile = runReadAction { myFixture.file.toUElement()!! }
        fun findDeclaration(): Set<KtNamedDeclaration> = runReadAction {
            val clazz = uFile.findElementByTextFromPsi<UClass>("Bar", strict = false).orFail("can't find class Bar")
            clazz.uastDeclarations.map { it.javaPsi?.unwrapped as KtNamedDeclaration }.toSet()
        }

        val declarationsBefore = findDeclaration()
        val lightElementsBefore = mutableSetOf<PsiElement>()
        for (namedDeclaration in declarationsBefore) {
            val lightElements = runReadAction {
                val lightElements = namedDeclaration.toLightElements()
                if (lightElements.isEmpty()) error("Light elements for ${namedDeclaration.name} is not found")

                lightElementsBefore += lightElements
                for (lightElement in lightElements) {
                    Assertions.assertTrue(lightElement.isValid)
                }
                lightElements
            }

            runInEdtAndWait {
                runUndoTransparentWriteAction {
                    val ktPsiFactory = KtPsiFactory(myFixture.project)
                    val text = namedDeclaration.text
                    val newDeclaration = when (namedDeclaration) {
                        is KtPrimaryConstructor -> ktPsiFactory.createPrimaryConstructor(text)
                        is KtSecondaryConstructor -> ktPsiFactory.createSecondaryConstructor(text)
                        else -> ktPsiFactory.createDeclaration<KtNamedDeclaration>(text)
                    }

                    namedDeclaration.replace(newDeclaration)
                }
            }

            runReadAction {
                for (namedElement in lightElements) {
                    Assertions.assertFalse(namedElement.isValid)
                }
            }
        }

        val recreatedDeclarations = findDeclaration()
        runReadAction {
            for (namedDeclaration in recreatedDeclarations) {
                Assertions.assertTrue(namedDeclaration !in declarationsBefore, namedDeclaration.name)

                val lightElements = namedDeclaration.toLightElements()
                if (lightElements.isEmpty()) error("Light elements for ${namedDeclaration.name} is not found")
                for (lightElement in lightElements) {
                    Assertions.assertTrue(lightElement.isValid)
                    Assertions.assertTrue(lightElement !in lightElementsBefore)
                }
            }
        }
    }

    fun annotationsOnClassCaching(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt", """
            package test
                
            annotation class MyAnnotation

            @MyAnnotation
            class TestClass {
                fun method() {}
            }
            """.trimIndent()
        )

        val annotationQualifiedName = "test.MyAnnotation"
        
        val (lightClass, ktAnnotation) = runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val uClass = uFile.findElementByTextFromPsi<UClass>("TestClass", strict = false)
                .orFail("can't find class TestClass")

            val lightClass = uClass.javaPsi
            val lightAnnotationBeforeModification = lightClass.modifierList?.findAnnotation(annotationQualifiedName)

            Assertions.assertNotNull(
                lightAnnotationBeforeModification,
                "Light class should have annotation in the modifier list at the start"
            )

            lightClass to lightAnnotationBeforeModification?.unwrapped as KtAnnotationEntry
        }
        runInEdtAndWait {
            runUndoTransparentWriteAction {
                // Remove the annotation from the Kotlin PSI
                ktAnnotation.delete()
            }
        }

        runReadAction {
            val lightAnnotationAfterModification = lightClass.modifierList?.findAnnotation(annotationQualifiedName)
            Assertions.assertNull(
                lightAnnotationAfterModification,
                "Light class should not have annotation in the modifier list after its removal"
            )
        }
    }

    fun checkPropertyAccessorModifierListOffsets(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt", """
            annotation class MyAnnotation
            class Foo {
                var a: Int
                    @MyAnnotation
                    get() = 5
                    set(v) {}
            }
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val aClass = uFile.findElementByTextFromPsi<UClass>("Foo", strict = false)
                .orFail("can't find class Foo")
            val getAMethod = aClass.javaPsi.findMethodsByName("getA").single() as PsiMethod
            val getAMethodModifierList = getAMethod.modifierList

            Assertions.assertTrue(getAMethodModifierList.textOffset > 0)
            Assertions.assertFalse(getAMethodModifierList.textRange.isEmpty)
            Assertions.assertEquals(getAMethodModifierList.textOffset, getAMethodModifierList.textRange.startOffset)
            Assertions.assertEquals("@MyAnnotation", getAMethodModifierList.text)

            val ktClass = aClass.sourcePsi as KtClassOrObject
            val ktProperty = ktClass.declarations.filterIsInstance<KtProperty>().single()
            val ktPropertyAccessorModifierList = ktProperty.getter!!.modifierList!!

            Assertions.assertEquals(getAMethodModifierList.textOffset, ktPropertyAccessorModifierList.textOffset)
            Assertions.assertEquals(getAMethodModifierList.textRange, ktPropertyAccessorModifierList.textRange)
        }
    }

    fun checkFinalModifierOnEnumMembers(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                enum class Event {
                  ON_CREATE, ON_START, ON_STOP, ON_DESTROY;
                  companion object {
                    @JvmStatic
                    fun upTo(state: State): Event? {
                      return when(state) {
                        State.ENQUEUED -> ON_CREATE
                        State.RUNNING -> ON_START
                        State.BLOCKED -> ON_STOP
                        else -> null
                      }
                    }
                  }
                }
                
                enum class State {
                  ENQUEUED, RUNNING, SUCCEEDED, FAILED, BLOCKED, CANCELLED;
                  val isFinished: Boolean
                    get() = this == SUCCEEDED || this == FAILED || this == CANCELLED
                  fun isAtLeast(state: State): Boolean {
                    return compareTo(state) >= 0
                  }
                  companion object {
                    fun done(state: State) = state.isFinished
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val upTo = uFile.findElementByTextFromPsi<UMethod>("upTo", strict = false)
                .orFail("can't find fun upTo")
            Assertions.assertTrue(upTo.javaPsi.hasModifier(JvmModifier.FINAL))
            Assertions.assertTrue(upTo.javaPsi.containingClass!!.hasModifier(JvmModifier.FINAL))
            Assertions.assertTrue(upTo.javaPsi.parameterList.parameters[0].annotations.any { it.isNotNull })

            val isFinished = uFile.findElementByTextFromPsi<UMethod>("isFinished", strict = false)
                .orFail("can't find accessor isFinished")
            Assertions.assertTrue(isFinished.javaPsi.hasModifier(JvmModifier.FINAL))
            Assertions.assertTrue(isFinished.javaPsi.containingClass!!.hasModifier(JvmModifier.FINAL))

            val isAtLeast = uFile.findElementByTextFromPsi<UMethod>("isAtLeast", strict = false)
                .orFail("can't find fun isAtLeast")
            Assertions.assertTrue(isAtLeast.javaPsi.hasModifier(JvmModifier.FINAL))
            Assertions.assertTrue(isAtLeast.javaPsi.containingClass!!.hasModifier(JvmModifier.FINAL))
            Assertions.assertTrue(isAtLeast.javaPsi.parameterList.parameters[0].annotations.any { it.isNotNull })

            val done = uFile.findElementByTextFromPsi<UMethod>("done", strict = false)
                .orFail("can't find fun done")
            Assertions.assertTrue(done.javaPsi.hasModifier(JvmModifier.FINAL))
            Assertions.assertTrue(done.javaPsi.containingClass!!.hasModifier(JvmModifier.FINAL))
            Assertions.assertTrue(done.javaPsi.parameterList.parameters[0].annotations.any { it.isNotNull })
        }
    }

    fun checkThrowsList(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                abstract class Base
                
                class MyException : Exception()

                class Test
                @Throws(MyException::class)
                constructor(
                    private val p1: Int
                ) : Base() {
                    @Throws(MyException::class)
                    fun readSomething(file: File) {
                      throw MyException()
                    }

                    @get:Throws(MyException::class)
                    val foo : String = "42"
                    
                    val boo : String = "42"
                        @Throws(MyException::class)
                        get
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val aClass = uFile.findElementByTextFromPsi<UClass>("Test", strict = false)
                .orFail("can't find class Test")

            val visitedMethod = mutableListOf<UMethod>()
            aClass.accept(object : AbstractUastVisitor() {
                override fun visitMethod(node: UMethod): Boolean {
                    visitedMethod.add(node)

                    val throwTypes = node.javaPsi.throwsList.referencedTypes
                    Assertions.assertEquals(1, throwTypes.size, node.name)
                    Assertions.assertEquals("MyException", throwTypes.single().className)

                    return super.visitMethod(node)
                }
            })

            Assertions.assertNotNull(visitedMethod.singleOrNull { it.isConstructor })
            Assertions.assertNotNull(visitedMethod.singleOrNull { it.name == "readSomething" })
            Assertions.assertNotNull(visitedMethod.singleOrNull { it.name == "getFoo" })
            Assertions.assertNotNull(visitedMethod.singleOrNull { it.name == "getBoo" })
        }
    }

    fun checkComparatorInheritor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class Foo(val x : Int)
                class FooComparator : Comparator<Foo> {
                  override fun compare(firstFoo: Foo, secondFoo: Foo): Int =
                    firstFoo.x - secondFoo.x
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val fooComparator = uFile.findElementByTextFromPsi<UClass>("FooComparator", strict = false)
                .orFail("can't find class FooComparator")

            val lc = fooComparator.javaPsi
            Assertions.assertTrue(lc.extendsList?.referenceElements?.isEmpty() == true)
            Assertions.assertTrue(lc.implementsList?.referenceElements?.size == 1)
            Assertions.assertEquals("java.util.Comparator<Foo>", lc.implementsList?.referenceElements?.single()?.reference?.canonicalText)
        }
    }

    fun checkBoxedReturnTypeWhenOverridingNonPrimitive(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                abstract class ActivityResultContract<I, O> {
                  abstract fun parseResult(resultCode: Int, intent: Intent?): O
                }

                interface Intent

                class StartActivityForResult : ActivityResultContract<Intent, Boolean>() {
                  override fun parseResult(resultCode: Int, intent: Intent?): Boolean {
                    return resultCode == 42
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val sub = uFile.findElementByTextFromPsi<UClass>("StartActivityForResult", strict = false)
                .orFail("can't find class StartActivityForResult")

            val mtd = sub.methods.find { it.name == "parseResult" }
                .orFail("can't find method parseResult")

            Assertions.assertEquals("java.lang.Boolean", mtd.returnType?.canonicalText)
        }
    }

    private fun checkPsiType(psiType: PsiType, fqName: String = "TypeAnnotation") {
        val annotations = psiType.annotations.asList()
        val nullabilityAnnotation = annotations.find {
            when (it.qualifiedName) {
                JvmAnnotationNames.JETBRAINS_NULLABLE_ANNOTATION.asString(), JvmAnnotationNames.JETBRAINS_NOT_NULL_ANNOTATION.asString() -> true
                else -> false
            }
        }

        Assertions.assertEquals(1 + (1.takeIf { nullabilityAnnotation != null } ?: 0), psiType.annotations.size)
        val annotation = annotations.minus(listOfNotNull(nullabilityAnnotation)).single()
        Assertions.assertEquals(fqName, annotation.qualifiedName)
    }

    fun checkAnnotationOnPsiType(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                @Target(AnnotationTarget.TYPE)
                annotation class TypeAnnotation
                
                interface State<out T> {
                    val value: T
                }
                
                fun test(
                    i : @TypeAnnotation Int?,
                    s : @TypeAnnotation String?,
                    vararg vs : @TypeAnnotation Any,
                ): @TypeAnnotation State<String> {
                    return object : State<String> {
                        override val value: String = i?.toString() ?: s ?: "42"
                    }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val test = uFile.findElementByTextFromPsi<UMethod>("test", strict = false)
                .orFail("can't find fun test")
            val lightMethod = test.javaPsi

            Assertions.assertNotNull(lightMethod.returnType)
            checkPsiType(lightMethod.returnType!!)

            lightMethod.parameterList.parameters.forEach { psiParameter ->
                val psiTypeToCheck = (psiParameter.type as? PsiArrayType)?.componentType ?: psiParameter.type
                checkPsiType(psiTypeToCheck)
            }
        }
    }

    fun checkAnnotationOnPsiTypeArgument(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                @Target(AnnotationTarget.TYPE)
                annotation class TypeAnnotation
                
                fun test(
                    ins : List<@TypeAnnotation Int>,
                ): Array<@TypeAnnotation String> {
                    return ins.map { it.toString() }.toTypedArray()
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val test = uFile.findElementByTextFromPsi<UMethod>("test", strict = false)
                .orFail("can't find fun test")
            val lightMethod = test.javaPsi

            fun firstTypeArgument(psiType: PsiType?): PsiType? =
                (psiType as? PsiClassType)?.parameters?.get(0)
                    ?: (psiType as? PsiArrayType)?.componentType

            Assertions.assertNotNull(lightMethod.returnType)
            checkPsiType(firstTypeArgument(lightMethod.returnType)!!)

            lightMethod.parameterList.parameters.forEach { psiParameter ->
                checkPsiType(firstTypeArgument(psiParameter.type)!!)
            }
        }
    }

    fun checkUpperBoundWildcardForCtor(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                class FrameData(
                  frameStartNanos: Long,
                  frameDurationUiNanos: Long,
                  isJank: Boolean,
                  val states: List<StateInfo>
                )
                
                class StateInfo(val key: String, val value: String)
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            val cls = uFile.findElementByTextFromPsi<UClass>("FrameData", strict = false)
                .orFail("can't find class FrameData")
            val ctor = cls.javaPsi.constructors.single()
            val states = ctor.parameterList.parameters.last()
            Assertions.assertEquals("java.util.List<StateInfo>", states.type.canonicalText)
        }
    }

    fun checkUpperBoundWildcardForEnum(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                enum class PowerCategoryDisplayLevel {
                  BREAKDOWN, TOTAL
                }

                enum class PowerCategory {
                  CPU, MEMORY
                }

                class PowerMetric {
                  companion object {
                    @JvmStatic
                    fun Battery(): Type.Battery {
                      return Type.Battery()
                    }

                    @JvmStatic
                    fun Energy(
                      categories: Map<PowerCategory, PowerCategoryDisplayLevel> = emptyMap()
                    ): Type.Energy {
                      return Type.Energy(categories)
                    }

                    @JvmStatic
                    fun Power(
                      categories: Map<PowerCategory, PowerCategoryDisplayLevel> = emptyMap()
                    ): Type.Power {
                      return Type.Power(categories)
                    }
                  }

                  sealed class Type(var categories: Map<PowerCategory, PowerCategoryDisplayLevel> = emptyMap()) {
                    class Power(
                      powerCategories: Map<PowerCategory, PowerCategoryDisplayLevel> = emptyMap()
                    ) : Type(powerCategories)

                    class Energy(
                      energyCategories: Map<PowerCategory, PowerCategoryDisplayLevel> = emptyMap()
                    ) : Type(energyCategories)

                    class Battery : Type()
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!

            uFile.accept(object : AbstractUastVisitor() {
                override fun visitParameter(node: UParameter): Boolean {
                    val lc = node.javaPsi as? PsiParameter ?: return super.visitParameter(node)

                    val t = lc.type.canonicalText
                    if (t.contains("Map")) {
                        Assertions.assertEquals("java.util.Map<PowerCategory,? extends PowerCategoryDisplayLevel>", t)
                    }

                    return super.visitParameter(node)
                }
            })
        }
    }

    fun checkUpperBoundWildcardForVar(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                abstract class RoomDatabase {
                  @JvmField
                  protected var mCallbacks: List<Callback>? = null
                  
                  abstract class Callback {
                    open fun onCreate(db: RoomDatabase) {}
                  }
                }

                val sum: (Int) -> Int = { x: Int -> sum(x - 1) + x }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val fld = uFile.findElementByTextFromPsi<UField>("mCallbacks", strict = false)
                .orFail("can't find var mCallbacks")
            val mCallbacks = fld.javaPsi as? PsiField
            Assertions.assertEquals("java.util.List<? extends RoomDatabase.Callback>", mCallbacks?.type?.canonicalText)

            val top = uFile.findElementByTextFromPsi<UField>("sum", strict = false)
                .orFail("can't find val sum")
            val sum = top.javaPsi as? PsiField
            Assertions.assertEquals("kotlin.jvm.functions.Function1<java.lang.Integer,java.lang.Integer>", sum?.type?.canonicalText)
        }
    }

    fun checkUpperBoundForRecursiveTypeParameter(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                interface Alarm {
                  interface Builder<Self : Builder<Self>> {
                    fun build(): Alarm
                  }
                }

                abstract class AbstractAlarm<
                    Self : AbstractAlarm<Self, Builder>, Builder : AbstractAlarm.Builder<Builder, Self>>
                internal constructor(
                    val identifier: String,
                ) : Alarm {
                  abstract class Builder<Self : Builder<Self, Built>, Built : AbstractAlarm<Built, Self>> : Alarm.Builder<Self> {
                    private var identifier: String = ""

                    fun setIdentifier(text: String): Self {
                      this.identifier = text
                      return this as Self
                    }

                    final override fun build(): Built = TODO()
                  }
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val abstractAlarm = uFile.findElementByTextFromPsi<UClass>("AbstractAlarm", strict = false)
                .orFail("can't find AbstractAlarm")
            val builder = abstractAlarm.innerClasses.find { it.name == "Builder" }
                .orFail("can't find AbstractAlarm.Builder")
            Assertions.assertEquals(2, builder.javaPsi.typeParameters.size)
            val self = builder.javaPsi.typeParameters[0]
            Assertions.assertEquals(
                "AbstractAlarm.Builder<Self,Built>",
                self.bounds.joinToString { (it as? PsiType)?.canonicalText ?: "??" }
            )
            val built = builder.javaPsi.typeParameters[1]
            Assertions.assertEquals(
                "AbstractAlarm<Built,Self>",
                built.bounds.joinToString { (it as? PsiType)?.canonicalText ?: "??" }
            )
        }
    }

    fun checkDefaultValueOfAnnotation_Kotlin(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "main.kt", """
                annotation class IntDef(
                    vararg val value: Int = [],
                    val flag: Boolean = false,
                    val open: Boolean = false
                )
                
                @IntDef(value = [DisconnectReasons.ENGINE_DIED, DisconnectReasons.ENGINE_DETACHED])
                annotation class DisconnectReason

                object DisconnectReasons {
                    const val ENGINE_DIED: Int = 1
                    const val ENGINE_DETACHED: Int = 2
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val klass = uFile.findElementByTextFromPsi<UClass>("class DisconnectReason", strict = false)
                .orFail("can't convert to UClass")
            val lc = klass.uAnnotations.single().javaPsi!!
            val intValues = (lc.findAttributeValue("value") as? PsiArrayInitializerMemberValue)?.initializers
            Assertions.assertEquals(
                "[1, 2]",
                intValues?.joinToString(separator = ", ", prefix = "[", postfix = "]") { annoValue ->
                    (annoValue as? PsiLiteralExpression)?.value?.toString() ?: annoValue.text
                }
            )

            val flagValue = (lc.findAttributeValue("flag") as? PsiLiteralExpression)?.value
            Assertions.assertEquals("false", flagValue?.toString())
        }
    }

    fun checkDefaultValueOfAnnotation_Java(myFixture: JavaCodeInsightTestFixture) {
        myFixture.addClass(
            """
                import java.lang.annotation.Annotation;
                import java.lang.annotation.ElementType;
                import java.lang.annotation.Target;

                @Target({ElementType.METHOD, ElementType.CONSTRUCTOR})
                public @interface MyRestrictedApi {
                  String explanation();
                  Class<? extends Annotation>[] allowlistAnnotations() default {};
                  boolean allowedInTestonlyTargets() default false;
                }
            """.trimIndent()
        )
        myFixture.configureByText(
            "main.kt", """
                @Target(AnnotationTarget.FUNCTION) annotation class KAllowlist

                class Test {
                  @MyRestrictedApi(
                    explanation = "umbrella",
                    allowlistAnnotations = [KAllowlist::class],
                  )
                  fun foo() {}
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val foo = uFile.findElementByTextFromPsi<UMethod>("fun foo", strict = false)
                .orFail("can't convert to UMethod")
            val lc = foo.uAnnotations.single().javaPsi!!
            val annos = (lc.findAttributeValue("allowlistAnnotations") as? PsiArrayInitializerMemberValue)?.initializers
            Assertions.assertEquals(
                "[KAllowlist]",
                annos?.joinToString(separator = ", ", prefix = "[", postfix = "]") { annoValue ->
                    (annoValue as? PsiClassObjectAccessExpression)?.type?.canonicalText ?: annoValue.text
                }
            )

            val flagValue = (lc.findAttributeValue("allowedInTestonlyTargets") as? PsiLiteralExpression)?.value
            Assertions.assertEquals("false", flagValue?.toString())
        }
    }

    fun checkAnnotationParameterReference(myFixture: JavaCodeInsightTestFixture) {
        PsiReferenceContributor.EP_NAME.point.registerExtension(
            PsiReferenceContributorEP().apply {
                implementationClass = MyPsiReferenceContributor::class.java.name
                pluginDescriptor = DefaultPluginDescriptor("test")
            },
            myFixture.testRootDisposable
        )
        myFixture.configureByText(
            "main.kt",
            """
                @Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.FIELD)
                @Retention(AnnotationRetention.SOURCE)
                annotation class NamedAnno(val name: String)
                
                class User {
                    @NamedAnno(name = "aName") lateinit var fullName: String
                }
            """.trimIndent()
        )

        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val lc = uFile.findElementByTextFromPsi<UClass>("class User", strict = false)
                .orFail("can't convert to UClass").javaPsi
            val fullNameProperty = lc.findFieldByName("fullName", false) ?: error("unable to look up property `fullName`")
            val annotation = fullNameProperty.modifierList?.annotations?.singleOrNull()
                ?: error("expected the only one annotation")
            val annotationMemberValue =
                annotation.findDeclaredAttributeValue("name") as? PsiLiteralValue ?: error("expected PsiLiteralValue annotation")
            Assertions.assertEquals("aName", annotationMemberValue.value)
            val references = annotationMemberValue.references
            Assertions.assertEquals(1, references.size)
            Assertions.assertTrue(references[0].resolve() != null)
        }
    }

    class MyPsiReferenceContributor : PsiReferenceContributor(),
                                      KeyedLazyInstance<PsiReferenceContributor> {
        override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
            val referenceProvider = object : PsiReferenceProvider() {
                override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
                    val text = (element as KtStringTemplateExpression).text
                    return if (text == "\"aName\"") {
                        arrayOf(object : PsiReferenceBase<PsiElement?>(element, false) {
                            override fun resolve(): PsiElement? {
                                return element.originalElement
                            }
                        })
                    } else {
                        PsiReference.EMPTY_ARRAY
                    }
                }
            }
            registrar.registerReferenceProvider(
                PlatformPatterns.psiElement(KtStringTemplateExpression::class.java),
                referenceProvider,
                PsiReferenceRegistrar.HIGHER_PRIORITY
            )
        }

        override fun getKey(): String = "custom"

        override fun getInstance(): PsiReferenceContributor = this
    }

    fun checkContainingFile(myFixture: JavaCodeInsightTestFixture) {
        myFixture.configureByText(
            "test.kt", """
            class A
            class B
            fun foo(){}
            """.trimIndent()
        )
        runReadAction {
            val uFile = myFixture.file.toUElement()!!
            val aClass = uFile.findElementByTextFromPsi<UClass>("A", strict = false).orFail("can't find class A")
            val bClass = uFile.findElementByTextFromPsi<UClass>("B", strict = false).orFail("can't find class B")
            val fooFunction = uFile.findElementByTextFromPsi<UMethod>("foo", strict = false).orFail("can't find function foo")
            val aContainingFile = aClass.javaPsi.containingFile
            val bContainingFile = bClass.javaPsi.containingFile
            val fooContainingFile = fooFunction.javaPsi.containingFile
            Assertions.assertFalse(aContainingFile is KtFile)
            Assertions.assertFalse(bContainingFile is KtFile)
            Assertions.assertFalse(fooContainingFile is KtFile)
            Assertions.assertFalse(aContainingFile === bContainingFile, "different instances of fakeFile are expected")
            Assertions.assertFalse(aContainingFile === fooContainingFile, "different instances of fakeFile are expected")
            Assertions.assertTrue(aContainingFile == bContainingFile, "fakeFiles should be equal to each other")
            Assertions.assertTrue(aContainingFile == fooContainingFile, "fakeFiles should be equal to each other")
        }
    }

    fun checkContainingFileInFacadeFiles(myFixture: JavaCodeInsightTestFixture) {
        val file1 = myFixture.configureByText(
            "multifile1.kt", """
            @file:kotlin.jvm.JvmName("Multifile")
            @file:kotlin.jvm.JvmMultifileClass

            package declaration

            fun foo(): Int = 42
            """.trimIndent()
        )
        val file2 = myFixture.configureByText(
            "multifile2.kt", """
            @file:kotlin.jvm.JvmName("Multifile")
            @file:kotlin.jvm.JvmMultifileClass

            package declaration

            fun String.buzz(): String = "$this... zzz..."
            """.trimIndent()
        )
        runReadAction {
            val uFile1 = file1.toUElement()!!
            val uFile2 = file2.toUElement()!!
            val aClass = uFile1.findElementByTextFromPsi<UClass>("foo", strict = false).orFail("can't find function foo")
            val bClass = uFile2.findElementByTextFromPsi<UClass>("buzz", strict = false).orFail("can't find function buzz")
            val aContainingFile = aClass.javaPsi.containingFile
            val bContainingFile = bClass.javaPsi.containingFile
            Assertions.assertFalse(aContainingFile is KtFile)
            Assertions.assertFalse(bContainingFile is KtFile)
            Assertions.assertFalse(aContainingFile === bContainingFile, "different instances of fakeFile are expected")
            Assertions.assertTrue(aContainingFile == bContainingFile, "fakeFiles should be equal to each other")
        }
    }

}