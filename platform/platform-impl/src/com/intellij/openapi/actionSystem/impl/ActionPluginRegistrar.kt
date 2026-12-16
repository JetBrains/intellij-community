// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet",
               "ReplacePutWithAssignment",
               "ReplaceJavaStaticMethodWithKotlinAnalog",
               "OVERRIDE_DEPRECATION",
               "RemoveRedundantQualifierName")

package com.intellij.openapi.actionSystem.impl

import com.intellij.DynamicBundle
import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.AbbreviationManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionStub
import com.intellij.openapi.actionSystem.ActionStubBase
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Anchor
import com.intellij.openapi.actionSystem.Constraints
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.DefaultCompactActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.project.ProjectType
import com.intellij.platform.pluginSystem.parser.impl.elements.ActionElement
import com.intellij.platform.pluginSystem.parser.impl.elements.ActionElement.ActionDescriptorAction
import com.intellij.platform.pluginSystem.parser.impl.elements.ActionElement.ActionElementGroup
import com.intellij.platform.pluginSystem.parser.impl.elements.ActionElement.ActionElementName
import com.intellij.util.xml.dom.XmlElement
import java.util.Collections
import java.util.IdentityHashMap
import java.util.ResourceBundle
import java.util.concurrent.CancellationException

internal class ActionPluginRegistrar {
  private val state = ActionPluginRegistrarState()

  fun registerActions(
    descriptors: Sequence<IdeaPluginDescriptorImpl>,
    keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
    actionRegistrar: ActionRegistrar,
    prelude: CoreActionsPrelude? = null,
  ) {
    registerActionsImpl(state = state,
                        descriptors = descriptors,
                        keymapToOperations = keymapToOperations,
                        actionRegistrar = actionRegistrar,
                        prelude = prelude)
  }

  fun unloadActions(
    module: IdeaPluginDescriptorImpl,
    actionRegistrar: PostInitActionRegistrar,
    unregisterAction: (String) -> Unit,
    replaceAction: (String, AnAction) -> Unit,
    removedKeymapOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
  ) {
    unloadActionsImpl(state = state,
                      module = module,
                      actionRegistrar = actionRegistrar,
                      unregisterAction = unregisterAction,
                      replaceAction = replaceAction,
                      removedKeymapOperations = removedKeymapOperations)
  }
}

private class ActionPluginRegistrarState {
  private val notRegisteredInternalActionIds = HashSet<String>()
  // ids removed via <unregister>; unlike prohibited ids they stay open for later re-registration
  private val unregisteredActionIds = HashSet<String>()
  private var anonymousGroupIdCounter = 0
  // a `<group>` without an id gets a generated id at load; the unload path looks it up by the element
  private val anonymousGroupIds = IdentityHashMap<XmlElement, String>()
  // an overrides="true" element whose replacement took effect; only the unload of such an element gives the id back to the base action
  private val appliedOverrides: MutableSet<XmlElement> = Collections.newSetFromMap(IdentityHashMap())

  fun rememberNotRegisteredInternalActionId(id: String) {
    notRegisteredInternalActionIds.add(id)
  }

  fun wasInternalActionSkipped(id: String): Boolean = notRegisteredInternalActionIds.contains(id)

  fun rememberUnregisteredActionId(id: String) {
    unregisteredActionIds.add(id)
  }

  fun wasActionUnregistered(id: String): Boolean = unregisteredActionIds.contains(id)

  fun registerAnonymousGroupId(element: XmlElement): String {
    val id = "<anonymous-group-${anonymousGroupIdCounter++}>"
    anonymousGroupIds.put(element, id)
    return id
  }

  fun removeAnonymousGroupId(element: XmlElement): String? = anonymousGroupIds.remove(element)

  fun rememberAppliedOverride(element: XmlElement) {
    appliedOverrides.add(element)
  }

  fun removeAppliedOverride(element: XmlElement): Boolean = appliedOverrides.remove(element)
}

private fun registerActionsImpl(
  state: ActionPluginRegistrarState,
  descriptors: Sequence<IdeaPluginDescriptorImpl>,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
  actionRegistrar: ActionRegistrar,
  prelude: CoreActionsPrelude?,
) {
  val deferred = DeferredActionRegistrations()
  if (prelude != null) {
    registerPluginActions(state = state,
                          module = prelude.coreModule,
                          elements = prelude.elements,
                          keymapToOperations = keymapToOperations,
                          actionRegistrar = actionRegistrar,
                          deferred = deferred)
  }
  for (module in descriptors) {
    registerPluginActions(state = state,
                          module = module,
                          elements = module.actions,
                          keymapToOperations = keymapToOperations,
                          actionRegistrar = actionRegistrar,
                          deferred = deferred)
  }
  deferred.resolveAll(state = state, actionRegistrar = actionRegistrar)
}

@Suppress("DEPRECATION")
private fun registerPluginActions(
  state: ActionPluginRegistrarState,
  module: IdeaPluginDescriptorImpl,
  elements: List<ActionElement>,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
  actionRegistrar: ActionRegistrar,
  deferred: DeferredActionRegistrations?,
) {
  if (elements.isEmpty()) {
    return
  }

  val startTime = System.nanoTime()
  for (descriptor in elements) {
    val bundleName = descriptor.resourceBundle
                     ?: if (PluginManagerCore.CORE_ID == module.pluginId) "messages.ActionsBundle" else module.resourceBundleBaseName
    val element = descriptor.element

    val bundleSupplier = ActionBundleSupplier(bundleName = bundleName, classLoader = module.classLoader)

    when (descriptor) {
      is ActionDescriptorAction -> {
        val replay = {
          processActionElement(state = state,
                               className = descriptor.className,
                               isInternal = descriptor.isInternal,
                               element = element,
                               actionRegistrar = actionRegistrar,
                               module = module,
                               bundleSupplier = bundleSupplier,
                               keymapToOperations = keymapToOperations,
                               classLoader = module.classLoader,
                               deferred = deferred)
        }
        if (!stageOverrideOnMissingBase(deferred = deferred,
                                        element = element,
                                        actionId = obtainActionId(element = element, className = descriptor.className),
                                        isInternal = descriptor.isInternal,
                                        actionRegistrar = actionRegistrar,
                                        replay = replay)) {
          replay()
        }
      }
      is ActionElementGroup -> {
        val replay = {
          processGroupElement(state = state,
                              className = descriptor.className,
                              id = descriptor.id,
                              element = element,
                              actionRegistrar = actionRegistrar,
                              module = module,
                              bundleSupplier = bundleSupplier,
                              keymapToOperations = keymapToOperations,
                              classLoader = module.classLoader,
                              deferred = deferred)
        }
        if (!stageOverrideOnMissingBase(deferred = deferred,
                                        element = element,
                                        actionId = descriptor.id,
                                        isInternal = element.attributes.get(INTERNAL_ATTR_NAME).toBoolean(),
                                        actionRegistrar = actionRegistrar,
                                        replay = replay)) {
          replay()
        }
      }
      else -> {
        when (descriptor.name) {
          ActionElementName.separator -> processSeparatorNode(parentGroup = null,
                                                              element = element,
                                                              module = module,
                                                              bundleSupplier = bundleSupplier,
                                                              actionRegistrar = actionRegistrar,
                                                              deferred = deferred)
          ActionElementName.reference -> processReferenceNode(state = state,
                                                              element = element,
                                                              module = module,
                                                              bundleSupplier = bundleSupplier,
                                                              actionRegistrar = actionRegistrar,
                                                              deferred = deferred)
          ActionElementName.unregister -> processUnregisterNode(element = element, module = module, state = state, actionRegistrar = actionRegistrar)
          ActionElementName.prohibit -> processProhibitNode(element = element, module = module, actionRegistrar = actionRegistrar)
          else -> actionManagerImplLog.error("${descriptor.name} is unknown")
        }
      }
    }
    deferred?.flushOverrides(actionRegistrar = actionRegistrar)
  }
  StartUpMeasurer.addPluginCost(module.pluginId.idString, "Actions", System.nanoTime() - startTime)
}

/**
 * Loads the resource bundle of an action element each time it is invoked.
 * [hasBundle] tells whether the element declares a bundle without loading it.
 */
private class ActionBundleSupplier(private val bundleName: String?, private val classLoader: ClassLoader) : () -> ResourceBundle? {
  val hasBundle: Boolean
    get() = bundleName != null

  override fun invoke(): ResourceBundle? = bundleName?.let { DynamicBundle.getResourceBundle(classLoader, it) }
}

// an overrides="true" def whose base id is not yet registered stages and replays when the base registers;
// order-legal overrides, internal-skipped and prohibited ids keep the eager path unchanged
private fun stageOverrideOnMissingBase(
  deferred: DeferredActionRegistrations?,
  element: XmlElement,
  actionId: String?,
  isInternal: Boolean,
  actionRegistrar: ActionRegistrar,
  replay: () -> AnAction?,
): Boolean {
  if (deferred == null || actionId == null) {
    return false
  }
  if (!element.attributes.get(OVERRIDES_ATTR_NAME).toBoolean()) {
    return false
  }
  if (isInternal && !ApplicationManager.getApplication().isInternal) {
    return false
  }
  if (actionRegistrar.state.isActionProhibited(actionId)) {
    return false
  }
  if (actionRegistrar.getAction(actionId) != null) {
    return false
  }
  deferred.deferOverride(actionId = actionId, replay = replay)
  return true
}

// an in-group overrides="true" child is both a replacement and a group placement: the staged override replays at base
// registration while the returned id-carrying placeholder takes the child's slot until the pass resolves it to the final
// instance; a never-registered base keeps the override error from the replayed element and the placeholder retracts silently;
// a failed replay retracts the placeholder too, so it never resolves to the unchanged base action (eager-path parity);
// a null result means the child was not staged and must be processed eagerly
private fun stageInGroupOverrideOnMissingBase(
  deferred: DeferredActionRegistrations?,
  group: ActionGroup,
  groupId: String,
  element: XmlElement,
  actionId: String?,
  isInternal: Boolean,
  module: IdeaPluginDescriptorImpl,
  actionRegistrar: ActionRegistrar,
  replay: () -> AnAction?,
): AnAction? {
  if (deferred == null || actionId == null || group !is DefaultActionGroup) {
    return null
  }

  val stub = ActionReferenceStub(id = actionId, plugin = module)
  val replayOrRetractStub = {
    val overriding = replay()
    if (overriding == null) {
      findGroupContainingStub(group = group, groupId = groupId, stub = stub, actionRegistrar = actionRegistrar)
        ?.let { retractReferenceStub(group = it, stub = stub, state = actionRegistrar.state) }
    }
    overriding
  }
  if (!stageOverrideOnMissingBase(deferred = deferred,
                                  element = element,
                                  actionId = actionId,
                                  isInternal = isInternal,
                                  actionRegistrar = actionRegistrar,
                                  replay = replayOrRetractStub)) {
    return null
  }

  deferred.deferGroupReference(group = group, groupId = groupId, stub = stub, module = module, reportUnresolved = false)
  return stub
}

/**
 * @return instance of ActionGroup or ActionStub. The method never returns real subclasses of `AnAction`.
 */
private fun processActionElement(
  state: ActionPluginRegistrarState,
  className: String,
  isInternal: Boolean,
  element: XmlElement,
  actionRegistrar: ActionRegistrar,
  module: IdeaPluginDescriptorImpl,
  bundleSupplier: ActionBundleSupplier,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
  classLoader: ClassLoader,
  deferred: DeferredActionRegistrations?,
): AnAction? {
  // read ID and register a loaded action
  val id = obtainActionId(element = element, className = className)
  if (actionRegistrar.state.isActionProhibited(id)) {
    return null
  }

  if (isInternal && !ApplicationManager.getApplication().isInternal) {
    state.rememberNotRegisteredInternalActionId(id)
    return null
  }

  val iconPath = element.attributes.get(ICON_ATTR_NAME)
  val projectType = element.attributes.get(PROJECT_TYPE)
  val textValue = element.attributes.get(TEXT_ATTR_NAME)

  @Suppress("HardCodedStringLiteral")
  val descriptionValue = element.attributes.get(DESCRIPTION)
  val stub = ActionStub(className, id, module, iconPath, ProjectType.create(projectType)) {
    val presentation = Presentation.newTemplatePresentation()
    presentation.setText {
      computeActionText(bundle = bundleSupplier(),
                        id = id,
                        elementType = ACTION_ELEMENT_NAME,
                        textValue = textValue,
                        classLoader = classLoader)
    }
    if (!bundleSupplier.hasBundle) {
      presentation.description = descriptionValue
    }
    else {
      presentation.setDescription {
        computeDescription(bundle = bundleSupplier(),
                           id = id,
                           elementType = ACTION_ELEMENT_NAME,
                           descriptionValue = descriptionValue,
                           classLoader = classLoader)
      }
    }
    presentation
  }

  // Stage links and key bindings until the action is registered successfully.
  val pendingEffects = PendingActionRegistrationEffects()
  for (child in element.children) {
    when (child.name) {
      ADD_TO_GROUP_ELEMENT_NAME -> pendingEffects.addToGroup(child)
      "keyboard-shortcut" -> processKeyboardShortcutNode(element = child,
                                                         actionId = id,
                                                         module = module,
                                                         keymapToOperations = pendingEffects.keymapToOperations)
      "keyboard-gesture-shortcut" -> processKeyboardGestureShortcutNode(element = child,
                                                                        actionId = id,
                                                                        module = module,
                                                                        keymapToOperations = pendingEffects.keymapToOperations)
      "mouse-shortcut" -> processMouseShortcutNode(element = child,
                                                   actionId = id,
                                                   module = module,
                                                   keymapToOperations = pendingEffects.keymapToOperations)
      "abbreviation" -> pendingEffects.addAbbreviation(child)
      OVERRIDE_TEXT_ELEMENT_NAME -> processOverrideTextNode(action = stub,
                                                            id = stub.id,
                                                            element = child,
                                                            module = module,
                                                            bundleSupplier = bundleSupplier)
      SYNONYM_ELEMENT_NAME -> processSynonymNode(action = stub,
                                                 element = child,
                                                 module = module,
                                                 bundleSupplier = bundleSupplier,
                                                 hasBundle = bundleSupplier.hasBundle)
      else -> {
        reportActionManagerError(module, "unexpected name of element \"${child.name}\"")
        return null
      }
    }
  }

  pendingEffects.shortcutOfActionId = element.attributes.get(USE_SHORTCUT_OF_ATTR_NAME)
  if (!registerOrReplaceElementAction(state = state, element = element, id = id, action = stub, module = module,
                                      actionRegistrar = actionRegistrar)) {
    return null
  }

  pendingEffects.publishKeymapOperations(keymapToOperations)
  pendingEffects.shortcutOfActionId?.let {
    actionRegistrar.bindShortcuts(sourceActionId = it, targetActionId = id)
  }
  pendingEffects.publishAbbreviations(id)
  pendingEffects.publishAddToGroupNodes(action = stub, module = module, actionRegistrar = actionRegistrar, deferred = deferred)
  return stub
}

/**
 * Registers [action] of [element] under [id], or replaces the base action for `overrides="true"`.
 * The state remembers an override that took effect, so that its unload gives [id] back to the base action.
 */
private fun registerOrReplaceElementAction(
  state: ActionPluginRegistrarState,
  element: XmlElement,
  id: String,
  action: AnAction,
  module: IdeaPluginDescriptorImpl,
  actionRegistrar: ActionRegistrar,
): Boolean {
  if (!registerOrReplaceActionInner(element = element, id = id, action = action, plugin = module, actionRegistrar = actionRegistrar)) {
    return false
  }
  if (element.attributes.get(OVERRIDES_ATTR_NAME).toBoolean()) {
    state.rememberAppliedOverride(element)
  }
  return true
}

private class PendingActionRegistrationEffects {
  val keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>> = HashMap()
  var shortcutOfActionId: String? = null
  private val addToGroupNodes = ArrayList<XmlElement>()
  private val abbreviationNodes = ArrayList<XmlElement>()

  fun addToGroup(element: XmlElement) {
    addToGroupNodes.add(element)
  }

  fun addAbbreviation(element: XmlElement) {
    abbreviationNodes.add(element)
  }

  fun publishKeymapOperations(target: MutableMap<String, MutableList<KeymapShortcutOperation>>) {
    for ((keymap, operations) in keymapToOperations) {
      target.computeIfAbsent(keymap) { ArrayList() }.addAll(operations)
    }
  }

  fun publishAbbreviations(id: String) {
    for (element in abbreviationNodes) {
      processAbbreviationNode(e = element, id = id)
    }
  }

  fun publishAddToGroupNodes(
    action: AnAction,
    module: IdeaPluginDescriptor,
    actionRegistrar: ActionRegistrar,
    deferred: DeferredActionRegistrations?,
  ) {
    for (element in addToGroupNodes) {
      processAddToGroupNode(action = action,
                            element = element,
                            module = module,
                            secondary = isSecondary(element),
                            actionRegistrar = actionRegistrar,
                            deferred = deferred)
    }
  }
}

private fun processGroupElement(
  state: ActionPluginRegistrarState,
  className: String?,
  id: String?,
  element: XmlElement,
  module: IdeaPluginDescriptorImpl,
  bundleSupplier: ActionBundleSupplier,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
  actionRegistrar: ActionRegistrar,
  classLoader: ClassLoader,
  deferred: DeferredActionRegistrations?,
): AnAction? {
  try {
    if (id != null && actionRegistrar.state.isActionProhibited(id)) {
      return null
    }

    // icon
    val iconPath = element.attributes.get(ICON_ATTR_NAME)

    val group: ActionGroup
    var customClass = false
    if (className == null || className == DEFAULT_ACTION_GROUP_CLASS_NAME) {
      if (id == null || iconPath == null) {
        group = DefaultActionGroup()
      }
      else {
        group = ActionGroupStub(id = id, actionClass = DEFAULT_ACTION_GROUP_CLASS_NAME, plugin = module, iconPath = iconPath)
      }
    }
    else if (className == DefaultCompactActionGroup::class.java.name) {
      group = DefaultCompactActionGroup()
    }
    else if (id == null) {
      val obj = ApplicationManager.getApplication().instantiateClass<Any>(className, module)
      if (obj !is ActionGroup) {
        reportActionManagerError(module, "class with name \"$className\" should be instance of ${ActionGroup::class.java.name}")
        return null
      }

      if (element.children.size != element.count(ADD_TO_GROUP_ELEMENT_NAME)) {
        if (obj !is DefaultActionGroup) {
          reportActionManagerError(module, "class with name \"$className\" should be instance of $DEFAULT_ACTION_GROUP_CLASS_NAME" +
                                           " because there are children specified")
          return null
        }
      }
      customClass = true
      group = obj
    }
    else {
      group = ActionGroupStub(id = id, actionClass = className, plugin = module, iconPath = iconPath)
      customClass = true
    }

    // read ID and register loaded group
    if (element.attributes.get(INTERNAL_ATTR_NAME).toBoolean() && !ApplicationManager.getApplication().isInternal) {
      state.rememberNotRegisteredInternalActionId(id!!)
      return null
    }

    @Suppress("NAME_SHADOWING")
    val id = id ?: state.registerAnonymousGroupId(element)
    val popup = element.attributes.get("popup")
    if (popup != null) {
      group.isPopup = popup.toBoolean()
      if (group is ActionGroupStub) {
        group.popupDefinedInXml = true
      }
    }

    if (!registerOrReplaceElementAction(state = state, element = element, id = id, action = group, module = module,
                                        actionRegistrar = actionRegistrar)) {
      return null
    }

    configureGroupDescriptionAndIcon(presentation = group.templatePresentation,
                                     description = element.attributes.get(DESCRIPTION),
                                     textValue = element.attributes.get(TEXT_ATTR_NAME),
                                     group = group,
                                     bundleSupplier = bundleSupplier,
                                     id = id,
                                     classLoader = classLoader,
                                     iconPath = iconPath,
                                     module = module,
                                     className = className)

    val searchable = element.attributes.get("searchable")
    if (searchable != null) {
      group.isSearchable = searchable.toBoolean()
    }
    val shortcutOfActionId = element.attributes.get(USE_SHORTCUT_OF_ATTR_NAME)
    if (customClass && shortcutOfActionId != null) {
      actionRegistrar.bindShortcuts(sourceActionId = shortcutOfActionId, targetActionId = id)
    }

    // Process all group's children. There are other groups, actions, references and links
    for (child in element.children) {
      when (child.name) {
        ACTION_ELEMENT_NAME -> {
          val childClassName = child.attributes.get(CLASS_ATTR_NAME)
          if (childClassName.isNullOrEmpty()) {
            reportActionManagerError(module = module, message = "action element should have specified \"class\" attribute")
          }
          else {
            val isInternal = child.attributes.get(INTERNAL_ATTR_NAME).toBoolean()
            val replay = {
              processActionElement(state = state,
                                   className = childClassName,
                                   isInternal = isInternal,
                                   element = child,
                                   module = module,
                                   bundleSupplier = bundleSupplier,
                                   actionRegistrar = actionRegistrar,
                                   keymapToOperations = keymapToOperations,
                                   classLoader = classLoader,
                                   deferred = deferred)
            }
            val action = stageInGroupOverrideOnMissingBase(deferred = deferred,
                                                           group = group,
                                                           groupId = id,
                                                           element = child,
                                                           actionId = obtainActionId(element = child, className = childClassName),
                                                           isInternal = isInternal,
                                                           module = module,
                                                           actionRegistrar = actionRegistrar,
                                                           replay = replay)
                         ?: replay()
            if (action != null) {
              addToGroup(group = group,
                         action = action,
                         constraints = Constraints.LAST,
                         module = module,
                         state = actionRegistrar.state,
                         secondary = isSecondary(child))
            }
          }
        }
        SEPARATOR_ELEMENT_NAME -> {
          processSeparatorNode(parentGroup = group as DefaultActionGroup,
                               element = child,
                               module = module,
                               bundleSupplier = bundleSupplier,
                               actionRegistrar = actionRegistrar,
                               deferred = deferred)
        }
        GROUP_ELEMENT_NAME -> {
          val childClassName = child.attributes.get(CLASS_ATTR_NAME) ?: run {
            // use a default group if class isn't specified
            if ("true" == child.attributes.get("compact")) {
              DefaultCompactActionGroup::class.java.name
            }
            else {
              DEFAULT_ACTION_GROUP_CLASS_NAME
            }
          }
          val childId = child.attributes.get(ID_ATTR_NAME)
          if (childId != null && childId.isEmpty()) {
            reportActionManagerError(module, "ID of the group cannot be an empty string")
          }
          else {
            val replay = {
              processGroupElement(state = state,
                                  className = childClassName,
                                  id = childId,
                                  element = child,
                                  module = module,
                                  bundleSupplier = bundleSupplier,
                                  keymapToOperations = keymapToOperations,
                                  actionRegistrar = actionRegistrar,
                                  classLoader = classLoader,
                                  deferred = deferred)
            }
            val action = stageInGroupOverrideOnMissingBase(deferred = deferred,
                                                           group = group,
                                                           groupId = id,
                                                           element = child,
                                                           actionId = childId,
                                                           isInternal = child.attributes.get(INTERNAL_ATTR_NAME).toBoolean(),
                                                           module = module,
                                                           actionRegistrar = actionRegistrar,
                                                           replay = replay)
                         ?: replay()
            if (action != null) {
              addToGroup(group = group,
                         action = action,
                         constraints = Constraints.LAST,
                         module = module,
                         state = actionRegistrar.state,
                         secondary = false)
            }
          }
        }
        ADD_TO_GROUP_ELEMENT_NAME -> {
          processAddToGroupNode(action = group,
                                element = child,
                                module = module,
                                secondary = isSecondary(child),
                                actionRegistrar = actionRegistrar,
                                deferred = deferred)
        }
        REFERENCE_ELEMENT_NAME -> {
          val action = processReferenceElement(state = state,
                                               element = child,
                                               module = module,
                                               actionRegistrar = actionRegistrar,
                                               deferred = if (group is DefaultActionGroup) deferred else null)
          if (action != null) {
            addToGroup(group = group,
                       action = action,
                       constraints = Constraints.LAST,
                       module = module,
                       state = actionRegistrar.state,
                       secondary = isSecondary(child))
            if (action is ActionReferenceStub) {
              deferred?.deferGroupReference(group = group as DefaultActionGroup, groupId = id, stub = action, module = module,
                                            reportUnresolved = true)
            }
            // the slot pending above owns the unresolved diagnostic for this element
            processReferenceChildren(action = action,
                                     element = child,
                                     module = module,
                                     bundleSupplier = bundleSupplier,
                                     actionRegistrar = actionRegistrar,
                                     deferred = deferred,
                                     reportUnresolved = false)
          }
        }
        OVERRIDE_TEXT_ELEMENT_NAME -> processOverrideTextNode(action = group,
                                                              id = id,
                                                              element = child,
                                                              module = module,
                                                              bundleSupplier = bundleSupplier)
        else -> {
          reportActionManagerError(module, "unexpected name of element \"${child.name}\n")
          return null
        }
      }
    }
    // ops staged while this group id was unregistered apply now, before anything that parses later
    deferred?.flushAddToGroups(groupId = id, actionRegistrar = actionRegistrar)
    return group
  }
  catch (e: CancellationException) {
    throw e
  }
  catch (e: Exception) {
    reportActionManagerError(module = module, message = "cannot create class \"$className\"", cause = e)
    return null
  }
}

private fun processReferenceNode(
  state: ActionPluginRegistrarState,
  element: XmlElement,
  module: IdeaPluginDescriptor,
  bundleSupplier: ActionBundleSupplier,
  actionRegistrar: ActionRegistrar,
  deferred: DeferredActionRegistrations?,
) {
  val action = processReferenceElement(state = state,
                                       element = element,
                                       module = module,
                                       actionRegistrar = actionRegistrar,
                                       deferred = deferred) ?: return
  processReferenceChildren(action = action,
                           element = element,
                           module = module,
                           bundleSupplier = bundleSupplier,
                           actionRegistrar = actionRegistrar,
                           deferred = deferred,
                           reportUnresolved = true)
}

// shared by top-level reference nodes and references inside a group; add-to-group riders and synonyms behave identically
private fun processReferenceChildren(
  action: AnAction,
  element: XmlElement,
  module: IdeaPluginDescriptor,
  bundleSupplier: ActionBundleSupplier,
  actionRegistrar: ActionRegistrar,
  deferred: DeferredActionRegistrations?,
  reportUnresolved: Boolean,
) {
  if (deferred != null && action is ActionReferenceStub) {
    // add-to-group riders run now so the stub takes the parse position; the staged node reports and applies synonyms
    for (child in element.children) {
      if (ADD_TO_GROUP_ELEMENT_NAME == child.name) {
        processAddToGroupNode(action = action,
                              element = child,
                              module = module,
                              secondary = isSecondary(child),
                              actionRegistrar = actionRegistrar,
                              deferred = deferred)
      }
    }
    if (reportUnresolved || element.children.any { SYNONYM_ELEMENT_NAME == it.name }) {
      deferred.deferReferenceNode(element = element, module = module, bundleSupplier = bundleSupplier, reportUnresolved = reportUnresolved)
    }
    return
  }
  for (child in element.children) {
    if (ADD_TO_GROUP_ELEMENT_NAME == child.name) {
      processAddToGroupNode(action = action,
                            element = child,
                            module = module,
                            secondary = isSecondary(child),
                            actionRegistrar = actionRegistrar,
                            deferred = deferred)
    }
    else if (SYNONYM_ELEMENT_NAME == child.name) {
      processSynonymNode(action = action, element = child, module = module, bundleSupplier = bundleSupplier, hasBundle = bundleSupplier.hasBundle)
    }
  }
}

/**
 * @param element description of a link
 */
private fun processAddToGroupNode(
  action: AnAction,
  element: XmlElement,
  module: IdeaPluginDescriptor,
  secondary: Boolean,
  actionRegistrar: ActionRegistrar,
  deferred: DeferredActionRegistrations? = null,
) {
  val name = if (action is ActionStub) action.className else action.javaClass.name
  val id = if (action is ActionStubBase) action.id else actionRegistrar.state.getActionId(action)!!
  addToGroupByXmlElement(action = action,
                         actionName = "$name ($id)",
                         element = element,
                         module = module,
                         secondary = secondary,
                         actionRegistrar = actionRegistrar,
                         deferred = deferred)
}

private fun addToGroupByXmlElement(
  action: AnAction,
  actionName: String,
  element: XmlElement,
  module: IdeaPluginDescriptor,
  secondary: Boolean,
  actionRegistrar: ActionRegistrar,
  deferred: DeferredActionRegistrations?,
) {
  val groupId = element.attributes.get(GROUP_ID_ATTR_NAME)
  if (deferred != null && !groupId.isNullOrEmpty() && actionRegistrar.getAction(groupId) == null) {
    deferred.deferAddToGroup(action = action, actionName = actionName, element = element, module = module, secondary = secondary)
    return
  }

  // parent group
  val parentGroup = getParentGroup(groupId = groupId,
                                   actionName = actionName,
                                   module = module,
                                   actionRegistrar = actionRegistrar) ?: return

  // anchor attribute
  val anchor = parseAnchor(element.attributes.get("anchor"), actionName, module) ?: return
  val relativeToActionId = element.attributes.get("relative-to-action")
  if ((Anchor.BEFORE == anchor || Anchor.AFTER == anchor) && relativeToActionId == null) {
    reportActionManagerError(module, "$actionName: \"relative-to-action\" cannot be null if anchor is \"after\" or \"before\"")
    return
  }

  addToGroup(group = parentGroup,
             action = action,
             state = actionRegistrar.state,
             constraints = Constraints(anchor, relativeToActionId),
             module = module,
             secondary = secondary)
  if (deferred != null && action is ActionReferenceStub && !groupId.isNullOrEmpty()) {
    // the enclosing staged reference node reports an unresolved target, so this retraction stays silent
    deferred.deferGroupReference(group = parentGroup, groupId = groupId, stub = action, module = module, reportUnresolved = false)
  }
}

private fun getParentGroup(
  groupId: String?,
  actionName: String?,
  module: IdeaPluginDescriptor,
  actionRegistrar: ActionRegistrar,
): DefaultActionGroup? {
  if (groupId.isNullOrEmpty()) {
    reportActionManagerError(module, "$actionName: attribute \"group-id\" should be defined")
    return null
  }

  val parentGroup = getAction(id = groupId, canReturnStub = true, actionRegistrar = actionRegistrar)
  if (parentGroup == null) {
    reportActionManagerError(module = module,
                             message = "$actionName: group with id \"$groupId\" isn't registered so the action won't be added to it; the action can be invoked via \"Find Action\"",
                             cause = null)
    return null
  }
  if (parentGroup !is DefaultActionGroup) {
    reportActionManagerError(module,
                             "$actionName: group with id \"$groupId\" should be instance of ${DefaultActionGroup::class.java.name}" +
                             " but was ${parentGroup.javaClass}")
    return null
  }
  return parentGroup
}

/**
 * @param parentGroup group which is the parent of the separator. It can be `null` in that
 * case separator will be added to a group described in the <add-to-group ...> sub element.
 * @param element     XML element which represent separator. `</add-to-group>`
 */
@Suppress("HardCodedStringLiteral")
private fun processSeparatorNode(
  parentGroup: DefaultActionGroup?,
  element: XmlElement,
  module: IdeaPluginDescriptor,
  bundleSupplier: ActionBundleSupplier,
  actionRegistrar: ActionRegistrar,
  deferred: DeferredActionRegistrations?,
) {
  val text = element.attributes.get(TEXT_ATTR_NAME)
  val key = element.attributes.get(KEY_ATTR_NAME)
  val separator = when {
    text != null -> Separator(text)
    key != null -> createSeparator(bundleSupplier, key)
    else -> Separator.getInstance()
  }
  if (parentGroup != null) {
    addToGroup(group = parentGroup,
               action = separator,
               constraints = Constraints.LAST,
               module = module,
               state = actionRegistrar.state,
               secondary = false)
  }
  // try to find inner <add-to-parent...> tag
  for (child in element.children) {
    if (ADD_TO_GROUP_ELEMENT_NAME == child.name) {
      processAddToGroupNode(action = separator,
                            element = child,
                            module = module,
                            secondary = isSecondary(child),
                            actionRegistrar = actionRegistrar,
                            deferred = deferred)
    }
  }
}

private fun processProhibitNode(element: XmlElement, module: IdeaPluginDescriptor, actionRegistrar: ActionRegistrar) {
  val id = element.attributes.get(ID_ATTR_NAME)
  if (id == null) {
    reportActionManagerError(module, "'id' attribute is required for 'unregister' elements")
    return
  }
  prohibitAction(id, actionRegistrar)
}

private fun prohibitAction(actionId: String, actionRegistrar: ActionRegistrar) {
  val state = actionRegistrar.state
  state.prohibitAction(actionId)
  val action = getAction(
    id = actionId,
    canReturnStub = false,
    actionRegistrar = actionRegistrar
  )
  if (action != null) {
    if (actionRegistrar.isPostInit) {
      AbbreviationManager.getInstance().removeAllAbbreviations(actionId)
    }
    state.withLock {
      unregisterAction(actionId = actionId, actionRegistrar = actionRegistrar)
    }
  }
}

private fun processUnregisterNode(
  element: XmlElement,
  module: IdeaPluginDescriptor,
  state: ActionPluginRegistrarState,
  actionRegistrar: ActionRegistrar,
) {
  val id = element.attributes.get(ID_ATTR_NAME)
  if (id == null) {
    reportActionManagerError(module, "'id' attribute is required for 'unregister' elements")
    return
  }

  val action = getAction(id = id, canReturnStub = false, actionRegistrar = actionRegistrar)
  if (action == null) {
    reportActionManagerError(module, "Trying to unregister non-existing action $id")
    return
  }

  state.rememberUnregisteredActionId(id)
  AbbreviationManager.getInstance().removeAllAbbreviations(id)
  unregisterAction(actionId = id, actionRegistrar = actionRegistrar)
}

private fun processReferenceElement(
  state: ActionPluginRegistrarState,
  element: XmlElement,
  module: IdeaPluginDescriptor,
  actionRegistrar: ActionRegistrar,
  deferred: DeferredActionRegistrations?,
): AnAction? {
  val ref = getReferenceActionId(element)
  if (ref.isNullOrEmpty()) {
    reportActionManagerError(module, "ID of reference element should be defined", null)
    return null
  }

  if (actionRegistrar.state.isActionProhibited(ref)) {
    return null
  }

  val action = getAction(id = ref, canReturnStub = true, actionRegistrar = actionRegistrar)
  if (action == null) {
    if (deferred != null) {
      return ActionReferenceStub(id = ref, plugin = module)
    }
    if (!state.wasInternalActionSkipped(ref) && !state.wasActionUnregistered(ref)) {
      reportActionManagerError(module, "action specified by reference isn't registered (ID=$ref)", null)
    }
    return null
  }
  return action
}

private fun unloadActionsImpl(
  state: ActionPluginRegistrarState,
  module: IdeaPluginDescriptorImpl,
  actionRegistrar: PostInitActionRegistrar,
  unregisterAction: (String) -> Unit,
  replaceAction: (String, AnAction) -> Unit,
  removedKeymapOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
) {
  val descriptors = module.actions
  for (i in descriptors.indices.reversed()) {
    val descriptor = descriptors[i]
    val element = descriptor.element
    when (descriptor.name) {
      ActionElementName.action -> unloadActionElement(element, module, state, actionRegistrar, unregisterAction, replaceAction, removedKeymapOperations)
      ActionElementName.group -> unloadGroupElement(element, module, state, actionRegistrar, unregisterAction, replaceAction, removedKeymapOperations)
      ActionElementName.reference -> {
        val actionId = getReferenceActionId(element)
        // the reversed walk unregisters an action of this module, and removes it from its groups, before an earlier reference to it
        val action = actionId?.let { getAction(id = it, canReturnStub = true, actionRegistrar = actionRegistrar) } ?: continue
        for ((name, attributes) in element.children) {
          if (name != ADD_TO_GROUP_ELEMENT_NAME) {
            continue
          }

          val groupId = attributes.get(GROUP_ID_ATTR_NAME)
          val parentGroup = getParentGroup(groupId = groupId,
                                           actionName = actionId,
                                           module = module,
                                           actionRegistrar = actionRegistrar) ?: return
          removeFromGroup(group = parentGroup,
                          action = action,
                          actionId = actionId,
                          groupId = groupId,
                          state = actionRegistrar.state)
        }
      }
      else -> {
      }
    }
  }
}

private fun unloadGroupElement(
  element: XmlElement,
  module: IdeaPluginDescriptorImpl,
  state: ActionPluginRegistrarState,
  actionRegistrar: PostInitActionRegistrar,
  unregisterAction: (String) -> Unit,
  replaceAction: (String, AnAction) -> Unit,
  removedKeymapOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
) {
  val id = element.attributes.get(ID_ATTR_NAME) ?: state.removeAnonymousGroupId(element)
  for (groupChild in element.children) {
    if (groupChild.name == ACTION_ELEMENT_NAME) {
      unloadActionElement(groupChild, module, state, actionRegistrar, unregisterAction, replaceAction, removedKeymapOperations)
    }
    else if (groupChild.name == GROUP_ELEMENT_NAME) {
      unloadGroupElement(groupChild, module, state, actionRegistrar, unregisterAction, replaceAction, removedKeymapOperations)
    }
  }
  // an internal group that was skipped at load has no id to unregister
  if (id != null) {
    if (unregisterOrRestoreBaseAction(id = id,
                                      element = element,
                                      module = module,
                                      state = state,
                                      actionRegistrar = actionRegistrar,
                                      unregisterAction = unregisterAction,
                                      replaceAction = replaceAction)) {
      collectShortcutOperations(element = element, actionId = id, module = module, keymapToOperations = removedKeymapOperations)
    }
  }
}

private fun unloadActionElement(
  element: XmlElement,
  module: IdeaPluginDescriptorImpl,
  state: ActionPluginRegistrarState,
  actionRegistrar: PostInitActionRegistrar,
  unregisterAction: (String) -> Unit,
  replaceAction: (String, AnAction) -> Unit,
  removedKeymapOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
) {
  val id = obtainActionId(element = element, className = element.attributes.get(CLASS_ATTR_NAME))
  if (unregisterOrRestoreBaseAction(id = id,
                                    element = element,
                                    module = module,
                                    state = state,
                                    actionRegistrar = actionRegistrar,
                                    unregisterAction = unregisterAction,
                                    replaceAction = replaceAction)) {
    collectShortcutOperations(element = element, actionId = id, module = module, keymapToOperations = removedKeymapOperations)
  }
}

private fun collectShortcutOperations(
  element: XmlElement,
  actionId: String,
  module: IdeaPluginDescriptorImpl,
  keymapToOperations: MutableMap<String, MutableList<KeymapShortcutOperation>>,
) {
  for (child in element.children) {
    when (child.name) {
      "keyboard-shortcut" -> processKeyboardShortcutNode(element = child,
                                                         actionId = actionId,
                                                         module = module,
                                                         keymapToOperations = keymapToOperations,
                                                         reportErrors = false)
      "keyboard-gesture-shortcut" -> processKeyboardGestureShortcutNode(element = child,
                                                                        actionId = actionId,
                                                                        module = module,
                                                                        keymapToOperations = keymapToOperations,
                                                                        reportErrors = false)
      "mouse-shortcut" -> processMouseShortcutNode(element = child,
                                                   actionId = actionId,
                                                   module = module,
                                                   keymapToOperations = keymapToOperations,
                                                   reportErrors = false)
    }
  }
}

/**
 * Removes the action that [element] registered under [id].
 * An `overrides="true"` element gives [id] back to the base action, in each group that holds the override.
 * The base action does not go into the groups of the `add-to-group` children of [element].
 * A missing base action is an error, and then the override is unregistered.
 */
private fun unregisterOrRestoreBaseAction(
  id: String,
  element: XmlElement,
  module: IdeaPluginDescriptorImpl,
  state: ActionPluginRegistrarState,
  actionRegistrar: PostInitActionRegistrar,
  unregisterAction: (String) -> Unit,
  replaceAction: (String, AnAction) -> Unit,
): Boolean {
  if (!element.attributes.get(OVERRIDES_ATTR_NAME).toBoolean()) {
    unregisterAction(id)
    return !state.wasInternalActionSkipped(id) && !actionRegistrar.state.isActionProhibited(id)
  }
  // a skipped or failed override registered nothing, so the base action keeps the id
  if (!state.removeAppliedOverride(element)) {
    return false
  }

  val override = actionRegistrar.getAction(id)
  if (override == null) {
    // something else removed the override, for example the unload of the base action; nothing comes back
    actionRegistrar.state.removeBaseAction(id)
    return true
  }
  val baseAction = actionRegistrar.state.getBaseAction(id)
  if (baseAction == null) {
    reportActionManagerError(module, "cannot restore the base action of '$id' because it is missing; the override is unregistered")
    unregisterAction(id)
    return true
  }

  removeFromAddToGroupTargets(id = id, action = override, element = element, actionRegistrar = actionRegistrar)
  replaceStubsInParentGroups(id = id, action = override, actionRegistrar = actionRegistrar)
  replaceAction(id, baseAction)
  actionRegistrar.state.removeBaseAction(id)
  if (baseAction is DefaultActionGroup) {
    addChildGroupMappings(group = baseAction, groupId = id, state = actionRegistrar.state)
  }
  return true
}

// the restore puts the base action into each group of the override, so the override first leaves the groups that only this element added
private fun removeFromAddToGroupTargets(id: String, action: AnAction, element: XmlElement, actionRegistrar: ActionRegistrar) {
  for (child in element.children) {
    if (child.name != ADD_TO_GROUP_ELEMENT_NAME) {
      continue
    }

    val groupId = child.attributes.get(GROUP_ID_ATTR_NAME) ?: continue
    val group = actionRegistrar.getAction(groupId) as? DefaultActionGroup ?: continue
    removeFromGroup(group = group, action = action, actionId = id, groupId = groupId, state = actionRegistrar.state)
  }
}

// DefaultActionGroup.replaceAction finds a child by identity, but a group can still hold the stub of the converted override;
// that stub keeps the unloaded plugin, so the override takes the place of the stub before the restore
private fun replaceStubsInParentGroups(id: String, action: AnAction, actionRegistrar: ActionRegistrar) {
  for (groupId in actionRegistrar.state.getParentGroupIds(id)) {
    val group = actionRegistrar.getAction(groupId) as? DefaultActionGroup ?: continue
    val stub = group.childActionsOrStubs.firstOrNull { it !== action && it is ActionStubBase && it.id == id } ?: continue
    group.replaceAction(stub, action)
  }
}

/**
 * Slot holder for a not-yet-registered `<reference ref=X>` target — as a `<group>` child, or inserted into a resolved
 * group by an `add-to-group` rider of a top-level reference (honoring the rider's anchor and secondary attributes).
 * Occupies the exact parse position, exposes the referenced id so anchors match it immediately,
 * and is replaced in place by [DeferredActionRegistrations.resolveAll].
 * A stub that escapes the pass is healed lazily by [DefaultActionGroup.getChildren].
 */
private class ActionReferenceStub(
  override val id: String,
  override val plugin: PluginDescriptor,
) : AnAction(), ActionStubBase {
  override val iconPath: String?
    get() = null

  override fun actionPerformed(e: AnActionEvent): Unit = throw UnsupportedOperationException()
}

private sealed interface PendingRegistration

private class PendingGroupReference(
  @JvmField val group: DefaultActionGroup,
  @JvmField val groupId: String,
  @JvmField val stub: ActionReferenceStub,
  @JvmField val module: IdeaPluginDescriptor,
  @JvmField val reportUnresolved: Boolean,
) : PendingRegistration

private class PendingReferenceNode(
  @JvmField val element: XmlElement,
  @JvmField val module: IdeaPluginDescriptor,
  @JvmField val bundleSupplier: ActionBundleSupplier,
  @JvmField val reportUnresolved: Boolean,
) : PendingRegistration

private class PendingAddToGroup(
  @JvmField val action: AnAction,
  @JvmField val actionName: String,
  @JvmField val element: XmlElement,
  @JvmField val module: IdeaPluginDescriptor,
  @JvmField val secondary: Boolean,
) : PendingRegistration

// replaying the whole descriptor element reuses the eager override path, including its diagnostics
private class PendingOverride(
  @JvmField val actionId: String,
  @JvmField val replay: () -> AnAction?,
) : PendingRegistration

/**
 * Per-registration-pass collector.
 * Unresolved `<reference>` targets and `add-to-group` groups are staged in parse order and resolved
 * by [resolveAll] at the end of the pass; whatever is still unresolved gets its diagnostics there.
 * The one intended exception: an action unregistered after staging supersedes its own `add-to-group`,
 * so [applyStagedAddToGroup] skips it silently even when the target group is also missing.
 */
private class DeferredActionRegistrations {
  private val pending = ArrayList<PendingRegistration>()
  private var stagedOverrideCount = 0

  fun deferGroupReference(
    group: DefaultActionGroup,
    groupId: String,
    stub: ActionReferenceStub,
    module: IdeaPluginDescriptor,
    reportUnresolved: Boolean,
  ) {
    pending.add(PendingGroupReference(group = group, groupId = groupId, stub = stub, module = module, reportUnresolved = reportUnresolved))
  }

  fun deferReferenceNode(element: XmlElement, module: IdeaPluginDescriptor, bundleSupplier: ActionBundleSupplier, reportUnresolved: Boolean) {
    pending.add(PendingReferenceNode(element = element, module = module, bundleSupplier = bundleSupplier, reportUnresolved = reportUnresolved))
  }

  fun deferAddToGroup(action: AnAction, actionName: String, element: XmlElement, module: IdeaPluginDescriptor, secondary: Boolean) {
    pending.add(PendingAddToGroup(action = action, actionName = actionName, element = element, module = module, secondary = secondary))
  }

  fun deferOverride(actionId: String, replay: () -> AnAction?) {
    pending.add(PendingOverride(actionId = actionId, replay = replay))
    stagedOverrideCount++
  }

  // a staged override applies the moment its base id registers, in staging order (last one wins as with sequential replaces)
  fun flushOverrides(actionRegistrar: ActionRegistrar) {
    while (stagedOverrideCount > 0) {
      val ready = pending.filterIsInstance<PendingOverride>().filter { actionRegistrar.getAction(it.actionId) != null }
      if (ready.isEmpty()) {
        return
      }
      pending.removeAll(ready.toSet())
      stagedOverrideCount -= ready.size
      ready.forEach { it.replay() }
    }
  }

  // ops staged while the group id was unregistered apply at its registration in staging order,
  // keeping them ahead of everything that parses after the group; finalize backstops groups that never register
  fun flushAddToGroups(groupId: String, actionRegistrar: ActionRegistrar) {
    val staged = pending.filterIsInstance<PendingAddToGroup>()
      .filter { groupId == it.element.attributes.get(GROUP_ID_ATTR_NAME) }
    if (staged.isEmpty()) {
      return
    }
    pending.removeAll(staged.toSet())
    staged.forEach { applyStagedAddToGroup(pending = it, actionRegistrar = actionRegistrar, deferred = this) }
  }

  // rounds: an override replay may stage follow-up entries (rider stubs, staged adds); each round strictly consumes
  fun resolveAll(state: ActionPluginRegistrarState, actionRegistrar: ActionRegistrar) {
    while (pending.isNotEmpty()) {
      val batch = pending.toList()
      pending.clear()
      stagedOverrideCount = 0
      batch.forEach { entry ->
        when (entry) {
          is PendingGroupReference -> resolveGroupReference(pending = entry, state = state, actionRegistrar = actionRegistrar)
          is PendingReferenceNode -> resolveReferenceNode(pending = entry, state = state, actionRegistrar = actionRegistrar)
          is PendingAddToGroup -> applyStagedAddToGroup(pending = entry, actionRegistrar = actionRegistrar, deferred = null)
          is PendingOverride -> entry.replay()
        }
      }
    }
  }
}

private fun resolveGroupReference(
  pending: PendingGroupReference,
  state: ActionPluginRegistrarState,
  actionRegistrar: ActionRegistrar,
) {
  val stub = pending.stub
  val group = findGroupContainingStub(group = pending.group, groupId = pending.groupId, stub = stub, actionRegistrar = actionRegistrar)
              ?: return

  val ref = stub.id
  if (actionRegistrar.state.isActionProhibited(ref)) {
    retractReferenceStub(group = group, stub = stub, state = actionRegistrar.state)
    return
  }

  val action = actionRegistrar.getAction(ref)
  if (action == null) {
    // a target removed via <unregister> retracts as silently as a prohibited one
    retractReferenceStub(group = group, stub = stub, state = actionRegistrar.state)
    if (pending.reportUnresolved && !state.wasInternalActionSkipped(ref) && !state.wasActionUnregistered(ref)) {
      reportActionManagerError(pending.module, "action specified by reference isn't registered (ID=$ref)", null)
    }
    return
  }

  if (group.containsAction(action)) {
    retractReferenceStub(group = group, stub = stub, state = actionRegistrar.state)
    reportActionManagerError(pending.module, "Cannot add an action twice: $ref " +
                                             "(${if (action is ActionStub) action.className else action.javaClass.name})")
    return
  }

  val secondary = !group.isPrimary(stub)
  group.replaceAction(stub, action)
  group.setAsPrimary(stub, true)
  if (secondary) {
    group.setAsPrimary(action, false)
  }
}

/**
 * A `keep-content` group override transplants the staged [ActionReferenceStub] into the replacement instance
 * while [PendingGroupReference.group] still points at the replaced one, so the currently registered group wins.
 */
private fun findGroupContainingStub(
  group: DefaultActionGroup,
  groupId: String,
  stub: ActionReferenceStub,
  actionRegistrar: ActionRegistrar,
): DefaultActionGroup? {
  val registered = actionRegistrar.getAction(groupId) as? DefaultActionGroup
  if (registered != null && registered.containsAction(stub)) {
    return registered
  }
  return group.takeIf { it.containsAction(stub) }
}

private fun retractReferenceStub(group: DefaultActionGroup, stub: ActionReferenceStub, state: ActionManagerState) {
  group.remove(stub, null)
  group.setAsPrimary(stub, true)
  val groupId = if (group is ActionStubBase) group.id else state.getActionId(group)
  groupId?.let { state.removeGroupMapping(stub.id, it) }
}

// mid-pass flush passes the collector so a still-unresolved rider action lands as a stub in flush position;
// the finalize backstop passes null and skips such stubs silently — the staged reference node reports them
private fun applyStagedAddToGroup(pending: PendingAddToGroup, actionRegistrar: ActionRegistrar, deferred: DeferredActionRegistrations?) {
  val action = pending.action
  val actionToAdd = when (action) {
    is Separator -> action
    is ActionReferenceStub -> actionRegistrar.getAction(action.id) ?: if (deferred == null) return else action
    is ActionStubBase -> if (actionRegistrar.getAction(action.id) == null) return else action
    else -> if (actionRegistrar.state.getActionId(action) == null) return else action
  }
  addToGroupByXmlElement(action = actionToAdd,
                         actionName = pending.actionName,
                         element = pending.element,
                         module = pending.module,
                         secondary = pending.secondary,
                         actionRegistrar = actionRegistrar,
                         deferred = deferred)
}

private fun resolveReferenceNode(
  pending: PendingReferenceNode,
  state: ActionPluginRegistrarState,
  actionRegistrar: ActionRegistrar,
) {
  val element = pending.element
  val ref = getReferenceActionId(element) ?: return
  if (actionRegistrar.state.isActionProhibited(ref)) {
    return
  }

  val action = actionRegistrar.getAction(ref)
  if (action == null) {
    if (pending.reportUnresolved && !state.wasInternalActionSkipped(ref) && !state.wasActionUnregistered(ref)) {
      reportActionManagerError(pending.module, "action specified by reference isn't registered (ID=$ref)", null)
    }
    return
  }

  // add-to-group riders were placed as stubs at parse position; only synonyms wait for the resolved action
  for (child in element.children) {
    if (SYNONYM_ELEMENT_NAME == child.name) {
      processSynonymNode(action = action,
                         element = child,
                         module = pending.module,
                         bundleSupplier = pending.bundleSupplier,
                         hasBundle = pending.bundleSupplier.hasBundle)
    }
  }
}
