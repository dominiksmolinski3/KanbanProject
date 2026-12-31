package pl.myproject.kanbanproject2.messaging;

import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;

import java.util.Arrays;

/** The MLS cipher suites a group can use, weakest first: a conversation only ever moves to a later one. */
public enum MlsSuite {

    X25519(0x0001),
    X25519_ML_KEM_768(0x0010);

    private final int id;

    MlsSuite(int id) {
        this.id = id;
    }

    public int id() {
        return id;
    }

    /** A client from before suites were recorded sends none. */
    public static MlsSuite of(Integer id) {
        if (id == null) {
            return X25519;
        }
        return Arrays.stream(values())
                .filter(suite -> suite.id == id)
                .findFirst()
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.INVALID_CONVERSATION_REQUEST,
                        "Unknown cipher suite"));
    }
}
