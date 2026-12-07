package fleet.rpc.test

import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.core.RpcException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resumeWithException
import kotlin.reflect.KClass
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

internal inline fun assertRpcExceptionStartsWith(expectedMessage: String, block: () -> Unit) {
  assertExceptionStartsWith(RpcException::class, expectedMessage, block)
}

internal inline fun <T : Throwable> assertExceptionStartsWith(expectedClass: KClass<T>, expectedMessage: String, block: () -> Unit) {
  val e = assertFailsWith(expectedClass, block)

  val message = e.message!!
  assertTrue(message.startsWith(expectedMessage),
             "Expected to start with <$expectedMessage>, actual: <$message>")
}

@Rpc
interface TestApi : RemoteApi<Unit> {
  suspend fun answerToAnything(arg: String): Int
  suspend fun ping(pongs: SendChannel<Int>, n: Int, fail: Boolean = false)
  suspend fun setState(t: Int): Int
  suspend fun getState(): Int
  suspend fun throwsIllegalArgument(message: String)
  suspend fun throwsThrowable(message: String)
  suspend fun throwsUNSTOPPABLEThrowable(message: String)
  suspend fun throwsCancellationException()
  suspend fun nullable(v: Int?): Int?
  suspend fun nullableList(v: List<Int>?): List<Int>?
  suspend fun delayForever(flag: SendChannel<Boolean>)
  suspend fun bytes(byteArray: ByteArray)
  suspend fun nullableBytes(byteArray: ByteArray?)
  suspend fun getNInts(n: Int): Flow<Int>
  suspend fun getNIntsBatched(n: Int): Flow<List<Int>>
  suspend fun tailCall()
}

class TestApiImpl(val coroutineScope: CoroutineScope) : TestApi {
  var state: Int = 0
  override suspend fun setState(t: Int): Int {
    val old = state
    state = t
    return old
  }

  override suspend fun getState(): Int {
    return state
  }

  override suspend fun answerToAnything(arg: String): Int {
    return 42
  }

  override suspend fun ping(pongs: SendChannel<Int>, n: Int, fail: Boolean) {
    coroutineScope.launch {
      for (i in 1..n) pongs.send(i)
      if (fail) {
        pongs.close(IllegalStateException("Asked to fail"))
      }
      else {
        pongs.close()
      }
    }
  }

  override suspend fun throwsIllegalArgument(message: String) {
    error(message)
  }

  override suspend fun throwsThrowable(message: String) {
    throw Throwable(message)
  }

  override suspend fun throwsUNSTOPPABLEThrowable(message: String) {
    suspendCancellableCoroutine<Unit> { continuation ->
      Thread {
        continuation.resumeWithException(Throwable(message))
      }.start()
    }
  }

  override suspend fun throwsCancellationException() {
    throw CancellationException("throwsCancellationException")
  }

  override suspend fun nullable(v: Int?): Int? {
    return v
  }

  override suspend fun nullableList(v: List<Int>?): List<Int>? {
    return v
  }

  override suspend fun delayForever(flag: SendChannel<Boolean>) {
    flag.send(true)
    delay(Int.MAX_VALUE.toLong())
  }

  override suspend fun bytes(byteArray: ByteArray) {
  }

  override suspend fun nullableBytes(byteArray: ByteArray?) {
  }

  override suspend fun getNInts(n: Int): Flow<Int> {
    return flow {
      (1..n).forEach {
        emit(it)
      }
    }
  }

  override suspend fun getNIntsBatched(n: Int): Flow<List<Int>> {
    return flow {
      (1..n).chunked(1000).forEach {
        emit(it)
      }
    }
  }

  override suspend fun tailCall() {
    notAUnitFunction()
  }
}

@OptIn(DelicateCoroutinesApi::class)
suspend fun notAUnitFunction(): String {
  return suspendCancellableCoroutine { cc ->
    GlobalScope.launch {
      cc.resumeWith(Result.success("Not a unit"))
    }
  }
}
