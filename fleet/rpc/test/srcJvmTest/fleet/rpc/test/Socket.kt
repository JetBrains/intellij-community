// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:UseSerializers(SendChannelSerializer::class, ReceiveChannelSerializer::class)

package fleet.rpc.test

import fleet.rpc.core.ReceiveChannelSerializer
import fleet.rpc.core.SendChannelSerializer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/**
 * Two [Socket]s that are connected to each other. A copy of `fleet.api.Connection`, which is not in community.
 */
class Connection<T> {
  val localSocket: Socket<T>
  val remoteSocket: Socket<T>

  init {
    val channel1 = Channel<T>()
    val channel2 = Channel<T>()
    localSocket = Socket(channel1, channel2)
    remoteSocket = Socket(channel2, channel1)
  }
}

/**
 * A copy of `fleet.api.Socket`, which is not in community.
 */
@Serializable
data class Socket<T>(val sender: SendChannel<T>, val receiver: ReceiveChannel<T>)
