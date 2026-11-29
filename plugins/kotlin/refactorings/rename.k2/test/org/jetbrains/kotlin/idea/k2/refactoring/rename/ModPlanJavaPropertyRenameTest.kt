// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMethod
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.impl.ModPlanFlow
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions
import com.intellij.refactoring.modplan.rename.impl.ModPlanRenameFlow
import com.intellij.refactoring.rename.ModPlanJavaRenameOptions
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.refactoring.rename.ModPlanKotlinRenameOptions
import org.jetbrains.kotlin.idea.refactoring.rename.RenameJavaSyntheticPropertyHandler
import org.jetbrains.kotlin.idea.refactoring.rename.findSyntheticProperty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The rename on the ModPlan engine of a Java property that Kotlin reads as a property, in the cases that a legacy test cannot show: from a
 * Kotlin access, as LSP and MCP start it with [ModPlanRenameOptions.START_PLACE] and as the rename dialog starts it with the wrapper of
 * [RenameJavaSyntheticPropertyHandler], and a rename and its way back. The rename asks whether the other accessor is renamed too, and the
 * Kotlin code stays valid with both answers. The renames of the Java getter or setter are legacy tests, such as
 * `testData/rename/javaPropertyGetterKeepsTheSetter`, which also run on the ModPlan engine.
 */
@TestApplication
class ModPlanJavaPropertyRenameTest : AbstractModPlanKotlinRenameTest() {
    private lateinit var hasCount: PsiFile
    private lateinit var bean: PsiFile
    private lateinit var javaUser: PsiFile
    private lateinit var usage: PsiFile

    @BeforeEach
    fun addFiles() {
        hasCount = myFixture.addFileToProject("HasCount.java", hasCountText("getCount"))
        bean = myFixture.addFileToProject("Bean.java", beanText("getCount", "setCount"))
        javaUser = myFixture.addFileToProject("JavaUser.java", javaUserText("getCount", "setCount"))
        usage = myFixture.addFileToProject("usage.kt", USAGE_BEFORE)
    }

    @Test
    fun testRenameAtAKotlinAccessRenamesTheGetterAndTheSetter() {
        execute { planAtKotlinAccess("val a = bean.count", "hit", renamesSetter = true) }

        assertRenamedWithBoth("getHit", "setHit")
    }

    @Test
    fun testRenameAtAKotlinAccessWithoutTheSetterWritesSetterCalls() {
        execute { planAtKotlinAccess("val a = bean.count", "hit", renamesSetter = false) }

        assertRenamedWithoutSetter()
    }

    /**
     * The answer no to the base method question renames the accessors of `Bean` only, as the legacy rename does. The getter of `Bean` loses
     * `@Override`.
     */
    @Test
    fun testRenameAtAKotlinAccessWithoutTheBaseMethodKeepsTheBaseGetter() {
        val options = ModPlanOptionValues.EMPTY.with(ModPlanJavaRenameOptions.RENAME_BASE_METHOD, false)
            .with(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR, true)
        execute { planAt(findDeclaration<PsiMethod>(bean, "getCount"), "val a = bean.count", "hit", options) }

        assertRenamedWithBoth("getHit", "setHit", baseGetterName = "getCount")
    }

    @Test
    fun testRenameOfTheWrapperOfTheRenameDialogIsTheRenameAtTheKotlinAccess() {
        val wrapper = runReadActionBlocking {
            findSyntheticProperty(usage, usage.text.indexOf("count"))
        }
        assertNotNull(wrapper)
        execute { ModPlanRenameTestSupport.planOnModPlan(project, wrapper!!, "hit", answers(renamesSetter = true)) }

        assertRenamedWithBoth("getHit", "setHit")
    }

    /** The place of a Java call of the getter names the method, not the property. */
    @Test
    fun testStartPlaceAtAJavaCallKeepsTheMethodName() {
        execute { planAt(findDeclaration<PsiMethod>(bean, "getCount"), "bean.getCount()", "hit", answers(renamesSetter = true), javaUser) }

        assertEquals(beanText("hit", "setCount"), runReadActionBlocking { bean.text })
    }

    @Test
    fun testRenameAtAKotlinAccessAndBackGivesTheOriginalText() {
        execute { planAtKotlinAccess("val a = bean.count", "hit", renamesSetter = true) }
        execute { planAtKotlinAccess("val a = bean.hit", "count", renamesSetter = true, getterName = "getHit") }

        assertEquals(hasCountText("getCount"), runReadActionBlocking { hasCount.text })
        assertEquals(beanText("getCount", "setCount"), runReadActionBlocking { bean.text })
        assertEquals(javaUserText("getCount", "setCount"), runReadActionBlocking { javaUser.text })
        assertEquals(USAGE_BEFORE, runReadActionBlocking { usage.text })
    }

    @Test
    fun testRenameOfTheJavaGetterAndBackGivesTheOriginalText() {
        execute { plan(findDeclaration<PsiMethod>(bean, "getCount"), "getHit", answers(renamesSetter = true)) }
        execute { plan(findDeclaration<PsiMethod>(bean, "getHit"), "getCount", answers(renamesSetter = true)) }

        assertEquals(beanText("getCount", "setCount"), runReadActionBlocking { bean.text })
        assertEquals(USAGE_BEFORE, runReadActionBlocking { usage.text })
    }

    /** The second rename asks nothing: `setCount` names the property `count` again. The setter calls of the first rename stay calls. */
    @Test
    fun testRenameOfTheJavaGetterWithoutTheSetterAndBackKeepsTheSetterCalls() {
        execute { plan(findDeclaration<PsiMethod>(bean, "getCount"), "getHit", answers(renamesSetter = false)) }
        execute { plan(findDeclaration<PsiMethod>(bean, "getHit"), "getCount", answers(renamesSetter = false)) }

        assertEquals(beanText("getCount", "setCount"), runReadActionBlocking { bean.text })
        assertEquals("""
            fun use(bean: Bean) {
                val a = bean.count
                bean.setCount(a + 1)
                bean.setCount(bean.count.inc())
                bean.setCount(bean.count + 2)
                bean.getCount()
                bean.setCount(5)
            }
            """.trimIndent(), runReadActionBlocking { usage.text })
    }

    @Test
    fun testRenameOfAGetterWithoutASetterRenamesTheKotlinRead() {
        val reader = myFixture.addFileToProject("Reader.java", "public class Reader {\n  public int getSize() { return 0; }\n}")
        val read = myFixture.addFileToProject("read.kt", "fun read(reader: Reader) = reader.size")

        execute { planAt(findDeclaration<PsiMethod>(reader, "getSize"), "reader.size", "length", answers(renamesSetter = false), read) }

        assertEquals("public class Reader {\n  public int getLength() { return 0; }\n}", runReadActionBlocking { reader.text })
        assertEquals("fun read(reader: Reader) = reader.length", runReadActionBlocking { read.text })
    }

    @Test
    fun testRenameAtAKotlinAccessOfAnIsPropertyRenamesTheAccessors() {
        val (flag, user) = addIsProperty()

        execute { planAt(findDeclaration<PsiMethod>(flag, "isActive"), "flag.isActive", "isEnabled", answers(renamesSetter = true), user) }

        assertEquals(isPropertyText("isEnabled", "setEnabled"), runReadActionBlocking { flag.text })
        assertEquals(
            "fun use(flag: Flag) {\n    val active = flag.isEnabled\n    flag.isEnabled = !active\n}",
            runReadActionBlocking { user.text },
        )
    }

    @Test
    fun testRenameAtAKotlinAccessOfAnIsPropertyWithoutTheSetterWritesSetterCalls() {
        val (flag, user) = addIsProperty()

        execute { planAt(findDeclaration<PsiMethod>(flag, "isActive"), "flag.isActive", "isEnabled", answers(renamesSetter = false), user) }

        assertEquals(isPropertyText("isEnabled", "setActive"), runReadActionBlocking { flag.text })
        assertEquals(
            "fun use(flag: Flag) {\n    val active = flag.isEnabled\n    flag.setActive(!active)\n}",
            runReadActionBlocking { user.text },
        )
    }

    /** The rename dialog gets the wrapper of the property from the rename handler, and runs it on the ModPlan flow. */
    @Test
    fun testRenameOfTheWrapperInTheRenameDialogRunsOnModPlan() {
        Registry.get("refactoring.rename.modPlan").setValue(true, testRootDisposable)
        ModPlanRenameFlow.failOnLegacyInTests(testRootDisposable)
        val counter = myFixture.addFileToProject("Counter.java", "public class Counter {\n  public int getTotal() { return 0; }\n  public void setTotal(int total) {}\n}")
        val user = myFixture.addFileToProject("counter.kt", "fun use(counter: Counter) {\n    counter.total = counter.total + 1\n}")
        val wrapper = runReadActionBlocking { findSyntheticProperty(user, user.text.indexOf("total")) }
        assertNotNull(wrapper)

        val result = runInEdtWithAnalysis { RenameProcessor(project, wrapper!!, "sum", false, false).runOnModPlan(false) }

        assertEquals(ModPlanFlow.Result.DONE, result)
        assertEquals(
            "public class Counter {\n  public int getSum() { return 0; }\n  public void setSum(int total) {}\n}",
            runReadActionBlocking { counter.text },
        )
        assertEquals("fun use(counter: Counter) {\n    counter.sum = counter.sum + 1\n}", runReadActionBlocking { user.text })
    }

    private fun addIsProperty(): Pair<PsiFile, PsiFile> =
        myFixture.addFileToProject("Flag.java", isPropertyText("isActive", "setActive")) to
            myFixture.addFileToProject("flag.kt", "fun use(flag: Flag) {\n    val active = flag.isActive\n    flag.isActive = !active\n}")

    private fun planAtKotlinAccess(snippet: String, newName: String, renamesSetter: Boolean, getterName: String = "getCount") =
        planAt(findDeclaration<PsiMethod>(bean, getterName), snippet, newName, answers(renamesSetter))

    /**
     * @return the plan of the rename of [subject], as LSP and MCP make it: the start place is the property name in [snippet] of [file]
     */
    private fun planAt(
        subject: PsiElement,
        snippet: String,
        newName: String,
        options: ModPlanOptionValues,
        file: PsiFile = usage,
    ) = run {
        val snippetOffset = runReadActionBlocking { file.text.indexOf(snippet) }
        assertTrue(snippetOffset >= 0, "no $snippet in ${file.name}")
        val name = snippet.substringAfterLast('.').substringBefore(' ').substringBefore('(')
        val offset = snippetOffset + snippet.lastIndexOf(name)
        val startPlace = runReadActionBlocking { ModPlanRenameOptions.formatStartPlace(file, offset) }
        plan(subject, newName, options.with(ModPlanRenameOptions.START_PLACE, startPlace))
    }

    private fun answers(renamesSetter: Boolean): ModPlanOptionValues =
        ModPlanOptionValues.EMPTY.with(ModPlanJavaRenameOptions.RENAME_BASE_METHOD, true)
            .with(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR, renamesSetter)

    private fun assertRenamedWithBoth(getterName: String, setterName: String, baseGetterName: String = getterName) {
        assertEquals(hasCountText(baseGetterName), runReadActionBlocking { hasCount.text })
        // The getter that no longer overrides the base getter loses @Override.
        val expectedBean = beanText(getterName, setterName)
        assertEquals(
            if (baseGetterName == getterName) expectedBean else expectedBean.replace("@Override ", ""),
            runReadActionBlocking { bean.text },
        )
        assertEquals(javaUserText(getterName, setterName), runReadActionBlocking { javaUser.text })
        assertEquals("""
            fun use(bean: Bean) {
                val a = bean.hit
                bean.hit = a + 1
                bean.hit++
                bean.hit += 2
                bean.getHit()
                bean.setHit(5)
            }
            """.trimIndent(), runReadActionBlocking { usage.text })
    }

    private fun assertRenamedWithoutSetter() {
        assertEquals(hasCountText("getHit"), runReadActionBlocking { hasCount.text })
        assertEquals(beanText("getHit", "setCount"), runReadActionBlocking { bean.text })
        assertEquals(javaUserText("getHit", "setCount"), runReadActionBlocking { javaUser.text })
        assertEquals("""
            fun use(bean: Bean) {
                val a = bean.hit
                bean.setCount(a + 1)
                bean.setCount(bean.hit.inc())
                bean.setCount(bean.hit + 2)
                bean.getHit()
                bean.setCount(5)
            }
            """.trimIndent(), runReadActionBlocking { usage.text })
    }

    private companion object {
        val USAGE_BEFORE = """
            fun use(bean: Bean) {
                val a = bean.count
                bean.count = a + 1
                bean.count++
                bean.count += 2
                bean.getCount()
                bean.setCount(5)
            }
            """.trimIndent()

        fun hasCountText(getterName: String) = "public interface HasCount {\n  int $getterName();\n}"

        fun beanText(getterName: String, setterName: String) = """
            public class Bean implements HasCount {
              private int count;
              @Override public int $getterName() { return count; }
              public void $setterName(int count) { this.count = count; }
            }
            """.trimIndent()

        fun javaUserText(getterName: String, setterName: String) = """
            public class JavaUser {
              void use(Bean bean) { bean.$setterName(bean.$getterName() + 1); }
            }
            """.trimIndent()

        fun isPropertyText(getterName: String, setterName: String) = """
            public class Flag {
              private boolean active;
              public boolean $getterName() { return active; }
              public void $setterName(boolean active) { this.active = active; }
            }
            """.trimIndent()
    }
}
