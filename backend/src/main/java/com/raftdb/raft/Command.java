package com.raftdb.raft;

/**
 * One change to the key-value state machine.
 * PUT needs a key and a value. DELETE needs only a key.
 * NOOP changes nothing. A new leader adds one NOOP entry for its term,
 * so entries from older terms can commit without a client write.
 */
public record Command(Type type, String key, String value) {

    public enum Type {
        PUT,
        DELETE,
        NOOP
    }

    public Command {
        if (type == null) {
            throw new IllegalArgumentException("Command type is required");
        }
        if (type == Type.NOOP) {
            if (key != null || value != null) {
                throw new IllegalArgumentException("NOOP must not have a key or a value");
            }
        } else {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("Command key is required");
            }
            if (type == Type.PUT && value == null) {
                throw new IllegalArgumentException("PUT needs a value");
            }
        }
    }

    public static Command put(String key, String value) {
        return new Command(Type.PUT, key, value);
    }

    public static Command delete(String key) {
        return new Command(Type.DELETE, key, null);
    }

    public static Command noop() {
        return new Command(Type.NOOP, null, null);
    }
}
