package dev.apkbox.bridge;

import android.os.IBinder;
import android.os.SystemClock;
import android.security.keystore.KeyStoreCryptoOperation;
import android.security.keystore.UserNotAuthenticatedException;
import java.nio.ByteBuffer;
import java.security.AlgorithmParameters;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.InvalidParameterException;
import java.security.Key;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.ProviderException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.SignatureException;
import java.security.SignatureSpi;
import java.security.spec.AlgorithmParameterSpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.BadPaddingException;
import javax.crypto.CipherSpi;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.KeyAgreementSpi;
import javax.crypto.MacSpi;
import javax.crypto.SecretKey;

/**
 * Keys that need the user (setUserAuthenticationRequired). apksim keeps that wish with the key and uses the key anyway. These
 * stand in front of its ciphers, signatures, MACs and key agreements, and do as Android's: such a key works for some seconds
 * after the user passed the prompt, or for the one operation that was given to the prompt as its CryptoObject.
 */
final class Keys {
    private static final Set<Long> open = new HashSet<>();              // operations the user allowed
    private static final long[] passed = {-1, -1};                      // when, by the screen lock and by the finger
    private static final SecureRandom random = new SecureRandom();

    static void install() {
        wrap("AndroidKeyStoreBCWorkaround", "Cipher", "Mac", "Signature");
        wrap("AndroidKeyStore", "KeyAgreement");
    }

    static void passed(int how, long operation) {
        long now = SystemClock.elapsedRealtime();
        synchronized (Keys.class) {
            passed[how - 1] = now;
            if (operation != 0) open.add(operation);
        }
        tell(how, operation, now);
    }

    /** CapDroid's engine has Android's own keys. As on a phone, its keystore learns from a token which operation the user passed for. */
    private static void tell(int how, long operation, long now) {
        IBinder keystore = (IBinder) Hidden.run(Hidden.type("android.os.ServiceManager"), "getService", "android.security.authorization");
        if (keystore == null) return;   // apksim
        Class<?> type = Hidden.type("android.hardware.security.keymint.HardwareAuthToken"), clock = Hidden.type("android.hardware.security.secureclock.Timestamp");
        Object token = Hidden.make(type), time = Hidden.make(clock);
        Hidden.set(clock, "milliSeconds", time, now);
        Hidden.set(type, "challenge", token, operation);
        Hidden.set(type, "authenticatorType", token, how);      // HardwareAuthenticatorType has the same numbers
        Hidden.set(type, "timestamp", token, time);
        Hidden.set(type, "mac", token, new byte[0]);
        Hidden.run(Hidden.run(Hidden.type("android.security.authorization.IKeystoreAuthorization$Stub"), "asInterface", keystore), "addAuthToken", token);
    }

    /** When the user last passed one of these, or -1. */
    static synchronized long last(boolean lock, boolean finger) { return Math.max(lock ? passed[0] : -1, finger ? passed[1] : -1); }

    private static void wrap(String name, String... types) {
        Provider provider = Security.getProvider(name);
        if (provider == null) throw new IllegalStateException("there is no " + name);
        for (Provider.Service each : new ArrayList<>(provider.getServices())) {
            if (!java.util.Arrays.asList(types).contains(each.getType())) continue;
            Hidden.call(Provider.class, "putService", provider, new Class<?>[] {Provider.Service.class}, new Front(provider, each));
        }
    }

    private static final class Front extends Provider.Service {
        private final Provider.Service own;

        Front(Provider provider, Provider.Service own) {
            super(provider, own.getType(), own.getAlgorithm(), own.getClassName(), aliases(own), attributes(own));
            this.own = own;
        }

        private static List<String> aliases(Provider.Service of) {
            List<String> all = new ArrayList<>();
            for (Object each : (List<?>) Hidden.run(of, "getAliases")) all.add((String) each);
            return all;
        }

        private static Map<String, String> attributes(Provider.Service of) {
            Map<String, String> all = new HashMap<>();
            for (Map.Entry<?, ?> each : ((Map<?, ?>) Hidden.get(Provider.Service.class, "attributes", of)).entrySet()) all.put(each.getKey().toString(), (String) each.getValue());
            return all;
        }

        @Override public Object newInstance(Object parameter) throws NoSuchAlgorithmException {
            Object spi = own.newInstance(parameter);
            switch (getType()) {
                case "Cipher": return new Cipher(spi);
                case "Mac": return new Mac(spi);
                case "Signature": return new Signature(spi);
                default: return new Agreement(spi);
            }
        }

        @Override public boolean supportsParameter(Object parameter) throws InvalidParameterException { return own.supportsParameter(parameter); }
    }

    /** What a key asks for, and whether that has happened. */
    private static final class Lock {
        private boolean each;   // every use needs the user
        private long id;

        /** Before the key is used. Fails if the user had to pass before that, and has not. */
        void take(Key key) throws InvalidKeyException {
            each = false;
            forget();
            if (!(key instanceof PrivateKey || key instanceof SecretKey) || !Hidden.of(key, "com.droidsim.")) return;
            Object wish = Hidden.run(key, "meta");
            if (wish == null || !(Boolean) wish("userAuthRequired", wish)) return;
            int seconds = (Integer) wish("userAuthDurationSeconds", wish), by = (Integer) wish("userAuthType", wish); // 1 the screen lock, 2 a strong sensor; 0 is what 2 is
            if (seconds > 0) {
                long last = last((by & 1) != 0, by == 0 || (by & 2) != 0);
                if (last < 0 || SystemClock.elapsedRealtime() - last > seconds * 1000L) throw new UserNotAuthenticatedException("User not authenticated");
                return;
            }
            each = true;
            again();
        }

        private static Object wish(String field, Object of) { return Hidden.get(of.getClass(), field, of); }

        /** The next operation with the same key, which needs the user again. */
        void again() {
            forget();
            if (each) while (id == 0) id = random.nextLong();
        }

        /** What the prompt gets: ours, or that of the engine's keystore, which looks after its keys itself. */
        long operation(Object own) { return id != 0 || !(own instanceof KeyStoreCryptoOperation) ? id : ((KeyStoreCryptoOperation) own).getOperationHandle(); }

        private void forget() {
            synchronized (Keys.class) {
                open.remove(id);
            }
            id = 0;
        }

        /** Null if it may go on, or Android's error. */
        Exception closed() {
            synchronized (Keys.class) {
                if (!each || open.contains(id)) return null;
            }
            return (Exception) Hidden.make(android.security.KeyStoreException.class, -26, "Key user not authenticated"); // KEY_USER_NOT_AUTHENTICATED
        }

        void check() { if (closed() != null) throw new ProviderException("Keystore operation failed", closed()); }
    }

    private static final Class<?>[] NONE = {}, BYTES = {byte[].class, int.class, int.class}, INTO = {byte[].class, int.class, int.class, byte[].class, int.class};

    public static final class Cipher extends CipherSpi implements KeyStoreCryptoOperation {
        private final Object own;
        private final Lock lock = new Lock();
        Cipher(Object own) { this.own = own; }
        @Override public long getOperationHandle() { return lock.operation(own); }
        private Object own(String name, Class<?>[] types, Object... args) { return Hidden.call(CipherSpi.class, name, own, types, args); }

        private void check() throws IllegalBlockSizeException {
            Exception closed = lock.closed();
            if (closed != null) throw (IllegalBlockSizeException) new IllegalBlockSizeException().initCause(closed);
        }

        @Override protected void engineSetMode(String mode) { own("engineSetMode", new Class<?>[] {String.class}, mode); }
        @Override protected void engineSetPadding(String padding) { own("engineSetPadding", new Class<?>[] {String.class}, padding); }
        @Override protected int engineGetBlockSize() { return (Integer) own("engineGetBlockSize", NONE); }
        @Override protected int engineGetOutputSize(int n) { return (Integer) own("engineGetOutputSize", new Class<?>[] {int.class}, n); }
        @Override protected byte[] engineGetIV() { return (byte[]) own("engineGetIV", NONE); }
        @Override protected AlgorithmParameters engineGetParameters() { return (AlgorithmParameters) own("engineGetParameters", NONE); }
        @Override protected int engineGetKeySize(Key key) throws InvalidKeyException { return (Integer) own("engineGetKeySize", new Class<?>[] {Key.class}, key); }

        @Override protected void engineInit(int mode, Key key, SecureRandom random) throws InvalidKeyException {
            lock.take(key);
            own("engineInit", new Class<?>[] {int.class, Key.class, SecureRandom.class}, mode, key, random);
        }
        @Override protected void engineInit(int mode, Key key, AlgorithmParameterSpec spec, SecureRandom random) throws InvalidKeyException, InvalidAlgorithmParameterException {
            lock.take(key);
            own("engineInit", new Class<?>[] {int.class, Key.class, AlgorithmParameterSpec.class, SecureRandom.class}, mode, key, spec, random);
        }
        @Override protected void engineInit(int mode, Key key, AlgorithmParameters spec, SecureRandom random) throws InvalidKeyException, InvalidAlgorithmParameterException {
            lock.take(key);
            own("engineInit", new Class<?>[] {int.class, Key.class, AlgorithmParameters.class, SecureRandom.class}, mode, key, spec, random);
        }

        // As Android's, an update says nothing yet, and the end fails.
        @Override protected byte[] engineUpdate(byte[] in, int at, int n) { return lock.closed() != null ? null : (byte[]) own("engineUpdate", BYTES, in, at, n); }
        @Override protected int engineUpdate(byte[] in, int at, int n, byte[] out, int to) { return lock.closed() != null ? 0 : (Integer) own("engineUpdate", INTO, in, at, n, out, to); }
        @Override protected void engineUpdateAAD(byte[] in, int at, int n) { if (lock.closed() == null) own("engineUpdateAAD", BYTES, in, at, n); }
        @Override protected void engineUpdateAAD(ByteBuffer in) { if (lock.closed() == null) own("engineUpdateAAD", new Class<?>[] {ByteBuffer.class}, in); }
        @Override protected byte[] engineDoFinal(byte[] in, int at, int n) throws IllegalBlockSizeException, BadPaddingException {
            check();
            byte[] out = (byte[]) own("engineDoFinal", BYTES, in, at, n);
            lock.again();
            return out;
        }
        @Override protected int engineDoFinal(byte[] in, int at, int n, byte[] out, int to) throws IllegalBlockSizeException, BadPaddingException {
            check();
            int size = (Integer) own("engineDoFinal", INTO, in, at, n, out, to);
            lock.again();
            return size;
        }
        @Override protected byte[] engineWrap(Key key) throws IllegalBlockSizeException, InvalidKeyException {
            check();
            byte[] out = (byte[]) own("engineWrap", new Class<?>[] {Key.class}, key);
            lock.again();
            return out;
        }
        @Override protected Key engineUnwrap(byte[] key, String algorithm, int type) throws InvalidKeyException, NoSuchAlgorithmException {
            if (lock.closed() != null) throw new InvalidKeyException("Failed to unwrap key", lock.closed());
            Key out = (Key) own("engineUnwrap", new Class<?>[] {byte[].class, String.class, int.class}, key, algorithm, type);
            lock.again();
            return out;
        }
    }

    public static final class Mac extends MacSpi implements KeyStoreCryptoOperation {
        private final Object own;
        private final Lock lock = new Lock();
        Mac(Object own) { this.own = own; }
        @Override public long getOperationHandle() { return lock.operation(own); }
        private Object own(String name, Class<?>[] types, Object... args) { return Hidden.call(MacSpi.class, name, own, types, args); }

        @Override protected int engineGetMacLength() { return (Integer) own("engineGetMacLength", NONE); }
        @Override protected void engineInit(Key key, AlgorithmParameterSpec spec) throws InvalidKeyException, InvalidAlgorithmParameterException {
            lock.take(key);
            own("engineInit", new Class<?>[] {Key.class, AlgorithmParameterSpec.class}, key, spec);
        }
        @Override protected void engineUpdate(byte in) { engineUpdate(new byte[] {in}, 0, 1); }
        @Override protected void engineUpdate(byte[] in, int at, int n) {
            lock.check();
            own("engineUpdate", BYTES, in, at, n);
        }
        @Override protected byte[] engineDoFinal() {
            lock.check();
            byte[] out = (byte[]) own("engineDoFinal", NONE);
            lock.again();
            return out;
        }
        @Override protected void engineReset() {
            own("engineReset", NONE);
            lock.again();
        }
    }

    public static final class Signature extends SignatureSpi implements KeyStoreCryptoOperation {
        private final Object own;
        private final Lock lock = new Lock();
        Signature(Object own) { this.own = own; }
        @Override public long getOperationHandle() { return lock.operation(own); }
        private Object own(String name, Class<?>[] types, Object... args) { return Hidden.call(SignatureSpi.class, name, own, types, args); }

        private void check() throws SignatureException { if (lock.closed() != null) throw new SignatureException(lock.closed()); }

        @Override protected void engineInitVerify(PublicKey key) throws InvalidKeyException {
            lock.take(key);
            own("engineInitVerify", new Class<?>[] {PublicKey.class}, key);
        }
        @Override protected void engineInitSign(PrivateKey key) throws InvalidKeyException {
            lock.take(key);
            own("engineInitSign", new Class<?>[] {PrivateKey.class}, key);
        }
        @Override protected void engineInitSign(PrivateKey key, SecureRandom random) throws InvalidKeyException {
            lock.take(key);
            own("engineInitSign", new Class<?>[] {PrivateKey.class, SecureRandom.class}, key, random);
        }
        @Override protected void engineUpdate(byte in) throws SignatureException { engineUpdate(new byte[] {in}, 0, 1); }
        @Override protected void engineUpdate(byte[] in, int at, int n) throws SignatureException {
            check();
            own("engineUpdate", BYTES, in, at, n);
        }
        @Override protected byte[] engineSign() throws SignatureException {
            check();
            byte[] out = (byte[]) own("engineSign", NONE);
            lock.again();
            return out;
        }
        @Override protected boolean engineVerify(byte[] signature) throws SignatureException { return (Boolean) own("engineVerify", new Class<?>[] {byte[].class}, signature); }
        @Override protected void engineSetParameter(AlgorithmParameterSpec spec) throws InvalidAlgorithmParameterException { own("engineSetParameter", new Class<?>[] {AlgorithmParameterSpec.class}, spec); }
        @Override protected AlgorithmParameters engineGetParameters() { return (AlgorithmParameters) own("engineGetParameters", NONE); }
        @SuppressWarnings("deprecation") @Override protected void engineSetParameter(String name, Object value) { own("engineSetParameter", new Class<?>[] {String.class, Object.class}, name, value); }
        @SuppressWarnings("deprecation") @Override protected Object engineGetParameter(String name) { return own("engineGetParameter", new Class<?>[] {String.class}, name); }
    }

    public static final class Agreement extends KeyAgreementSpi implements KeyStoreCryptoOperation {
        private final Object own;
        private final Lock lock = new Lock();
        Agreement(Object own) { this.own = own; }
        @Override public long getOperationHandle() { return lock.operation(own); }
        private Object own(String name, Class<?>[] types, Object... args) { return Hidden.call(KeyAgreementSpi.class, name, own, types, args); }

        @Override protected void engineInit(Key key, SecureRandom random) throws InvalidKeyException {
            lock.take(key);
            own("engineInit", new Class<?>[] {Key.class, SecureRandom.class}, key, random);
        }
        @Override protected void engineInit(Key key, AlgorithmParameterSpec spec, SecureRandom random) throws InvalidKeyException, InvalidAlgorithmParameterException {
            lock.take(key);
            own("engineInit", new Class<?>[] {Key.class, AlgorithmParameterSpec.class, SecureRandom.class}, key, spec, random);
        }
        @Override protected Key engineDoPhase(Key key, boolean last) throws InvalidKeyException { return (Key) own("engineDoPhase", new Class<?>[] {Key.class, boolean.class}, key, last); }
        @Override protected byte[] engineGenerateSecret() {
            lock.check();
            byte[] out = (byte[]) own("engineGenerateSecret", NONE);
            lock.again();
            return out;
        }
        @Override protected int engineGenerateSecret(byte[] out, int at) {
            lock.check();
            int n = (Integer) own("engineGenerateSecret", new Class<?>[] {byte[].class, int.class}, out, at);
            lock.again();
            return n;
        }
        @Override protected SecretKey engineGenerateSecret(String algorithm) {
            lock.check();
            SecretKey out = (SecretKey) own("engineGenerateSecret", new Class<?>[] {String.class}, algorithm);
            lock.again();
            return out;
        }
    }
}
