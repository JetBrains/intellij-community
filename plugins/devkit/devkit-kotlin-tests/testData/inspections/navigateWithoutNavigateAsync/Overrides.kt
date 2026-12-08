import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.platform.ide.navigation.AsyncNavigatable
import com.intellij.pom.StatePreservingNavigatable

open class BlockingDescriptor : OpenFileDescriptor() {
  override fun <warning descr="Implement 'AsyncNavigatable': with this override only, 'requestNavigate(boolean)' waits for the editors on the EDT">navigate</warning>(requestFocus: Boolean) {
    super.navigate(requestFocus)
  }
}

class SubclassOfBlockingDescriptor : BlockingDescriptor() {
  override fun <warning descr="Implement 'AsyncNavigatable': with this override only, 'requestNavigate(boolean)' waits for the editors on the EDT">navigate</warning>(requestFocus: Boolean) {
  }
}

open class AsyncDescriptor : OpenFileDescriptor(), AsyncNavigatable {
  override fun navigate(requestFocus: Boolean) {
    super.navigate(requestFocus)
  }

  override suspend fun navigateAsync(options: Any) {
  }
}

class AsyncDescriptorWithBaseNavigate : OpenFileDescriptor(), AsyncNavigatable {
  override suspend fun navigateAsync(options: Any) {
  }
}

class SubclassWithInheritedAsync : AsyncDescriptor() {
  override fun <warning descr="Override 'navigateAsync': the platform calls 'navigateAsync' of the superclass, which skips this override or runs it on the EDT">navigate</warning>(requestFocus: Boolean) {
  }
}

class SubclassWithOwnAsync : AsyncDescriptor() {
  override fun navigate(requestFocus: Boolean) {
  }

  override suspend fun navigateAsync(options: Any) {
  }
}

open class AsyncNode : AsyncNavigatable, StatePreservingNavigatable {
  open fun navigate(requestFocus: Boolean) {
  }

  override fun navigate(requestFocus: Boolean, preserveState: Boolean) {
  }

  override suspend fun navigateAsync(options: Any) {
  }
}

class NodeWithInheritedAsync : AsyncNode() {
  override fun <warning descr="Override 'navigateAsync': the platform calls 'navigateAsync' of the superclass, which skips this override or runs it on the EDT">navigate</warning>(requestFocus: Boolean, preserveState: Boolean) {
  }
}

class NodeWithOwnAsync : AsyncNode() {
  override fun navigate(requestFocus: Boolean, preserveState: Boolean) {
  }

  override suspend fun navigateAsync(options: Any) {
  }
}

class AsyncDescriptorWithOverload : AsyncDescriptor() {
  fun navigate(requestFocus: Boolean, preserveState: Boolean) {
  }
}

class DescriptorWithOverload : OpenFileDescriptor() {
  fun navigate() {
  }
}

class NotDescriptor {
  fun navigate(requestFocus: Boolean) {
  }
}

val anonymous = object : OpenFileDescriptor() {
  override fun <warning descr="Implement 'AsyncNavigatable': with this override only, 'requestNavigate(boolean)' waits for the editors on the EDT">navigate</warning>(requestFocus: Boolean) {
  }
}
