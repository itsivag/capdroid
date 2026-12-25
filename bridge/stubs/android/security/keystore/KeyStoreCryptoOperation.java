package android.security.keystore;

/** Android's own, which its public API leaves out. Only to compile Keys against: it does not go into bridge.jar. */
public interface KeyStoreCryptoOperation { long getOperationHandle(); }
