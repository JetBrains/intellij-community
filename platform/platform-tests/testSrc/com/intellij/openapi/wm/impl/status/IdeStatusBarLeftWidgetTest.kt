// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.status

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Insets
import java.lang.reflect.Proxy
import java.util.EnumSet
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities

@TestApplication
internal class IdeStatusBarLeftWidgetTest {
  @Test
  fun `coroutine addWidget mounts in WEST on UI, preserves custom border, and leaves empty leftPanel with zero width and insets`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
      val statusBarScope = childScope("StatusBarTest")
      val widgetScope = childScope("LeftWidgetScope")
      val customBorder = BorderFactory.createLineBorder(Color.RED, 2)
      val createdOnPureUi = AtomicBoolean()
      val disposedOnPureUi = AtomicBoolean()
      val button = JButton("Left app widget").apply {
        border = customBorder
      }
      val widget = object : CustomStatusBarWidget {
        override fun ID(): String = "TestLeftCustomWidget"

        override fun getComponent(): JComponent {
          createdOnPureUi.set(EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired)
          return button
        }

        override fun dispose() {
          disposedOnPureUi.set(EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired)
        }
      }

      try {
        val statusBar = withContext(uiContext) {
          IdeStatusBarImpl(parentCs = statusBarScope, getProject = { null }, addToolWindowWidget = false)
        }

        withContext(uiContext) {
          assertThat((statusBar.layout as BorderLayout).getLayoutComponent(BorderLayout.WEST)).isNull()
        }

        val mountJob = statusBar.addWidget(
          coroutineScope = widgetScope,
          widget = widget,
          position = Position.LEFT,
          order = LoadingOrder.ANY,
        )

        awaitCondition {
          withContext(uiContext) { statusBar.getWidget(widget.ID()) === widget }
        }

        withContext(uiContext) {
          assertThat(createdOnPureUi.get()).isTrue()
          assertThat(button.border).isSameAs(customBorder)
          val wrapper = statusBar.getWidgetComponent(widget.ID())
          assertThat(wrapper).isSameAs(button)
          val west = (statusBar.layout as BorderLayout).getLayoutComponent(BorderLayout.WEST) as JPanel
          assertThat(west.isVisible).isTrue()
          assertThat(west.insets.left).isGreaterThan(0)
          assertThat(west.insets.right).isGreaterThan(0)
          assertThat(SwingUtilities.isDescendingFrom(button, west)).isTrue()
          assertThat(statusBar.getFocusableWidgetComponents()).contains(wrapper)
          assertThat(disposedOnPureUi.get()).isFalse()
        }

        widgetScope.coroutineContext.job.cancelAndJoin()
        mountJob.join()

        withContext(uiContext) {
          assertThat(statusBar.getWidget(widget.ID())).isNull()
          val west = (statusBar.layout as BorderLayout).getLayoutComponent(BorderLayout.WEST) as JPanel
          assertThat(west.componentCount).isZero()
          assertThat(west.isVisible).isFalse()
          assertThat(west.insets).isEqualTo(Insets(0, 0, 0, 0))
          assertThat(west.preferredSize).isEqualTo(Dimension(0, 0))
          assertThat(SwingUtilities.isDescendingFrom(button, west)).isFalse()
          assertThat(statusBar.getFocusableWidgetComponents()).doesNotContain(button)
          assertThat(disposedOnPureUi.get()).isTrue()
        }
      }
      finally {
        widgetScope.coroutineContext.job.cancelAndJoin()
        statusBarScope.coroutineContext.job.cancelAndJoin()
      }
    }

  @Test
  fun `Position LEFT sorts widgets by LoadingOrder and updates order in place without detaching siblings`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
      val statusBarScope = childScope("StatusBarLeftOrderTest")
      val widgetsScope = childScope("WidgetsOrderScope")
      val buttons = LinkedHashMap<String, TrackingStatusButton>()

      fun makeWidget(id: String): CustomStatusBarWidget {
        val button = TrackingStatusButton(id)
        buttons[id] = button
        return object : CustomStatusBarWidget {
          override fun ID(): String = id
          override fun getComponent(): JComponent = button
        }
      }

      try {
        val statusBar = withContext(uiContext) {
          IdeStatusBarImpl(parentCs = statusBarScope, getProject = { null }, addToolWindowWidget = false)
        }

        statusBar.addWidget(widgetsScope, makeWidget("left.last"), Position.LEFT, LoadingOrder.LAST)
        statusBar.addWidget(widgetsScope, makeWidget("left.middle"), Position.LEFT, LoadingOrder.ANY)
        statusBar.addWidget(widgetsScope, makeWidget("left.first"), Position.LEFT, LoadingOrder.FIRST)
        statusBar.addWidget(widgetsScope, makeWidget("left.afterFirst"), Position.LEFT, LoadingOrder.readOrder("after left.first, before left.middle"))
        statusBar.addWidget(widgetsScope, makeWidget("left.beforeLast"), Position.LEFT, LoadingOrder.readOrder("after left.middle, before left.last"))

        awaitCondition {
          withContext(uiContext) { statusBar.allWidgets.orEmpty().size == 5 }
        }

        withContext(uiContext) {
          val west = (statusBar.layout as BorderLayout).getLayoutComponent(BorderLayout.WEST) as JPanel
          val expectedOrder = listOf(
            buttons.getValue("left.first"),
            buttons.getValue("left.afterFirst"),
            buttons.getValue("left.middle"),
            buttons.getValue("left.beforeLast"),
            buttons.getValue("left.last"),
          )
          assertThat(west.components.toList()).containsExactlyElementsOf(expectedOrder)
          assertThat(statusBar.getFocusableWidgetComponents()).containsSubsequence(expectedOrder)

          statusBar.setBounds(0, 0, 1000, 30)
          statusBar.doLayout()
          west.doLayout()
          for ((first, second) in expectedOrder.zipWithNext()) {
            assertThat(first.bounds.width).isGreaterThan(0)
            assertThat(second.bounds.x).isGreaterThanOrEqualTo(first.bounds.x + first.bounds.width)
          }

          buttons.values.forEach { it.removedCount.set(0) }
          statusBar.setWidgetOrders(
            mapOf(
              "left.beforeLast" to LoadingOrder.after("left.middle"),
              "left.last" to LoadingOrder.readOrder("first, before left.first"),
            )
          )

          val reordered = listOf(
            buttons.getValue("left.last"),
            buttons.getValue("left.first"),
            buttons.getValue("left.afterFirst"),
            buttons.getValue("left.middle"),
            buttons.getValue("left.beforeLast"),
          )
          assertThat(west.components.toList()).containsExactlyElementsOf(reordered)
          assertThat(buttons.values.sumOf { it.removedCount.get() }).isZero()

          statusBar.doLayout()
          west.doLayout()
          for ((first, second) in reordered.zipWithNext()) {
            assertThat(first.bounds.width).isGreaterThan(0)
            assertThat(second.bounds.x).isGreaterThanOrEqualTo(first.bounds.x + first.bounds.width)
          }
        }
      }
      finally {
        widgetsScope.coroutineContext.job.cancelAndJoin()
        statusBarScope.coroutineContext.job.cancelAndJoin()
      }
    }

  @Test
  fun `ChildStatusBarWidget and scoped component factory clone into existing and future child status bars and dispose on UI`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
      val parentBarScope = childScope("ParentStatusBar")
      val existingChildScope = childScope("ExistingChildStatusBar")
      val futureChildScope = childScope("FutureChildStatusBar")
      val leftScope = childScope("LeftChildAwareScope")
      val rightScope = childScope("RightScopedFactoryScope")

      val dummyFrame = createDummyIdeFrame()

      val childCounter = AtomicInteger()
      val createdLeftBars = CopyOnWriteArrayList<String>()
      val disposedLeftBarsOnUi = CopyOnWriteArrayList<String>()
      val factoryCreatedCount = AtomicInteger()
      val factoryBackgroundRunningCount = AtomicInteger()
      val factoryCancelledOnUiCount = AtomicInteger()
      val factoryDisposableDisposedOnUiCount = AtomicInteger()

      class CloneableLeftWidget(private val tag: String) : CustomStatusBarWidget, ChildStatusBarWidget {
        private val label = JLabel("Left-$tag")

        init {
          createdLeftBars.add(tag)
        }

        override fun ID(): String = "CloneableLeft"

        override fun getComponent(): JComponent = label

        override fun createForChild(childStatusBar: IdeStatusBarImpl): StatusBarWidget {
          return CloneableLeftWidget("child-${childCounter.incrementAndGet()}")
        }

        override fun dispose() {
          if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
            disposedLeftBarsOnUi.add(tag)
          }
        }
      }

      try {
        val (parentBar, existingChild) = withContext(uiContext) {
          val parent = IdeStatusBarImpl(parentCs = parentBarScope, getProject = { null }, addToolWindowWidget = false)
          val child = parent.createChild(existingChildScope, dummyFrame, MutableStateFlow(null)) as IdeStatusBarImpl
          parent to child
        }

        val leftJob = parentBar.addWidget(
          coroutineScope = leftScope,
          widget = CloneableLeftWidget("parent"),
          position = Position.LEFT,
          order = LoadingOrder.FIRST,
        )
        val rightJob = parentBar.addWidget(
          coroutineScope = rightScope,
          id = "ScopedRight",
          position = Position.RIGHT,
          order = LoadingOrder.LAST,
        ) { barWidgetScope, barWidgetDisposable ->
          val index = factoryCreatedCount.incrementAndGet()
          Disposer.register(barWidgetDisposable, Disposable {
            if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
              factoryDisposableDisposedOnUiCount.incrementAndGet()
            }
          })
          barWidgetScope.launch(Dispatchers.Default) {
            factoryBackgroundRunningCount.incrementAndGet()
            awaitCancellation()
          }
          barWidgetScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
              awaitCancellation()
            }
            finally {
              if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
                factoryCancelledOnUiCount.incrementAndGet()
              }
            }
          }
          JButton("Right #$index")
        }

        awaitCondition {
          withContext(uiContext) {
            parentBar.getWidget("CloneableLeft") != null &&
            existingChild.getWidget("CloneableLeft") != null &&
            parentBar.getWidget("ScopedRight") != null &&
            existingChild.getWidget("ScopedRight") != null
          } && factoryBackgroundRunningCount.get() == 2
        }

        val futureChild = withContext(uiContext) {
          parentBar.createChild(futureChildScope, dummyFrame, MutableStateFlow(null)) as IdeStatusBarImpl
        }
        awaitCondition { factoryBackgroundRunningCount.get() == 3 }

        withContext(uiContext) {
          assertThat(futureChild.getWidget("CloneableLeft")).isNotNull()
          assertThat(futureChild.getWidget("ScopedRight")).isNotNull()
          assertThat(parentBar.getWidgetComponent("ScopedRight")).isNotSameAs(existingChild.getWidgetComponent("ScopedRight"))
          assertThat(parentBar.getWidgetComponent("ScopedRight")).isNotSameAs(futureChild.getWidgetComponent("ScopedRight"))
          assertThat(factoryCreatedCount.get()).isEqualTo(3)
          assertThat(createdLeftBars).containsExactly("parent", "child-1", "child-2")
        }

        // Closing one child status bar off the EDT detaches and disposes that child's widgets on pure UI while parent & futureChild stay alive.
        existingChildScope.coroutineContext.job.cancelAndJoin()

        withContext(uiContext) {
          assertThat(existingChild.getWidget("CloneableLeft")).isNull()
          assertThat(existingChild.getWidget("ScopedRight")).isNull()
          assertThat(parentBar.getWidget("CloneableLeft")).isNotNull()
          assertThat(futureChild.getWidget("CloneableLeft")).isNotNull()
          assertThat(parentBar.getWidget("ScopedRight")).isNotNull()
          assertThat(futureChild.getWidget("ScopedRight")).isNotNull()
        }
        assertThat(disposedLeftBarsOnUi).containsExactly("child-1")
        assertThat(factoryCancelledOnUiCount.get()).isEqualTo(1)
        assertThat(factoryDisposableDisposedOnUiCount.get()).isEqualTo(1)

        // Cancelling the widget scopes off the EDT removes and disposes both parent and remaining child clones on pure UI.
        leftScope.coroutineContext.job.cancelAndJoin()
        rightScope.coroutineContext.job.cancelAndJoin()
        leftJob.join()
        rightJob.join()

        withContext(uiContext) {
          assertThat(parentBar.getWidget("CloneableLeft")).isNull()
          assertThat(futureChild.getWidget("CloneableLeft")).isNull()
          assertThat(parentBar.getWidget("ScopedRight")).isNull()
          assertThat(futureChild.getWidget("ScopedRight")).isNull()
        }
        assertThat(disposedLeftBarsOnUi).containsExactlyInAnyOrder("parent", "child-1", "child-2")
        assertThat(factoryCancelledOnUiCount.get()).isEqualTo(3)
        assertThat(factoryDisposableDisposedOnUiCount.get()).isEqualTo(3)
      }
      finally {
        leftScope.coroutineContext.job.cancelAndJoin()
        rightScope.coroutineContext.job.cancelAndJoin()
        existingChildScope.coroutineContext.job.cancelAndJoin()
        futureChildScope.coroutineContext.job.cancelAndJoin()
        parentBarScope.coroutineContext.job.cancelAndJoin()
      }
    }

  @Test
  fun `cancelling parent status bar off EDT tears down active widgets on UI, and null or throwing factory leaves leftPanel hidden`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
      val parentBarScope = childScope("ParentStatusBarOffEdtCancel")
      val childBarScope = childScope("ChildStatusBarIndependent")
      val activeWidgetScope = childScope("StillActiveWidgetScope")
      val dummyFrame = createDummyIdeFrame()

      val disposedWidgetsOnUi = CopyOnWriteArrayList<String>()
      val factoryDisposablesOnUi = AtomicInteger()
      val backgroundStarted = AtomicInteger()

      class TrackedWidget(private val tag: String) : CustomStatusBarWidget, ChildStatusBarWidget {
        private val button = JButton(tag)
        override fun ID(): String = "TrackedParentCancel"
        override fun getComponent(): JComponent = button
        override fun createForChild(childStatusBar: IdeStatusBarImpl): StatusBarWidget = TrackedWidget("$tag-child")
        override fun dispose() {
          if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
            disposedWidgetsOnUi.add(tag)
          }
        }
      }

      try {
        val (parentBar, childBar) = withContext(uiContext) {
          val parent = IdeStatusBarImpl(parentCs = parentBarScope, getProject = { null }, addToolWindowWidget = false)
          val child = parent.createChild(childBarScope, dummyFrame, MutableStateFlow(null)) as IdeStatusBarImpl
          parent to child
        }

        val widgetJob = parentBar.addWidget(activeWidgetScope, TrackedWidget("root"), Position.LEFT)
        val factoryJob = parentBar.addWidget(activeWidgetScope, "TrackedFactory", Position.LEFT) { barScope, barDisposable ->
          Disposer.register(barDisposable, Disposable {
            if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
              factoryDisposablesOnUi.incrementAndGet()
            }
          })
          barScope.launch(Dispatchers.Default) {
            backgroundStarted.incrementAndGet()
            awaitCancellation()
          }
          JButton("Factory")
        }

        awaitCondition {
          withContext(uiContext) {
            parentBar.getWidget("TrackedParentCancel") != null &&
            childBar.getWidget("TrackedParentCancel") != null &&
            parentBar.getWidget("TrackedFactory") != null &&
            childBar.getWidget("TrackedFactory") != null
          } && backgroundStarted.get() == 2
        }

        // Cancel parentBarScope on Dispatchers.Default while activeWidgetScope and childBarScope remain active.
        parentBarScope.coroutineContext.job.cancelAndJoin()
        widgetJob.join()
        factoryJob.join()

        assertThat(activeWidgetScope.isActive).isTrue()
        assertThat(disposedWidgetsOnUi).containsExactlyInAnyOrder("root", "root-child")
        assertThat(factoryDisposablesOnUi.get()).isEqualTo(2)
        withContext(uiContext) {
          assertThat(parentBar.getWidget("TrackedParentCancel")).isNull()
          assertThat(childBar.getWidget("TrackedParentCancel")).isNull()
          assertThat(parentBar.getWidget("TrackedFactory")).isNull()
          assertThat(childBar.getWidget("TrackedFactory")).isNull()
        }

        // Verify null and throwing createComponent results clean up on UI and leave leftPanel hidden.
        val secondBarScope = childScope("SecondStatusBarNullAndThrow")
        val secondChildScope = childScope("SecondChildNullAndThrow")
        try {
          val (bar, child) = withContext(uiContext) {
            val p = IdeStatusBarImpl(parentCs = secondBarScope, getProject = { null }, addToolWindowWidget = false)
            val c = p.createChild(secondChildScope, dummyFrame, MutableStateFlow(null)) as IdeStatusBarImpl
            p to c
          }

          val nullDisposedOnUi = AtomicInteger()
          val nullScopesInactive = AtomicInteger()
          bar.addWidget(activeWidgetScope, "NullLeftWidget", Position.LEFT) { barScope, barDisposable ->
            Disposer.register(barDisposable, Disposable {
              if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
                nullDisposedOnUi.incrementAndGet()
              }
              if (!barScope.isActive) {
                nullScopesInactive.incrementAndGet()
              }
            })
            null
          }
          awaitCondition { nullDisposedOnUi.get() == 2 }
          assertThat(nullScopesInactive.get()).isEqualTo(2)

          val throwDisposedOnUi = AtomicInteger()
          val throwScopesInactive = AtomicInteger()
          val loggedErrors = CopyOnWriteArrayList<Throwable>()
          val errorToken = LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
            override fun processError(
              category: String,
              message: String,
              details: Array<String>,
              t: Throwable?,
            ): Set<Action> {
              if (t != null) {
                loggedErrors.add(t)
              }
              return EnumSet.noneOf(Action::class.java)
            }
          })
          try {
            bar.addWidget(activeWidgetScope, "ThrowingLeftWidget", Position.LEFT) { barScope, barDisposable ->
              Disposer.register(barDisposable, Disposable {
                if (EDT.isCurrentThreadEdt() && !ApplicationManager.getApplication().isWriteIntentLockAcquired) {
                  throwDisposedOnUi.incrementAndGet()
                }
                if (!barScope.isActive) {
                  throwScopesInactive.incrementAndGet()
                }
              })
              throw IllegalStateException("expected factory failure")
            }
            awaitCondition { throwDisposedOnUi.get() == 2 }
          }
          finally {
            errorToken.finish()
          }

          assertThat(throwScopesInactive.get()).isEqualTo(2)
          assertThat(loggedErrors).hasSize(2)
          withContext(uiContext) {
            assertThat(bar.getWidget("NullLeftWidget")).isNull()
            assertThat(child.getWidget("NullLeftWidget")).isNull()
            assertThat(bar.getWidget("ThrowingLeftWidget")).isNull()
            assertThat(child.getWidget("ThrowingLeftWidget")).isNull()
            assertThat((bar.layout as BorderLayout).getLayoutComponent(BorderLayout.WEST)).isNull()
            assertThat((child.layout as BorderLayout).getLayoutComponent(BorderLayout.WEST)).isNull()
            assertThat(bar.getFocusableWidgetComponents()).isEmpty()
            assertThat(child.getFocusableWidgetComponents()).isEmpty()
          }
        }
        finally {
          secondChildScope.coroutineContext.job.cancelAndJoin()
          secondBarScope.coroutineContext.job.cancelAndJoin()
        }
      }
      finally {
        activeWidgetScope.coroutineContext.job.cancelAndJoin()
        childBarScope.coroutineContext.job.cancelAndJoin()
        parentBarScope.coroutineContext.job.cancelAndJoin()
      }
    }
}

private fun createDummyIdeFrame(): IdeFrame {
  return Proxy.newProxyInstance(
    IdeFrame::class.java.classLoader,
    arrayOf(IdeFrame::class.java),
  ) { _, method, _ ->
    when (method.name) {
      "toString" -> "DummyIdeFrame"
      "hashCode" -> 0
      "equals" -> false
      else -> null
    }
  } as IdeFrame
}

private class TrackingStatusButton(text: String) : JButton(text) {
  val removedCount = AtomicInteger()

  override fun getPreferredSize(): Dimension = Dimension(80, 22)

  override fun removeNotify() {
    removedCount.incrementAndGet()
    super.removeNotify()
  }
}

private suspend fun awaitCondition(predicate: suspend () -> Boolean) {
  while (!predicate()) {
    kotlinx.coroutines.yield()
  }
}
