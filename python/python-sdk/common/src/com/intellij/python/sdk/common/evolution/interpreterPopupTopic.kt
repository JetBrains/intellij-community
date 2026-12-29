package com.intellij.python.sdk.common.evolution

import com.intellij.openapi.project.Project
import com.intellij.platform.rpc.topics.ProjectRemoteTopic
import com.intellij.platform.rpc.topics.sendToClient
import kotlinx.serialization.builtins.serializer
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls

/** Asks the frontend to open the interpreter popup. The event is the [EvoPyProjectDto.key] of the project. */
@ApiStatus.Internal
val INTERPRETER_POPUP_TOPIC: ProjectRemoteTopic<String> = ProjectRemoteTopic("PyInterpreterPopupTopic", String.serializer())

/** Opens the interpreter popup for the project with the key [pyProjectKey] at the current client. */
@ApiStatus.Internal
fun sendShowInterpreterPopup(project: Project, pyProjectKey: @NonNls String) {
  INTERPRETER_POPUP_TOPIC.sendToClient(project, pyProjectKey)
}
