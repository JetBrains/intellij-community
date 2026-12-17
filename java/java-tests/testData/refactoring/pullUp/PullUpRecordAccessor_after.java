interface LocMessage {
    String label();
}

record PlainMessage(String label) implements LocMessage {}
