// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.codeInspection.options.CustomComponentExtension
import com.intellij.codeInspection.options.OptCheckbox
import com.intellij.codeInspection.options.OptCheckboxList
import com.intellij.codeInspection.options.OptGroup
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModEditOptions
import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.refactoring.listeners.JavaRefactoringListenerManager
import com.intellij.refactoring.listeners.MoveMemberListener
import com.intellij.refactoring.listeners.RefactoringEventData
import com.intellij.refactoring.listeners.RefactoringEventListener
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpFlow
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanExecutionResult
import com.intellij.refactoring.modplan.ModPlanExecutor
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.impl.ModPlanFlowUi
import com.intellij.refactoring.modplan.impl.ModPlanTestFlowUi
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ModPlanTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import com.intellij.util.containers.MultiMap
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfoStorage
import org.jetbrains.kotlin.idea.refactoring.pullUp.KotlinPullUpDialog
import org.jetbrains.kotlin.idea.refactoring.pullUp.KotlinPullUpQuestion
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The interactive Kotlin pull up on the ModPlan engine: the question, its fallback form and the flow. The data of the legacy tests run in
 * [K2PullUpOnModPlanTestGenerated] through the handler, and check the written text.
 */
@TestApplication
class K2PullUpFlowOnModPlanTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project

    /** Each control of the form sets its option: the target class, the members and the members to make abstract. */
    @Test
    fun testTheFallbackFormAnswersTheOptions() {
        val source = configureClasses("open class Base\nopen class Middle : Base()\nclass Source : Middle() { fun foo() {} fun bar() {} }")
        val fooKey = createKey(findFunction(source, "foo"))
        val barKey = createKey(findFunction(source, "bar"))
        val question = findQuestion(source, ModPlanOptionValues.EMPTY)
        ExtensionTestUtil.maskExtensions(CustomComponentExtension.EP_NAME, listOf(), myFixture.testRootDisposable)
        var answers: ModPlanOptionValues? = null
        val command = runInBackground {
            ModPlanQuestion.askCommand("Pull Up", question, ModPlanOptionValues.EMPTY) { values ->
                answers = values
                ModCommand.nop()
            }
        } as ModEditOptions<*>

        answerForm(command, question, "Middle", setOf(fooKey, barKey), setOf(fooKey))

        assertEquals("Middle", answers!!.get(ModPlanPullUpOptions.TARGET_CLASS))
        assertEquals(setOf(fooKey, barKey), answers!!.chosenKeys(ModPlanPullUpOptions.MEMBERS))
        assertEquals(setOf(fooKey), answers!!.chosenKeys(ModPlanPullUpOptions.ABSTRACT_MEMBERS))

        val plan = runInBackground { ModPlanPullUpRefactoring.getInstance().plan(createRequest(source, answers!!)) }
        execute(plan as ModPlan.AcceptedPlan)
        val text = getText()
        assertTrue(text.contains("abstract fun foo()"), text)
        assertTrue(text.contains("fun bar()") && !text.contains("abstract fun bar()"), text)
        assertTrue(text.contains("override fun foo()"), text)
    }

    /**
     * With one target class, the form lists only the members that it takes. The interface `Base` cannot take the internal `bar`, and
     * `implements Base` cannot go to `Base` itself.
     */
    @Test
    fun testTheFallbackFormOfOneInterfaceTargetHidesTheMembersThatItCannotTake() {
        val source = configureClasses("interface Base\nclass Source : Base { fun foo() {}\n internal fun bar() {} }")

        val question = findQuestion(source, ModPlanOptionValues.EMPTY)
        val form = runInBackground { question.fallback() } as ModPlanQuestion.Form

        assertEquals("members_foo fun foo() > abstractMembers_foo Make Abstract", describeMembers(form))
    }

    /**
     * With several target classes, the form lists each member that one of them takes. The validator explains why the chosen target class
     * cannot take a chosen member, and gives no message for a target class that takes them all.
     */
    @Test
    fun testTheFallbackFormOfSeveralTargetsExplainsWhyTheChosenTargetCannotTakeAMember() {
        val source = configureClasses("open class Base\ninterface Shape\nclass Source : Base(), Shape { internal fun bar() {} }")
        val barKey = createKey(findFunction(source, "bar"))

        val question = findQuestion(source, ModPlanOptionValues.EMPTY)
        val form = runInBackground { question.fallback() } as ModPlanQuestion.Form
        val validator = form.validator()!!
        val memberPrefix = ModPlanPullUpOptions.MEMBERS.id + "_"
        val memberKeys = form.pane().allControls().map { it.bindId() }.filter { it.startsWith(memberPrefix) }.map { it.removePrefix(memberPrefix) }
        val chosenBar = ModPlanOptionValues.EMPTY.withChosenKeys(ModPlanPullUpOptions.MEMBERS, memberKeys, listOf(barKey))
        val chosenAll = ModPlanOptionValues.EMPTY.withChosenKeys(ModPlanPullUpOptions.MEMBERS, memberKeys, memberKeys)

        assertEquals("members_Shape implements Shape\nmembers_bar internal fun bar() > abstractMembers_bar Make Abstract", describeMembers(form))
        assertEquals(ModPlanPullUpOptions.TARGET_CLASS.id, validator.bindId())
        assertEquals(
            "'internal fun bar()' is internal. Interface Shape cannot hold internal members.",
            validator.errorMessage().apply(chosenBar.with(ModPlanPullUpOptions.TARGET_CLASS, "Shape")),
        )
        assertEquals(
            "'implements Shape' cannot move to Shape. Then Shape would extend itself. " +
            "'internal fun bar()' is internal. Interface Shape cannot hold internal members.",
            validator.errorMessage().apply(chosenAll.with(ModPlanPullUpOptions.TARGET_CLASS, "Shape")),
        )
        assertNull(validator.errorMessage().apply(chosenAll.with(ModPlanPullUpOptions.TARGET_CLASS, "Base")))
    }

    /** The flow asks the question with the members at the caret as the start selection, and writes the answers. */
    @Test
    fun testTheFlowAsksTheQuestionAndPullsUpTheAnswers() {
        val source = configureClasses("open class Base\nclass Source : Base() { fun foo() {} }")
        val foo = findFunction(source, "foo")
        val fooKey = createKey(foo)
        val askedValues = ArrayList<ModPlanOptionValues>()
        replaceFlowUi(object : ModPlanTestFlowUi() {
            override fun ask(project: Project, title: String, question: ModPlanQuestion, initialValues: ModPlanOptionValues): ModPlanOptionValues {
                askedValues += initialValues
                return initialValues.with(ModPlanPullUpOptions.TARGET_CLASS, "Base").with(ModPlanPullUpOptions.MEMBERS, fooKey)
            }
        })

        runInEdt { assertTrue(ModPlanPullUpFlow.start(project, source, listOf(foo), true)) }

        assertEquals(1, askedValues.size)
        assertEquals(fooKey, askedValues.single().get(ModPlanPullUpOptions.PRESELECTED_MEMBERS))
        assertEquals(listOf("foo"), findFunctionNames("Base"))
        assertEquals(emptyList<String>(), findFunctionNames("Source"))
    }

    /**
     * The conflicts are shown after the question. If the user cancels them, the question is asked again with the start values of the
     * first time. The second answer goes through.
     */
    @Test
    fun testTheFlowAsksAgainAfterTheCancelOfTheConflicts() {
        val source = configureClasses("open class Base\nclass Source : Base() { private var x = 0\n fun foo() { x++ } }")
        val foo = findFunction(source, "foo")
        val fooKey = createKey(foo)
        val askedValues = ArrayList<ModPlanOptionValues>()
        val shownConflicts = ArrayList<MultiMap<PsiElement, String>>()
        replaceFlowUi(object : ModPlanTestFlowUi() {
            override fun ask(project: Project, title: String, question: ModPlanQuestion, initialValues: ModPlanOptionValues): ModPlanOptionValues {
                askedValues += initialValues
                return initialValues.with(ModPlanPullUpOptions.TARGET_CLASS, "Base").with(ModPlanPullUpOptions.MEMBERS, fooKey)
            }

            override fun confirmConflicts(project: Project, conflicts: MultiMap<PsiElement, String>): Boolean {
                shownConflicts += conflicts
                return shownConflicts.size > 1
            }
        })

        runInEdt { assertTrue(ModPlanPullUpFlow.start(project, source, listOf(foo), true)) }

        assertEquals(2, shownConflicts.size)
        assertEquals(2, askedValues.size)
        assertFalse(askedValues[1].has(ModPlanPullUpOptions.TARGET_CLASS))
        assertEquals(fooKey, askedValues[1].get(ModPlanPullUpOptions.PRESELECTED_MEMBERS))
        assertEquals(listOf("foo"), findFunctionNames("Base"))
    }

    /** A Kotlin target class with no light class goes to the write events as it is. An `expect` class has no light class. */
    @Test
    fun testATargetWithNoLightClassIsTheTargetOfTheEvents() {
        val source = configureClasses("expect open class Base\nclass Source : Base() { fun foo() {} }")
        val base = ReadAction.computeBlocking<KtClass, RuntimeException> {
            (myFixture.file as KtFile).declarations.filterIsInstance<KtClass>().first { it.name == "Base" }
        }
        assertNull(ReadAction.computeBlocking<PsiClass?, RuntimeException> { base.findPsiClass() })
        val optionValues = ModPlanOptionValues.EMPTY
            .with(ModPlanPullUpOptions.TARGET_CLASS, "Base")
            .with(ModPlanPullUpOptions.MEMBERS, createKey(findFunction(source, "foo")))

        val plan = runInBackground { ModPlanPullUpRefactoring.getInstance().plan(createRequest(source, optionValues)) }

        assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan)
    }

    /** The engine writes nothing if a member of the plan is gone after the analysis: the plan is stale, and no text changes. */
    @Test
    fun testAMemberThatIsGoneAfterTheAnalysisMakesThePlanStale() {
        val source = configureClasses("open class Base\nclass Source : Base() { fun foo() {} fun bar() {} }")
        val foo = findFunction(source, "foo")
        val optionValues = ModPlanOptionValues.EMPTY
            .with(ModPlanPullUpOptions.TARGET_CLASS, "Base")
            .with(ModPlanPullUpOptions.MEMBERS, createKey(foo))
        val plan = runInBackground { ModPlanPullUpRefactoring.getInstance().plan(createRequest(source, optionValues)) } as ModPlan.AcceptedPlan
        runInEdt { WriteCommandAction.runWriteCommandAction(project) { foo.delete() } }
        val textBefore = getText()

        var result: ModPlanExecutionResult? = null
        runInEdt { result = ModPlanExecutor.execute(plan.execution, false, plan.writeEvents) }

        assertInstanceOf(ModPlanExecutionResult.Stale::class.java, result)
        assertEquals(textBefore, getText())
    }

    /**
     * The flow and the legacy processor tell the listeners the same: the id, the source class and the members before the write, the target
     * class after it, the moved members, and the undo and the redo.
     */
    @Test
    fun testTheEventsOfTheFlowAreTheEventsOfTheLegacyProcessor() {
        val legacyJournal = writeAndRecordEvents("1", isLegacy = true)
        val flowJournal = writeAndRecordEvents("2", isLegacy = false)

        assertEquals(legacyJournal, flowJournal)
        assertEquals(
            listOf(
                "started refactoring.pull.up Source [foo, bar]", "done refactoring.pull.up Base",
                "undo refactoring.pull.up", "redo refactoring.pull.up",
            ),
            flowJournal.filter { !it.startsWith("moved") },
        )
    }

    /**
     * @param suffix the suffix of the names of the classes, so that two runs have their own classes
     * @return what the listeners hear, with no digits in the names
     */
    private fun writeAndRecordEvents(suffix: String, isLegacy: Boolean): List<String> {
        val file = myFixture.addFileToProject(
            "Events$suffix.kt",
            "open class Base$suffix\nclass Source$suffix : Base$suffix() { fun foo() {} fun bar() {} }",
        ) as KtFile
        val (base, source) = ReadAction.computeBlocking<Pair<KtClass, KtClass>, RuntimeException> {
            val classes = file.declarations.filterIsInstance<KtClass>()
            classes.first { it.name == "Base$suffix" } to classes.first { it.name == "Source$suffix" }
        }
        val infos = ReadAction.computeBlocking<List<KotlinMemberInfo>, RuntimeException> { KotlinMemberInfoStorage(source).getClassMemberInfos(source) }
            .filter { it.member is KtNamedFunction }
            .onEach { it.isChecked = true }
        val journal = ArrayList<String>()
        if (!isLegacy) {
            val answers = ReadAction.computeBlocking<ModPlanOptionValues, RuntimeException> {
                KotlinPullUpQuestion.createAnswers(ModPlanOptionValues.EMPTY, base, infos)!!
            }
            ModPlanPullUpFlow.answerInTests({ answers }, myFixture.testRootDisposable)
        }
        // The undo of a global command asks the user to confirm.
        TestDialogManager.setTestDialog(TestDialog.OK, myFixture.testRootDisposable)
        project.messageBus.connect(myFixture.testRootDisposable).subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, object : RefactoringEventListener {
            override fun refactoringStarted(refactoringId: String, beforeData: RefactoringEventData?) {
                val sourceElement = beforeData?.getUserData(RefactoringEventData.PSI_ELEMENT_KEY)
                val members = beforeData?.getUserData(RefactoringEventData.PSI_ELEMENT_ARRAY_KEY)
                journal += "started $refactoringId ${nameOf(sourceElement)} ${members?.map { nameOf(it) }}"
            }

            override fun refactoringDone(refactoringId: String, afterData: RefactoringEventData?) {
                journal += "done $refactoringId ${nameOf(afterData?.getUserData(RefactoringEventData.PSI_ELEMENT_KEY))}"
            }

            override fun undoRefactoring(refactoringId: String) {
                journal += "undo $refactoringId"
            }

            override fun redoRefactoring(refactoringId: String) {
                journal += "redo $refactoringId"
            }
        })
        val listener = MoveMemberListener { aClass, member -> journal += "moved ${aClass.name} -> ${member.containingClass?.name}.${member.name}" }
        JavaRefactoringListenerManager.getInstance(project).addMoveMembersListener(listener)
        try {
            runInEdt {
                if (isLegacy) {
                    KotlinPullUpDialog.createProcessor(source, base, infos).run()
                } else {
                    assertTrue(ModPlanPullUpFlow.start(project, source, emptyList(), false))
                }
                val undoManager = UndoManager.getInstance(project)
                undoManager.undo(null)
                undoManager.redo(null)
            }
        } finally {
            JavaRefactoringListenerManager.getInstance(project).removeMoveMembersListener(listener)
        }
        return journal.map { line -> line.replace(Regex("\\d"), "") }
    }

    private fun nameOf(element: PsiElement?): String? = ReadAction.computeBlocking<String?, RuntimeException> {
        when (element) {
            is PsiNamedElement -> element.name
            else -> null
        }
    }

    /**
     * @return the checkboxes of the members, one per line: the bindId and the label, and the checkbox "Make abstract" under it after `>`.
     * The bindId ends with the member key; the place of the member after the name is left out, such as `members_foo` for the key
     * `foo /src/Source.kt:1:20`
     */
    private fun describeMembers(form: ModPlanQuestion.Form): String {
        val group = form.pane().components()[1] as OptGroup
        val members = group.children().single() as OptCheckboxList
        return members.children().joinToString("\n") { checkbox ->
            describeCheckbox(checkbox) + checkbox.children().joinToString("") { child -> " > " + describeCheckbox(child as OptCheckbox) }
        }
    }

    private fun describeCheckbox(checkbox: OptCheckbox): String = checkbox.bindId().substringBefore(' ') + " " + checkbox.label().label()

    /** Sets the controls of the fallback form of [question], then finishes the dialog of [command]. */
    private fun answerForm(command: ModEditOptions<*>, question: ModPlanQuestion.Custom, target: String, memberKeys: Set<String>, abstractKeys: Set<String>) {
        val form = runInBackground { question.fallback() } as ModPlanQuestion.Form
        runInEdt {
            val container = command.containerSupplier().get()
            val controller = container.optionController
            controller.setOption(ModPlanPullUpOptions.TARGET_CLASS.id, target)
            val memberPrefix = ModPlanPullUpOptions.MEMBERS.id + "_"
            val abstractPrefix = ModPlanPullUpOptions.ABSTRACT_MEMBERS.id + "_"
            for (bindId in form.pane().allControls().map { it.bindId() }) {
                when {
                    bindId.startsWith(memberPrefix) -> controller.setOption(bindId, bindId.removePrefix(memberPrefix) in memberKeys)
                    bindId.startsWith(abstractPrefix) -> controller.setOption(bindId, bindId.removePrefix(abstractPrefix) in abstractKeys)
                }
            }
            @Suppress("UNCHECKED_CAST")
            (command.nextCommand() as java.util.function.Function<Any, ModCommand>).apply(container)
        }
    }

    private fun replaceFlowUi(flowUi: ModPlanFlowUi) {
        ApplicationManager.getApplication().replaceService(ModPlanFlowUi::class.java, flowUi, myFixture.testRootDisposable)
    }

    private fun findAskedQuestions(source: KtClass, optionValues: ModPlanOptionValues): List<ModPlanQuestion> {
        val askedQuestions = ArrayList<ModPlanQuestion>()
        val request = createRequest(source, optionValues)
        runInBackground {
            ModPlanTestUtil.runAnswering(request, ModPlanPullUpRefactoring.getInstance()::chain) { question, currentValues ->
                askedQuestions += question
                currentValues
            }
        }
        return askedQuestions
    }

    private fun findQuestion(source: KtClass, optionValues: ModPlanOptionValues): ModPlanQuestion.Custom =
        findAskedQuestions(source, optionValues).first() as ModPlanQuestion.Custom

    private fun configureClasses(text: String): KtClass {
        val file = myFixture.configureByText("Main.kt", text) as KtFile
        return ReadAction.computeBlocking<KtClass, RuntimeException> { file.declarations.filterIsInstance<KtClass>().first { it.name == "Source" } }
    }

    private fun findFunction(aClass: KtClass, name: String): KtNamedFunction =
        ReadAction.computeBlocking<KtNamedFunction, RuntimeException> { aClass.declarations.filterIsInstance<KtNamedFunction>().first { it.name == name } }

    private fun findFunctionNames(className: String): List<String> = ReadAction.computeBlocking<List<String>, RuntimeException> {
        val file = myFixture.file as KtFile
        val aClass = file.declarations.filterIsInstance<KtClass>().first { it.name == className }
        aClass.declarations.filterIsInstance<KtNamedFunction>().mapNotNull { it.name }
    }

    private fun createKey(member: KtNamedDeclaration): String =
        ReadAction.computeBlocking<String, RuntimeException> { ModPlanPullUpOptions.createMemberKey(member)!! }

    private fun createRequest(source: KtClass, optionValues: ModPlanOptionValues): ModPlanRequest =
        ReadAction.computeBlocking<ModPlanRequest, RuntimeException> { ModPlanRequest(project, listOf(SymbolPointer.of(source)), optionValues) }

    private fun execute(plan: ModPlan.AcceptedPlan) {
        runInEdt { assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(plan.execution, false, plan.writeEvents)) }
    }

    private fun getText(): String = ReadAction.computeBlocking<String, RuntimeException> { myFixture.file.text }

    private fun runInEdt(action: () -> Unit) {
        com.intellij.testFramework.EdtTestUtil.runInEdtAndWait<RuntimeException> { action() }
    }

    private fun <T> runInBackground(computation: () -> T): T = PlatformTestUtil.waitForFuture(
        ApplicationManager.getApplication().executeOnPooledThread<T> { ReadAction.computeBlocking<T, RuntimeException> { computation() } }
    )

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
