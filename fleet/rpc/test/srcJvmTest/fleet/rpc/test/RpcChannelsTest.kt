package fleet.rpc.test

import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.client.RemoteIsCancelledException
import fleet.rpc.core.PrefetchStrategy
import fleet.rpc.core.RpcException
import fleet.rpc.core.RpcMessage
import fleet.rpc.core.message
import fleet.rpc.remoteApiDescriptor
import fleet.util.UID
import fleet.util.channels.channels
import fleet.util.channels.use
import fleet.util.logging.logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.consume
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.channels.toList
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

class RpcChannelsTest {

  companion object {
    private val logger = logger<RpcChannelsTest>()
  }

  @Rpc
  interface ChannelsTestApi : RemoteApi<Unit> {
    suspend fun echo(toServer: ReceiveChannel<Int>, fromServer: SendChannel<Int>)
    suspend fun twoSendChannels(first: SendChannel<Int>, second: SendChannel<Int>)
    suspend fun channelWithThrowable(message: String, toServer: ReceiveChannel<Int>, fromServer: SendChannel<Int>)

    suspend fun sendSendChannel(channel: SendChannel<SendChannel<String>>): String
    suspend fun sendReceiveChannel(channel: SendChannel<ReceiveChannel<String>>)
    suspend fun receiveSendChannel(channel: ReceiveChannel<SendChannel<String>>)
    suspend fun receiveReceiveChannel(channel: ReceiveChannel<ReceiveChannel<String>>): String

    suspend fun passNullableChannel(channel: ReceiveChannel<String>?): String?

    suspend fun receiveThenSend(socket: Socket<String>)
    suspend fun sendThenReceive(msg: String, socket: Socket<String>): String
    suspend fun tunnelFromServerToClient(connections: SendChannel<Socket<ByteArray>>)
    suspend fun tunnelFromClientToServer(connections: ReceiveChannel<Socket<ByteArray>>)

    suspend fun returnChannel(from: Int, to: Int): ReceiveChannel<Int>
    suspend fun producerIsCancelled(): Flow<Unit>

    suspend fun streamingUnderLock(debugToken: UID, from: Int, to: Int): ReceiveChannel<Int>

    /**
     * Returns a [SendChannel] the *client* writes to: the client becomes the producer and the server is the consumer.
     * The server keeps consuming until the channel is closed/cancelled and reports the number of live consumers via [aliveSinks].
     */
    suspend fun openSink(): SendChannel<Int>

    suspend fun aliveSinks(): Int
  }

  class ChannelsTestApiImpl(val coroutineScope: CoroutineScope) : ChannelsTestApi {

    private val aliveSinkCount = AtomicInteger(0)

    override suspend fun openSink(): SendChannel<Int> {
      val (send, receive) = channels<Int>()
      // count the consumer as soon as the stream is handed out, drop it only once the channel is torn down
      aliveSinkCount.incrementAndGet()
      coroutineScope.launch {
        try {
          receive.consumeEach { }
        }
        finally {
          aliveSinkCount.decrementAndGet()
        }
      }
      return send
    }

    override suspend fun aliveSinks(): Int = aliveSinkCount.get()

    override suspend fun echo(toServer: ReceiveChannel<Int>, fromServer: SendChannel<Int>) {
      coroutineScope.launch {
        try {
          fromServer.use {
            toServer.consumeEach { x ->
              fromServer.send(x)
            }
          }
        }
        catch (_: Exception) {
        }
      }
    }

    override suspend fun twoSendChannels(first: SendChannel<Int>, second: SendChannel<Int>) {
      first.send(1)
      second.send(1)
    }

    override suspend fun channelWithThrowable(message: String, toServer: ReceiveChannel<Int>, fromServer: SendChannel<Int>) {
      coroutineScope.launch {
        try {
          toServer.receive()
        }
        catch (e: Throwable) {
          fromServer.close(e)
        }
      }
    }

    override suspend fun sendSendChannel(channel: SendChannel<SendChannel<String>>): String {
      val innerChannel = Channel<String>()
      channel.send(innerChannel)
      return innerChannel.receive()
    }

    override suspend fun sendReceiveChannel(channel: SendChannel<ReceiveChannel<String>>) {
      coroutineScope.launch {
        val innerChannel = Channel<String>()
        channel.send(innerChannel)
        innerChannel.send("123")
      }
    }

    override suspend fun receiveSendChannel(channel: ReceiveChannel<SendChannel<String>>) {
      coroutineScope.launch {
        val innerChannel = channel.receive()
        innerChannel.send("123")
      }
    }

    override suspend fun receiveReceiveChannel(channel: ReceiveChannel<ReceiveChannel<String>>): String {
      val innerChannel = channel.receive()
      return innerChannel.receive()
    }

    override suspend fun passNullableChannel(channel: ReceiveChannel<String>?): String? {
      return channel?.consumeAsFlow()?.fold("") { a, b -> a + b }
    }

    override suspend fun tunnelFromServerToClient(connections: SendChannel<Socket<ByteArray>>) {
      coroutineScope.launch {
        try {
          for (connection in listOf(Connection<ByteArray>(), Connection(), Connection())) {
            connections.send(connection.remoteSocket)
            coroutineScope.launch {
              connection.localSocket.receiver.consumeEach { message ->
                connection.localSocket.sender.send(message)
              }
            }
          }
          connections.close()
        }
        catch (e: Exception) {
          connections.close(e)
        }
      }
    }

    override suspend fun tunnelFromClientToServer(connections: ReceiveChannel<Socket<ByteArray>>) {
      coroutineScope.launch {
        connections.consumeEach { wire ->
          coroutineScope.launch {
            wire.receiver.consumeEach { message ->
              wire.sender.send(message)
            }
          }
        }
      }
    }

    override suspend fun returnChannel(from: Int, to: Int): ReceiveChannel<Int> {
      return coroutineScope.produce {
        for (i in from..to) {
          send(i)
        }
      }
    }

    override suspend fun receiveThenSend(socket: Socket<String>) {
      val msg = socket.receiver.receive()
      socket.sender.send(msg)
    }

    override suspend fun sendThenReceive(msg: String, socket: Socket<String>): String {
      socket.sender.send(msg)
      return socket.receiver.receive()
    }

    override suspend fun producerIsCancelled(): Flow<Unit> {
      return flow {
        throw CancellationException()
      }
    }

    private val mutex = Mutex(false)

    override suspend fun streamingUnderLock(debugToken: UID, from: Int, to: Int): ReceiveChannel<Int> {
      val (send, receive) = channels<Int>()
      coroutineScope.launch(start = CoroutineStart.ATOMIC) {
        mutex.withLock {
          logger.info { "Acquired mutex $debugToken" }
          try {
            send.use {
              for (i in from..to) {
                send.send(i)
              }
            }
          }
          finally {
            logger.info { "Released mutex $debugToken" }
          }
        }
      }
      return receive
    }
  }

  @Test
  fun testStreamToServer() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { api, _ ->
          val to = Channel<Int>()
          val from = Channel<Int>()
          api.mock<ChannelsTestApi>(remoteApiDescriptor()).echo(to, from)

          val sent = mutableListOf<Int>()
          launch {
            for (i in 1..100) {
              to.send(i)
              sent.add(i)
            }
            to.close()
          }

          val received = mutableListOf<Int>()
          from.consumeEach { a ->
            received.add(a)
          }
          assertEquals(sent, received)
        }

      }
    }
  }

  @Test
  fun `closing channel on client closes it on server`() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          val to = Channel<Int>()
          val from = Channel<Int>()
          api.mock<ChannelsTestApi>(remoteApiDescriptor()).echo(to, from)

          to.send(1)
          to.close()

          assertEquals(1, from.receive())
          assertFailsWith<ClosedReceiveChannelException> {
            from.receive()
          }
        }

      }
    }
  }

  @Test
  fun `closing channel on client with error closes it on server with error`() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          val to = Channel<Int>()
          val from = Channel<Int>()
          api.mock<ChannelsTestApi>(remoteApiDescriptor()).echo(to, from)

          to.send(1)
          to.close(RuntimeException("close channel on client"))

          assertEquals(1, from.receive())
          assertFailsWith<RpcException> {
            from.receive()
          }
        }
      }
    }
  }

  // A call returning a producer channel registers the client's ToRemote stream only when the
  // CallResult is processed. If the call coroutine is cancelled before that, the client drops the CallResult and
  // never announces itself, while the server's FromRemote consumer keeps waiting for data that will never arrive.
  @Test
  fun `cancelling call returning a producer channel does not leak the consumer on remote`() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { api, _ ->
          val channels = api.mock<ChannelsTestApi>(remoteApiDescriptor())
          repeat(300) {
            val job = launch {
              // the client becomes the producer of this channel
              val sink = channels.openSink()
              // if the call completed before cancellation, shut the producer down cleanly
              sink.close()
            }
            // cancel while the call is in flight, racing the CallResult delivery
            job.cancelAndJoin()
          }
          // every consumer the server created must eventually be torn down,
          // even for the calls that were cancelled before their CallResult was processed
          waiting("all remote consumers are cancelled") {
            assertEquals(0, channels.aliveSinks())
          }
        }
      }
    }
  }

  @Test
  fun `cancelling channel cancels it on other side`() {
    rpcTest {
      mock().use { mock ->
        withRealRpcClient(mock) { api, _ ->
          val toServer = Channel<Int>()
          val fromServer = Channel<Int>()
          api.mock<ChannelsTestApi>(remoteApiDescriptor()).echo(toServer, fromServer)
          fromServer.cancel()
          assertFailsWith<CancellationException> {
            var i = 0
            while (true) {
              toServer.send(i++)
              delay(10)
            }
          }
        }
      }
    }
  }

  // This should be a flaky test, but it's hard to break w/o adding delays in rpc
  // However, it checks a valid (non-covered) use case so I decided to commit it
  @Test
  fun `cancelling user read channel during receiving data from inet does not crash rpc`() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          val toServer = Channel<Int>(Channel.UNLIMITED)
          val fromServer = Channel<Int>(Channel.UNLIMITED)
          api.mock<ChannelsTestApi>(remoteApiDescriptor()).echo(toServer, fromServer)
          launch {
            delay(10)
            fromServer.cancel()
          }
          assertFailsWith<CancellationException> {
            var i = 0
            while (true) {
              toServer.send(i++)
              delay(1)
            }
          }
          assertEquals(42, api.mock<TestApi>(remoteApiDescriptor()).answerToAnything(""))
        }
      }
    }
  }

  @Test
  fun `registering already closed channel`() {
    rpcTest {
      repeat(10) {
        mock().use { mock ->
          withFakeRpc(mock) { api ->
            val to = Channel<Int>(1)
            val from = Channel<Int>()

            to.send(1)
            to.close()

            api.mock<ChannelsTestApi>(remoteApiDescriptor()).echo(to, from)

            assertEquals(1, from.receive())
            assertFailsWith<ClosedReceiveChannelException> {
              from.receive()
            }
          }
        }
      }
    }
  }

  @Test
  fun `registering non-empty channel`() {
    rpcTest {
      repeat(100) { i ->
        mock().use { mock ->
          withFakeRpc(mock) { api ->
            val to = Channel<Int>(1)
            val from = Channel<Int>()

            to.send(i)
            api.mock<ChannelsTestApi>(remoteApiDescriptor()).echo(to, from)

            to.close()
            assertEquals(i, from.receive())
            assertFailsWith<ClosedReceiveChannelException> {
              from.receive()
            }
          }
        }
      }
    }
  }

  @Test
  fun testAbnormalChannelClosure() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          var i = 0
          val pongs = Channel<Int>()
          api.mock<TestApi>(remoteApiDescriptor()).ping(pongs, 100, true)

          try {
            pongs.consumeEach {
              assertEquals(++i, it)
            }
          }
          catch (e: RpcException) {
            assertEquals("Failure[java.lang.IllegalStateException: Asked to fail", e.failure.message().lines().first())
            return@withFakeRpc
          }

          fail("Expecting call to fail() to fail with RpcException")
        }
      }
    }
  }

  @Test
  fun `passing exceptions and throwables in channels between client and server`() {
    rpcTest {
      mock().use { mock ->
        withFakeRpc(mock) { api ->
          val to = Channel<Int>()
          val from = Channel<Int>()

          api.mock<ChannelsTestApi>(remoteApiDescriptor()).channelWithThrowable("test", to, from)
          to.close(Throwable("test"))
          assertRpcExceptionStartsWith(
            expectedMessage = "Remote channel <fleet.rpc.test.RpcChannelsTest.ChannelsTestApi") {
            from.receive()
          }
        }
      }
    }
  }

  @Test
  fun `canceling existing channels when client is terminated`() =
    rpcTest {
      val to = Channel<Int>()
      val from = Channel<Int>()
      withRealRpcClient { mock, _ ->
        mock.mock<ChannelsTestApi>(remoteApiDescriptor()).echo(to, from)
        to.send(1)

        // wait until we receive the answer from the server
        while (from.isEmpty) {
          delay(10)
        }
      }

      // Can't guarantee that the fist #send and #receive will fail immediately due to the async nature of RequestQueue and channel processing.
      //>>>>>
      assertFailsWith<CancellationException> {
        while (true) to.send(2)
      }
      assertFailsWith<Throwable> {
        // The channel should be marked as closed after first call, and fail on the second
        assertEquals(1, from.receive())
        from.receive()
      }
      //<<<<
    }

  @Test
  fun `test tunnel from server to client`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val connection = Channel<Socket<ByteArray>>()
      proxy.tunnelFromServerToClient(connection)
      while (connection.isEmpty) {
        delay(10)
      }
      val request = "Hello world".toByteArray()
      connection.consumeEach { socket ->
        socket.sender.send(request)
        assertEquals(String(request, StandardCharsets.UTF_8), String(socket.receiver.receive(), StandardCharsets.UTF_8))
      }
    }
  }

  @Test
  fun `test tunnel from client to server`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val connection = Channel<Socket<ByteArray>>()
      proxy.tunnelFromClientToServer(connection)

      val connections = listOf(Connection<ByteArray>(), Connection(), Connection())
      connections.forEach { connection.send(it.remoteSocket) }

      val request = "Hello world".toByteArray()
      for (socket in connections.map { it.localSocket }) {
        socket.sender.send(request)
        assertEquals(String(request, StandardCharsets.UTF_8), String(socket.receiver.receive(), StandardCharsets.UTF_8))
        socket.sender.close()
      }
      connection.close()
    }
  }

  @Test
  fun `send send channel`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val connection = Channel<SendChannel<String>>()
      val sendSend = async { proxy.sendSendChannel(connection) }
      val receive = connection.receive()
      receive.send("123")
      assertEquals("123", sendSend.await())
    }
  }

  @Test
  fun `send receive channel`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val connection = Channel<ReceiveChannel<String>>()
      proxy.sendReceiveChannel(connection)
      val receive = connection.receive()
      assertEquals("123", receive.receive())
    }
  }

  @Test
  fun `pass nullable channel`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      assertEquals(null, proxy.passNullableChannel(null))
      assertEquals("abc", proxy.passNullableChannel(flowOf("a", "b", "c").produceIn(this)))
    }
  }

  @Test
  fun `register same send channel twice`() =
    rpcTest {
      withRealRpcClient { mock, _ ->
        val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
        run {
          val (send, receive) = channels<Int>()
          waiting("failure on double use") {
            assertFails {
              proxy.twoSendChannels(send, send)
              receive.receive()
              receive.receive()
            }
          }
        }
        run {
          val (brokenSend, brokenReceive) = channels<Int>()
          // only one handler can be attached to a channel, but rpc client uses invokeOnClose internally
          brokenSend.invokeOnClose { }
          val (send, receive) = channels<Int>()
          proxy.echo(receive, brokenSend)
          waiting("failure on brokenSend") {
            assertFails {
              brokenReceive.receive()
            }
          }
          waiting("failure propagated to send channel") {
            assertFails {
              (0..1000).forEach {
                send.send(it)
              }
            }
          }
        }
        // check that rpc client is alive and well
        waiting("checking that rpc client is alive and well") {
          val channel = waiting("getting a channel") {
            proxy.returnChannel(0, 10)
          }
          assertEquals((0..10).toList(), channel.consumeAsFlow().toList())
        }
      }
    }

  @Test
  fun `receive send channel`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val connection = Channel<SendChannel<String>>()
      val innerChannel = Channel<String>()
      proxy.receiveSendChannel(connection)
      connection.send(innerChannel)
      assertEquals("123", innerChannel.receive())
    }
  }

  @Test
  fun `receive receive channel`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val connection = Channel<ReceiveChannel<String>>()
      val innerChannel = Channel<String>()
      val call = async { proxy.receiveReceiveChannel(connection) }
      connection.send(innerChannel)
      innerChannel.send("123")
      assertEquals("123", call.await())
    }
  }

  @Test
  fun `redirect sockets`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val connection = Connection<String>()

      val sendThenReceive = async { proxy.sendThenReceive("123", connection.localSocket) }
      val receiveThenSend = async { proxy.receiveThenSend(connection.remoteSocket) }
      assertEquals("123", sendThenReceive.await())
      receiveThenSend.await()
    }
  }

  @Test
  fun `pump 1000 messages to check pause and resume`() = rpcTest {
    val test_size = 1000
    assertTrue(PrefetchStrategy.STREAM_BURST_SIZE < test_size)

    val expected = (0 until test_size).toList()
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val to = Channel<Int>()
      val from = Channel<Int>()
      proxy.echo(to, from)
      launch {
        for (e in expected) {
          to.send(e)
        }
        to.close()
      }
      val received = mutableListOf<Int>()
      from.consumeEach { i ->
        received.add(i)
      }

      assertEquals(expected.size, received.size, "Missing ${expected.toSet().subtract(received.toSet())}")
      assertEquals(expected, received)
    }
  }

  @Test
  fun `slow consumer makes producer deal with it`() = rpcTest {
    val test_size = 1000
    assertTrue(PrefetchStrategy.STREAM_BURST_SIZE < test_size)

    val expected = (0 until test_size).toList()
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val to = Channel<Int>()
      val from = Channel<Int>()
      proxy.echo(to, from)

      val (blocked, consumed) = run {
        for (e in expected) {
          // we need to give rpc coroutine serving this channel some time to try to send message to remote, this can be either timeout or some buffer, does not matter
          withTimeoutOrNull(1000) { to.send(e) } ?: return@run true to e
        }
        false to expected.size
      }
      assertTrue(blocked, "All our messages were consumed but we should have been stopped by backpressure")
      assertTrue(consumed >= PrefetchStrategy.STREAM_BURST_SIZE, "Stream must accept at least initial burst, consumed: $consumed")
    }
  }

  @Test
  fun `return channel`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      val result = proxy.returnChannel(1, 10).toList()
      assertEquals((1..10).toList(), result)
    }
  }

  // Fetching from a returned stream used to take two roundtrips: the producer stayed suspended until the consumer
  // sent a StreamNext, and only then started emitting. The client now pre-seeds the producer with its prefetch
  // budget via CallRequest.streamBudget, so the first batch is delivered right after the result. This test pins that
  // down deterministically: the returned channel emits fewer elements than the pre-seeded budget, so the whole stream
  // must be delivered without the client ever sending a single StreamNext.
  @Test
  fun `returned channel is delivered without a StreamNext roundtrip`() = rpcTest {
    mock().use { services ->
      val streamNextCount = AtomicInteger(0)
      withFakeRpc(
        services,
        onClientMessage = { rpc -> if (rpc is RpcMessage.StreamNext) streamNextCount.incrementAndGet() },
      ) { api ->
        val proxy = api.mock<ChannelsTestApi>(remoteApiDescriptor())
        // 10 elements is well below the default prefetch budget (STREAM_BURST_SIZE), so no refill is ever needed
        val elementCount = 10

        val received = waiting("collecting stream") {
          proxy.returnChannel(1, elementCount).toList()
        }
        assertEquals((1..elementCount).toList(), received)
        assertEquals(
          0, streamNextCount.get(),
          "the returned channel must be delivered from the pre-seeded budget, without a StreamNext roundtrip",
        )
      }
    }
  }

  @Test
  fun `cancellationException thrown by the producer should close the channel with ProducerIsCancelled`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      assertFailsWith<RemoteIsCancelledException> {
        proxy.producerIsCancelled().collect { }
      }
    }
  }

  @Test
  fun `stress test cancellation`() = rpcTest {
    // the call will spawn a coroutine that holds a mutex
    // this coroutine should not leak when we cancel the job
    withRealRpcClient { mock, _ ->
      val proxy = mock.mock<ChannelsTestApi>(remoteApiDescriptor())
      // make the list sufficiently large to suspend even if there is a buffer
      val sampleSize = 1024

      repeat(100) {
        coroutineScope {
          val job = launch {
            val debugToken = UID.random()
            logger.info { "streamingUnderLock $debugToken" }
            try {
              proxy.streamingUnderLock(debugToken, 0, sampleSize).consume {
                logger.info { "consume $debugToken" }
                assertEquals(sampleSize, this.consumeAsFlow().last())
              }
            }
            finally {
              logger.info { "exit $debugToken" }
            }
          }
          randomDelay(10)
          job.cancelAndJoin()
        }
      }
      // final call to see that the mutex is not locked
      assertEquals(sampleSize, proxy.streamingUnderLock(UID.fromString("FINAL_CALL"), 0, sampleSize).consumeAsFlow().last())
    }
  }
}