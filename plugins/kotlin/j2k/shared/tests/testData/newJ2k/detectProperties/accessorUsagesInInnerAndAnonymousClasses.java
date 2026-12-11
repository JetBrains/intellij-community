import org.jetbrains.annotations.NotNull;

public class Test {
    private final @NotNull String myName;
    private int myState;

    public Test(@NotNull String name) {
        myName = name;
    }

    public @NotNull String getName() {
        return myName;
    }

    public boolean isEmpty() {
        return myName.isEmpty();
    }

    private int getState() {
        return myState;
    }

    private void setState(int state) {
        if (myState == state) return;
        myState = state;
        System.out.println(state);
    }

    private class Inner {
        void update() {
            if (getState() != 0 && !isEmpty()) {
                setState(0);
            }
            System.out.println(myName);
        }
    }

    public Callback createCallback() {
        return new Callback() {
            @Override
            public void call() {
                if (!isEmpty()) {
                    setState(getName().length());
                }
            }
        };
    }

    public static Test createNamed() {
        return new Test("named") {
            @Override
            public String toString() {
                return getName();
            }
        };
    }

    public abstract static class Callback {
        public abstract void call();
    }
}
