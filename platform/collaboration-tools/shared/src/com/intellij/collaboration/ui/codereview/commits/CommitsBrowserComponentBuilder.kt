// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.collaboration.ui.codereview.commits

import com.intellij.collaboration.ui.SingleValueModel
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ListSpeedSearch
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.ScrollableContentBorder
import com.intellij.ui.ScrollingUtil
import com.intellij.ui.Side
import com.intellij.ui.components.JBList
import com.intellij.util.ui.ListUiUtil
import com.intellij.util.ui.UIUtil
import com.intellij.vcs.log.VcsCommitMetadata
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants

class CommitsBrowserComponentBuilder(private val commitsModel: SingleValueModel<List<VcsCommitMetadata>>) {
  private var commitRenderer: ListCellRenderer<VcsCommitMetadata> = CommitsListCellRenderer()
  private var emptyListText: String? = null
  private var popupActions: Pair<ActionGroup, String/* place */>? = null

  fun setCustomCommitRenderer(customRenderer: ListCellRenderer<VcsCommitMetadata>): CommitsBrowserComponentBuilder {
    commitRenderer = customRenderer
    return this
  }

  fun setEmptyCommitListText(@NlsContexts.StatusText emptyText: String): CommitsBrowserComponentBuilder {
    this.emptyListText = emptyText
    return this
  }

  fun installPopupActions(actionGroup: ActionGroup, place: String): CommitsBrowserComponentBuilder {
    popupActions = actionGroup to place
    return this
  }

  fun create(): JComponent {
    val commitsListModel = CollectionListModel(commitsModel.value)

    val commitsList = JBList(commitsListModel).apply {
      emptyListText?.let { emptyText.text = it }
      selectionMode = ListSelectionModel.SINGLE_SELECTION
      val renderer = commitRenderer
      cellRenderer = renderer
      if (renderer is JComponent)
        UIUtil.putClientProperty(this, UIUtil.NOT_IN_HIERARCHY_COMPONENTS, listOf(renderer))
    }.also { list ->
      ScrollingUtil.installActions(list)
      ListUiUtil.Selection.installSelectionOnFocus(list)
      ListUiUtil.Selection.installSelectionOnRightClick(list)

      ListSpeedSearch.installOn(list) { commit -> commit.subject }

      popupActions?.let { pair ->
        PopupHandler.installSelectionListPopup(list, pair.first, pair.second)
      }
    }

    commitsModel.addAndInvokeListener {
      val currentList = commitsListModel.toList()
      val newList = commitsModel.value
      if (currentList != newList) {
        val selectedCommit = commitsList.selectedValue
        commitsListModel.replaceAll(newList)
        commitsList.setSelectedValue(selectedCommit, true)
      }
    }

    val commitsScrollPane = ScrollPaneFactory.createScrollPane(commitsList, true).apply {
      isOpaque = false
      viewport.isOpaque = false
      horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
    ScrollableContentBorder.setup(commitsScrollPane, Side.TOP)
    UIUtil.putClientProperty(commitsScrollPane, COMMITS_LIST_KEY, commitsList)

    commitsList.addListSelectionListener { e ->
      if (e.valueIsAdjusting) return@addListSelectionListener

      val index = commitsList.selectedIndex
      if (index != -1) ScrollingUtil.ensureRangeIsVisible(commitsList, index, index)
    }

    return commitsScrollPane
  }

  companion object {
    val COMMITS_LIST_KEY: Key<JList<VcsCommitMetadata>> = Key.create("COMMITS_LIST")
  }
}