package com.intellij.python.sdk.frontend.evolution

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.python.sdk.common.evolution.PyEvoWidgetCollector
import com.intellij.python.sdk.frontend.PySdkFrontendBundle
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeMessageLeafElement
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeSection
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeStaticNodeElement
import com.intellij.python.sdk.frontend.evolution.components.State
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.Nls
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds

/** How long an open waits for the popup data before it shows a "Loading…" popup. */
private val POPUP_LOADING_DELAY = 200.milliseconds

/** Where an open puts its popups. An open ends when its place [isShowing] no more. */
internal class PopupPlace(val isShowing: () -> Boolean, val show: (ListPopup) -> Unit)

/** What an open shows after the load of its data. */
internal sealed interface LoadedPopup {
  class Tree(val factory: EvoPySdkSwitchPopupFactory) : LoadedPopup

  /** One line of text, when there is nothing to choose from. */
  class Message(val text: @Nls String) : LoadedPopup
}

/**
 * One open of the interpreter popup at [place], on the EDT. The submenus load in this open, so a "Show more…" reopen keeps
 * them, and a user close cancels them.
 *
 * [load] gets the action of the "Show more…" row. A "Loading…" popup shows while it runs longer than [POPUP_LOADING_DELAY].
 */
internal suspend fun openInterpreterPopup(
  context: DataContext,
  place: PopupPlace,
  load: suspend (expandTools: () -> Unit) -> LoadedPopup,
): Unit = coroutineScope {
  val opening = coroutineContext.job
  var loading: ListPopup? = null
  val timer = launch {
    delay(POPUP_LOADING_DELAY)
    if (!place.isShowing()) return@launch
    loading = messagePopup(context, PySdkFrontendBundle.message("evo.sdk.status.bar.popup.node.loading"), State.LOADING, this) {
      if (loading != null) opening.cancel()
    }.also { place.show(it) }
  }
  var expand = false
  val loaded = try {
    load { expand = true }
  }
  finally {
    timer.cancel()
    loading?.let {
      loading = null
      it.cancel()
    }
  }
  when (loaded) {
    is LoadedPopup.Message -> {
      place.showUntilClosed(messagePopup(context, loaded.text, State.DONE, this) { opening.cancel() }, CompletableDeferred())
    }
    is LoadedPopup.Tree -> {
      val factory = loaded.factory
      val tree = factory.buildTree()
      PyEvoWidgetCollector.popupOpened(factory.project, hasInterpreter = factory.currentInterpreter != null, toolCount = factory.nodes.orEmpty().size)
      while (true) {
        val reopen = CompletableDeferred<Unit>()
        place.showUntilClosed(factory.createPopup(tree, context, this) { if (expand) reopen.complete(Unit) else opening.cancel() }, reopen)
        expand = false
        tree.isFolded = false
      }
    }
  }
}

/** Shows [popup] until [closed] completes. A cancel of the open closes the popup. */
private suspend fun PopupPlace.showUntilClosed(popup: ListPopup, closed: CompletableDeferred<Unit>) {
  try {
    if (!isShowing()) throw CancellationException()
    show(popup)
    closed.await()
  }
  finally {
    popup.cancel()
  }
}

private fun messagePopup(context: DataContext, message: @Nls String, state: State, loadScope: CoroutineScope, onClose: () -> Unit): ListPopup {
  val row = EvoTreeMessageLeafElement(message, state)
  val node = EvoTreeStaticNodeElement("", AllIcons.Language.Python, listOf(EvoTreeSection(elements = listOf(row))))
  return EvoSdkManagerTreePopup(null, node, context, onClose, loadScope)
}
