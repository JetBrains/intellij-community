import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.platform.ide.navigation.AsyncNavigatable;
import com.intellij.pom.StatePreservingNavigatable;

class BlockingDescriptor extends OpenFileDescriptor {
  @Override
  public void <warning descr="Move the code of this override to the caller: 'requestNavigate(boolean)' calls the override on the EDT, causing unnecessary delay">navigate</warning>(boolean requestFocus) {
    super.navigate(requestFocus);
  }
}

class AsyncDescriptor extends OpenFileDescriptor implements AsyncNavigatable {
  @Override
  public void navigate(boolean requestFocus) {
    super.navigate(requestFocus);
  }

  @Override
  public Object navigateAsync(Object options, Object continuation) {
    return null;
  }
}

class AsyncDescriptorWithBaseNavigate extends OpenFileDescriptor implements AsyncNavigatable {
  @Override
  public Object navigateAsync(Object options, Object continuation) {
    return null;
  }
}

class SubclassWithInheritedAsync extends AsyncDescriptor {
  @Override
  public void <warning descr="Override 'navigateAsync': the platform calls 'navigateAsync' of the superclass, which skips this override or runs it on the EDT">navigate</warning>(boolean requestFocus) {
  }
}

class SubclassWithOwnAsync extends AsyncDescriptor {
  @Override
  public void navigate(boolean requestFocus) {
  }

  @Override
  public Object navigateAsync(Object options, Object continuation) {
    return null;
  }
}

class AsyncNode implements AsyncNavigatable, StatePreservingNavigatable {
  public void navigate(boolean requestFocus) {
  }

  @Override
  public void navigate(boolean requestFocus, boolean preserveState) {
  }

  @Override
  public Object navigateAsync(Object options, Object continuation) {
    return null;
  }
}

class NodeWithInheritedAsync extends AsyncNode {
  @Override
  public void <warning descr="Override 'navigateAsync': the platform calls 'navigateAsync' of the superclass, which skips this override or runs it on the EDT">navigate</warning>(boolean requestFocus, boolean preserveState) {
  }
}

class NodeWithOwnAsync extends AsyncNode {
  @Override
  public void navigate(boolean requestFocus, boolean preserveState) {
  }

  @Override
  public Object navigateAsync(Object options, Object continuation) {
    return null;
  }
}

class AsyncDescriptorWithOverload extends AsyncDescriptor {
  public void navigate(boolean requestFocus, boolean preserveState) {
  }
}

class DescriptorWithOverload extends OpenFileDescriptor {
  public void navigate() {
  }
}

class NotDescriptor {
  public void navigate(boolean requestFocus) {
  }
}

class Holder {
  OpenFileDescriptor anonymous = new OpenFileDescriptor() {
    @Override
    public void <warning descr="Move the code of this override to the caller: 'requestNavigate(boolean)' calls the override on the EDT, causing unnecessary delay">navigate</warning>(boolean requestFocus) {
    }
  };
}
