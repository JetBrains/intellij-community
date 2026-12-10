package fleet.rpc.test

import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlin.test.Test

class RpcStressTest {

  data class TestCall(
    val callEntered: Deferred<Boolean>,
    val job: Job)

  data class TestChannels(
    val sendJob: Job,
    val receiveJob: Job,
    val atLeast50Sent: CompletableDeferred<Boolean>)

  @Test
  fun `stress test with multiple simultaneous requests and streams`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val api = mock.mock<TestApi>(remoteApiDescriptor())

      val times = 20

      // bulk-start rpc calls
      val calls = launchRpcCalls(api, times)

      // bulk-start rpc channels
      val channels = launchRpcChannels(mock.mock(remoteApiDescriptor()), times)

      // wait for everything to be up and running
      awaitAll(*calls.map { it.callEntered }.toTypedArray())
      awaitAll(*channels.map { it.atLeast50Sent }.toTypedArray())

      // bulk-cancel ongoing calls
      calls.forEach { it.job.cancel() }
      joinAll(*calls.map { it.job }.toTypedArray())

      // bulk-cancel ongoing streams
      channels.forEach { it.sendJob.cancel() }
      joinAll(*channels.map { it.sendJob }.toTypedArray())
      joinAll(*channels.map { it.receiveJob }.toTypedArray())

      // make sure nothing sticks in the machinery after everything is finished
    }
  }

  @Test
  fun `stress test short-live streams closed by server`() = rpcTest {
    withRealRpcClient { mock, _ ->
      val api = mock.mock<TestApi>(remoteApiDescriptor())

      val times = 100

      val channels = mutableListOf<Deferred<Boolean>>()
      repeat(times) {
        val fromServer = Channel<Int>()
        val finished = CompletableDeferred<Boolean>()
        launch {
          api.ping(fromServer, 10, false)
          fromServer.consumeEach { }
          finished.complete(true)
        }
        channels += finished
      }

      // wait for everything to be up and running
      awaitAll(*channels.map { it }.toTypedArray())

      // make sure nothing sticks in the machinery after everything is finished
    }
  }

  private fun CoroutineScope.launchRpcCalls(api: TestApi, numberOfCalls: Int): MutableList<TestCall> {
    val calls = mutableListOf<TestCall>()
    repeat(numberOfCalls) {
      val flag = Channel<Boolean>()
      val callJob = launch { api.delayForever(flag) }

      // wait for call to enter on server
      val callEntered = CompletableDeferred<Boolean>()
      launch {
        try {
          callEntered.complete(flag.receive())
        }
        catch (e: Throwable) {
          callEntered.completeExceptionally(e)
        }
        flag.close()
      }

      calls += TestCall(callEntered, callJob)
    }
    return calls
  }

  private fun CoroutineScope.launchRpcChannels(api: RpcChannelsTest.ChannelsTestApi, numberOfStreams: Int): MutableList<TestChannels> {
    val channels = mutableListOf<TestChannels>()
    repeat(numberOfStreams) {
      val toServer = Channel<Int>()
      val fromServer = Channel<Int>()
      val atLeast50Sent = CompletableDeferred<Boolean>()
      val sendJob = launch {
        api.echo(toServer, fromServer)
        try {
          while (true) {
            toServer.send(1)
            delay(1)
          }
        }
        finally {
          toServer.close()
        }
      }
      val receiveJob = launch {
        try {
          try {
            var counter = 0
            fromServer.consumeEach {
              counter++
              if (counter == numberOfStreams) {
                atLeast50Sent.complete(true)
              }
            }
          }
          finally {
            fromServer.close()
          }
        }
        catch (e: Throwable) {
          atLeast50Sent.completeExceptionally(e)
        }
      }
      channels += TestChannels(sendJob, receiveJob, atLeast50Sent)
    }
    return channels
  }

}
