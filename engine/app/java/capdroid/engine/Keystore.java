package capdroid.engine;

import android.hardware.biometrics.IAuthService;
import android.hardware.security.keymint.HardwareAuthToken;
import android.hardware.security.keymint.KeyParameter;
import android.hardware.security.keymint.KeyParameterValue;
import android.hardware.security.keymint.SecurityLevel;
import android.hardware.security.keymint.Tag;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.ServiceSpecificException;
import android.os.SystemClock;
import android.security.authorization.IKeystoreAuthorization;
import android.security.keystore2.AndroidKeyStoreProvider;
import android.service.gatekeeper.IGateKeeperService;
import android.system.keystore2.Authorization;
import android.system.keystore2.CreateOperationResponse;
import android.system.keystore2.Domain;
import android.system.keystore2.IKeystoreOperation;
import android.system.keystore2.IKeystoreSecurityLevel;
import android.system.keystore2.IKeystoreService;
import android.system.keystore2.KeyDescriptor;
import android.system.keystore2.KeyEntryResponse;
import android.system.keystore2.KeyMetadata;
import android.system.keystore2.KeyParameters;
import android.system.keystore2.OperationChallenge;
import android.system.keystore2.ResponseCode;
import android.util.Log;
import com.android.org.bouncycastle.asn1.ASN1Encodable;
import com.android.org.bouncycastle.asn1.ASN1EncodableVector;
import com.android.org.bouncycastle.asn1.ASN1Enumerated;
import com.android.org.bouncycastle.asn1.ASN1Integer;
import com.android.org.bouncycastle.asn1.DEROctetString;
import com.android.org.bouncycastle.asn1.DERSequence;
import com.android.org.bouncycastle.asn1.DERSet;
import com.android.org.bouncycastle.asn1.DERTaggedObject;
import com.android.org.bouncycastle.x509.X509V3CertificateGenerator;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.AEADBadTagException;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import javax.security.auth.x500.X500Principal;

/**
 * Android's keystore daemon, in the app's own process: AndroidKeyStore's classes talk to it as on a phone. The keys are in files of the instance
 * that only the Mac's user can read, and nothing else protects them: they say that they are software keys. Keys that need the user work after
 * the prompt, which is CapDroid's bridge's: its "auth" service says when the user passed, and a token says for which operation.
 */
class Keystore {
    // KeyMint's numbers
    private static final int RSA = 1, EC = 3, AES = 32, HMAC = 128;
    private static final int ENCRYPT = 0, DECRYPT = 1, SIGN = 2, VERIFY = 3, AGREE = 6;
    private static final int ECB = 1, CBC = 2, CTR = 3, GCM = 32;
    private static final int PAD_NONE = 1, OAEP = 2, PSS = 3, PKCS1_ENCRYPT = 4, PKCS1_SIGN = 5, PKCS7 = 64;
    private static final String[] DIGEST = {"NONE", "MD5", "SHA1", "SHA224", "SHA256", "SHA384", "SHA512"};
    private static final String[] CURVE = {"secp224r1", "secp256r1", "secp384r1", "secp521r1"};
    private static final int UNSUPPORTED_ALGORITHM = -4, INCOMPATIBLE_PURPOSE = -3, INCOMPATIBLE_BLOCK_MODE = -8, INCOMPATIBLE_PADDING = -11, INCOMPATIBLE_DIGEST = -13,
            INVALID_INPUT_LENGTH = -21, KEY_NOT_YET_VALID = -24, KEY_EXPIRED = -25, USER_NOT_AUTHENTICATED = -26, BAD_HANDLE = -28, VERIFICATION_FAILED = -30, INVALID_ARGUMENT = -38,
            INVALID_NONCE = -52, NONCE_PROHIBITED = -55, UNSUPPORTED_CURVE = -61, NO_SUCH_HARDWARE = -68;

    /** The secure ids of the screen lock and of the finger. */
    private static final long LOCK_SID = 0x6361706c6f636bL, FINGER_SID = 0x63617066696e67L;

    private static class Entry {
        long id;
        String alias;
        int domain;
        long namespace;
        byte[] material;    // PKCS#8, or the secret itself; null for a certificate alone
        KeyMetadata metadata;
    }

    private final File folder;
    private final Map<Long, Entry> entries = new HashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Map<Long, Integer> open = new ConcurrentHashMap<>();  // operations the user passed for, by their challenge, and how
    private final Service level = new Service(IKeystoreSecurityLevel.class);
    private KeyPair rootKey;

    /** Puts Android's AndroidKeyStore among the Java providers, as Zygote does. */
    static void install() {
        AndroidKeyStoreProvider.install();
        // CapDroid's bridge stands in front of these and makes Android's own through them. Java only allows that for one that was made before.
        for (String name : new String[] {"AndroidKeyStore", "AndroidKeyStoreBCWorkaround"}) {
            for (Provider.Service each : Security.getProvider(name).getServices()) {
                if (List.of("Cipher", "Mac", "Signature", "KeyAgreement").contains(each.getType())) {
                    try {
                        each.newInstance(null);
                    } catch (NoSuchAlgorithmException e) {
                        Log.w("capdroid", "AndroidKeyStore cannot make " + each.getAlgorithm(), e);
                    }
                }
            }
        }
    }

    static void add(Map<String, Service> services, File folder) {
        Keystore keys = new Keystore(folder);
        services.put("android.system.keystore2.IKeystoreService/default", keys.service());
        services.put("android.security.authorization", new Service(IKeystoreAuthorization.class).on("addAuthToken", a -> keys.allow((HardwareAuthToken) a[0])));
        services.put("android.service.gatekeeper.IGateKeeperService", new Service(IGateKeeperService.class).on("getSecureUserId", a -> LOCK_SID));
        services.get("auth").on("getAuthenticatorIds", a -> new long[] {FINGER_SID});
    }

    private Keystore(File folder) {
        this.folder = folder;
        File[] files = folder.listFiles((in, name) -> !name.endsWith(".new"));
        for (File file : files == null ? new File[0] : files) {
            Parcel in = Parcel.obtain();
            try {
                byte[] all = Files.readAllBytes(file.toPath());
                in.unmarshall(all, 0, all.length);
                in.setDataPosition(0);
                Entry e = new Entry();
                e.id = in.readLong();
                e.alias = in.readString();
                e.domain = in.readInt();
                e.namespace = in.readLong();
                e.material = in.createByteArray();
                e.metadata = in.readTypedObject(KeyMetadata.CREATOR);
                entries.put(e.id, e);
            } catch (IOException | RuntimeException e) {
                Log.e("capdroid", "cannot read the key in " + file, e);
            } finally {
                in.recycle();
            }
        }
        level.on("generateKey", a -> generate((KeyDescriptor) a[0], (KeyDescriptor) a[1], (KeyParameter[]) a[2]))
                .on("importKey", a -> importKey((KeyDescriptor) a[0], (KeyParameter[]) a[2], (byte[]) a[4]))
                .on("createOperation", a -> operation((KeyDescriptor) a[0], (KeyParameter[]) a[1]))
                .on("deleteKey", a -> delete((KeyDescriptor) a[0]));
    }

    private Service service() {
        return new Service(IKeystoreService.class)
                .on("getSecurityLevel", a -> {
                    if ((Integer) a[0] == SecurityLevel.STRONGBOX) {
                        throw error(NO_SUCH_HARDWARE, "this phone has no StrongBox");
                    }
                    return level.proxy;
                })
                .on("getKeyEntry", a -> entry((KeyDescriptor) a[0]))
                .on("updateSubcomponent", a -> certificates((KeyDescriptor) a[0], (byte[]) a[1], (byte[]) a[2]))
                .on("deleteKey", a -> delete((KeyDescriptor) a[0]))
                .on("listEntries", a -> list((Integer) a[0], (Long) a[1], null))
                .on("listEntriesBatched", a -> list((Integer) a[0], (Long) a[1], (String) a[2]))
                .on("getNumberOfEntries", a -> list((Integer) a[0], (Long) a[1], null).length)
                .on("grant", a -> {
                    throw error(ResponseCode.PERMISSION_DENIED, "keys cannot be shared with another app yet");
                });
    }

    // ---- entries -----------------------------------------------------------------------------------------------------------------

    private Entry find(KeyDescriptor key) {
        if (key.domain == Domain.KEY_ID) {
            return entries.get(key.nspace);
        }
        return entries.values().stream().filter(e -> e.domain == key.domain && (key.domain == Domain.APP || e.namespace == key.nspace) && e.alias.equals(key.alias))
                .findFirst().orElse(null);
    }

    private Entry need(KeyDescriptor key) {
        Entry e = find(key);
        if (e == null) {
            throw error(ResponseCode.KEY_NOT_FOUND, "no key " + key.alias);
        }
        return e;
    }

    private synchronized KeyEntryResponse entry(KeyDescriptor key) {
        Entry e = need(key);
        KeyEntryResponse response = new KeyEntryResponse();
        response.metadata = e.metadata;
        response.iSecurityLevel = e.material == null ? null : (IKeystoreSecurityLevel) level.proxy;
        return response;
    }

    private synchronized KeyDescriptor[] list(int domain, long namespace, String after) {
        return entries.values().stream()
                .filter(e -> e.domain == domain && (domain == Domain.APP || e.namespace == namespace) && (after == null || e.alias.compareTo(after) > 0))
                .sorted(Comparator.comparing((Entry e) -> e.alias)).map(e -> descriptor(domain, namespace, e.alias)).toArray(KeyDescriptor[]::new);
    }

    private static KeyDescriptor descriptor(int domain, long namespace, String alias) {
        KeyDescriptor d = new KeyDescriptor();
        d.domain = domain;
        d.nspace = namespace;
        d.alias = alias;
        return d;
    }

    private synchronized Object delete(KeyDescriptor key) {
        Entry e = need(key);
        entries.remove(e.id);
        file(e).delete();
        return null;
    }

    private synchronized Object certificates(KeyDescriptor key, byte[] certificate, byte[] chain) {
        Entry e = find(key);
        if (e == null) {
            e = create(key, null);
        }
        e.metadata.certificate = certificate;
        e.metadata.certificateChain = chain;
        save(e);
        return null;
    }

    /** A new entry in place of what had this name. It is not kept until save(). */
    private Entry create(KeyDescriptor name, byte[] material) {
        Entry e = new Entry();
        e.id = random.nextLong();
        e.alias = name.alias;
        e.domain = name.domain;
        e.namespace = name.nspace;
        e.material = material;
        e.metadata = new KeyMetadata();
        e.metadata.key = descriptor(Domain.KEY_ID, e.id, null);
        e.metadata.keySecurityLevel = SecurityLevel.SOFTWARE;
        e.metadata.authorizations = new Authorization[0];
        return e;
    }

    private File file(Entry e) {
        return new File(folder, Long.toHexString(e.id));
    }

    private void save(Entry e) {
        Entry old = find(descriptor(e.domain, e.namespace, e.alias));
        e.metadata.modificationTimeMs = System.currentTimeMillis();
        Parcel out = Parcel.obtain();
        try {
            out.writeLong(e.id);
            out.writeString(e.alias);
            out.writeInt(e.domain);
            out.writeLong(e.namespace);
            out.writeByteArray(e.material);
            out.writeTypedObject(e.metadata, 0);
            folder.mkdirs();
            File next = new File(folder, Long.toHexString(e.id) + ".new");
            next.delete();
            Files.createFile(next.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(next.toPath(), out.marshall());
            Files.move(next.toPath(), file(e).toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException x) {
            Log.e("capdroid", "cannot keep a key", x);
            throw error(ResponseCode.SYSTEM_ERROR, x.toString());
        } finally {
            out.recycle();
        }
        if (old != null && old != e) {
            entries.remove(old.id);
            file(old).delete();
        }
        entries.put(e.id, e);
    }

    // ---- new keys ----------------------------------------------------------------------------------------------------------------

    private synchronized KeyMetadata generate(KeyDescriptor name, KeyDescriptor attester, KeyParameter[] params) throws GeneralSecurityException {
        int algorithm = (int) number(params, Tag.ALGORITHM, 0), size = (int) number(params, Tag.KEY_SIZE, 0);
        if (algorithm == AES || algorithm == HMAC) {
            byte[] secret = new byte[size / 8];
            random.nextBytes(secret);
            Entry e = create(name, secret);
            e.metadata.authorizations = characteristics(params, 0);
            save(e);
            return e.metadata;
        }
        KeyPairGenerator generator;
        if (algorithm == RSA) {
            generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(new RSAKeyGenParameterSpec(size, BigInteger.valueOf(number(params, Tag.RSA_PUBLIC_EXPONENT, 65537))));
        } else if (algorithm == EC) {
            int curve = (int) number(params, Tag.EC_CURVE, size == 224 ? 0 : size == 384 ? 2 : size == 521 ? 3 : 1);
            if (curve >= CURVE.length) {
                throw error(UNSUPPORTED_CURVE, "no keys on curve 25519 yet");
            }
            generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec(CURVE[curve]));
        } else {
            throw error(UNSUPPORTED_ALGORITHM, "no keys of algorithm " + algorithm);
        }
        KeyPair pair = generator.generateKeyPair();
        Entry e = create(name, pair.getPrivate().getEncoded());
        e.metadata.authorizations = characteristics(params, 0);
        certify(e, pair, attester, params);
        save(e);
        return e.metadata;
    }

    private synchronized KeyMetadata importKey(KeyDescriptor name, KeyParameter[] params, byte[] data) throws GeneralSecurityException {
        int algorithm = (int) number(params, Tag.ALGORITHM, 0);
        Entry e = create(name, data.clone());
        List<KeyParameter> all = new ArrayList<>(Arrays.asList(params));
        if (algorithm == AES || algorithm == HMAC) {
            if (number(params, Tag.KEY_SIZE, -1) < 0) {
                all.add(parameter(Tag.KEY_SIZE, KeyParameterValue.integer(data.length * 8)));
            }
            e.metadata.authorizations = characteristics(all.toArray(new KeyParameter[0]), 2);
        } else if (algorithm == RSA || algorithm == EC) {
            // AndroidKeyStore gives the certificates right after this
            e.material = data.clone();
            e.metadata.authorizations = characteristics(params, 2);
            PrivateKey own = privateKey(e, algorithm);
            int size = own instanceof java.security.interfaces.RSAKey rsa ? rsa.getModulus().bitLength()
                    : ((java.security.interfaces.ECKey) own).getParams().getCurve().getField().getFieldSize();
            if (number(params, Tag.KEY_SIZE, -1) < 0) {
                all.add(parameter(Tag.KEY_SIZE, KeyParameterValue.integer(size)));
                e.metadata.authorizations = characteristics(all.toArray(new KeyParameter[0]), 2);
            }
        } else {
            throw error(UNSUPPORTED_ALGORITHM, "cannot import keys of algorithm " + algorithm);
        }
        save(e);
        return e.metadata;
    }

    /** What the key is for, as the app said it, and where it is from. */
    private Authorization[] characteristics(KeyParameter[] params, int origin) {
        List<KeyParameter> kept = new ArrayList<>();
        for (KeyParameter p : params) {
            if (p.tag != Tag.ATTESTATION_CHALLENGE && p.tag != Tag.ATTESTATION_APPLICATION_ID && p.tag != Tag.CERTIFICATE_SUBJECT && p.tag != Tag.CERTIFICATE_SERIAL
                    && p.tag != Tag.CERTIFICATE_NOT_BEFORE && p.tag != Tag.CERTIFICATE_NOT_AFTER) {
                kept.add(p);
            }
        }
        kept.add(parameter(Tag.ORIGIN, KeyParameterValue.origin(origin)));
        return kept.stream().map(p -> {
            Authorization a = new Authorization();
            a.securityLevel = SecurityLevel.SOFTWARE;
            a.keyParameter = p;
            return a;
        }).toArray(Authorization[]::new);
    }

    /**
     * The certificate of a new key pair: signed by itself, or, if the app asks for attestation, by a key that it names or by one that was made
     * just now. No company vouches for that one, so a server that checks the chain rejects it.
     */
    private void certify(Entry e, KeyPair pair, KeyDescriptor attester, KeyParameter[] params) throws GeneralSecurityException {
        byte[] challenge = blob(params, Tag.ATTESTATION_CHALLENGE), subject = blob(params, Tag.CERTIFICATE_SUBJECT), serial = blob(params, Tag.CERTIFICATE_SERIAL);
        X500Principal name = subject != null ? new X500Principal(subject) : new X500Principal("CN=Android Keystore Key");
        KeyPair signer = pair;
        X500Principal issuer = name;
        byte[] chain = null;
        if (attester != null) {
            Entry by = need(attester);
            X509Certificate its = (X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(new java.io.ByteArrayInputStream(by.metadata.certificate));
            signer = new KeyPair(its.getPublicKey(), privateKey(by));
            issuer = its.getSubjectX500Principal();
            chain = join(by.metadata.certificate, by.metadata.certificateChain);
        } else if (challenge != null) {
            if (rootKey == null) {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
                generator.initialize(new ECGenParameterSpec("secp256r1"));
                rootKey = generator.generateKeyPair();
            }
            signer = rootKey;
            issuer = new X500Principal("CN=CapDroid software attestation, O=CapDroid");
            chain = certificate(issuer, issuer, rootKey.getPublic(), rootKey, BigInteger.ONE, new Date(0), new Date(2461449600000L), null);
        }
        e.metadata.certificate = certificate(name, issuer, pair.getPublic(), signer, serial != null ? new BigInteger(serial) : BigInteger.ONE,
                new Date(number(params, Tag.CERTIFICATE_NOT_BEFORE, 0)), new Date(number(params, Tag.CERTIFICATE_NOT_AFTER, 2461449600000L)),
                challenge == null ? null : description(challenge, e.metadata.authorizations));
        e.metadata.certificateChain = chain;
    }

    private static byte[] certificate(X500Principal subject, X500Principal issuer, PublicKey of, KeyPair signer, BigInteger serial, Date from, Date to, byte[] attestation)
            throws GeneralSecurityException {
        X509V3CertificateGenerator make = new X509V3CertificateGenerator();
        make.setSubjectDN(subject);
        make.setIssuerDN(issuer);
        make.setPublicKey(of);
        make.setSerialNumber(serial);
        make.setNotBefore(from);
        make.setNotAfter(to);
        make.setSignatureAlgorithm(signer.getPrivate().getAlgorithm().equals("EC") ? "SHA256WithECDSA" : "SHA256WithRSA");
        if (attestation != null) {
            make.addExtension("1.3.6.1.4.1.11129.2.1.17", false, attestation);
        }
        return make.generate(signer.getPrivate()).getEncoded();
    }

    /** Android's KeyDescription: the challenge and the key's characteristics, all of them enforced by software alone. */
    private static byte[] description(byte[] challenge, Authorization[] authorizations) {
        Map<Integer, ASN1EncodableVector> sets = new java.util.TreeMap<>();
        Map<Integer, ASN1Encodable> fields = new java.util.TreeMap<>();
        for (Authorization a : authorizations) {
            int tag = a.keyParameter.tag, type = tag & 0xf0000000, id = tag & 0x0fffffff;
            if (type == 0x20000000 || type == 0x40000000) {    // one that may occur more than once
                sets.computeIfAbsent(id, k -> new ASN1EncodableVector()).add(new ASN1Integer(number(a.keyParameter.value)));
            } else if (type == 0x10000000 || type == 0x30000000 || type == 0x50000000 || type == 0x60000000) {
                fields.put(id, new ASN1Integer(number(a.keyParameter.value)));
            } else if (type == 0x70000000) {
                fields.put(id, com.android.org.bouncycastle.asn1.DERNull.INSTANCE);
            }
        }
        sets.forEach((id, values) -> fields.put(id, new DERSet(values)));
        ASN1EncodableVector enforced = new ASN1EncodableVector();
        fields.forEach((id, value) -> enforced.add(new DERTaggedObject(true, id, value)));
        ASN1Encodable[] all = {new ASN1Integer(300), new ASN1Enumerated(0), new ASN1Integer(300), new ASN1Enumerated(0), new DEROctetString(challenge),
                new DEROctetString(new byte[0]), new DERSequence(enforced), new DERSequence()};
        ASN1EncodableVector whole = new ASN1EncodableVector();
        for (ASN1Encodable one : all) {
            whole.add(one);
        }
        try {
            return new DERSequence(whole).getEncoded();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static byte[] join(byte[] first, byte[] rest) {
        if (rest == null) {
            return first;
        }
        byte[] both = Arrays.copyOf(first, first.length + rest.length);
        System.arraycopy(rest, 0, both, first.length, rest.length);
        return both;
    }

    private static PrivateKey privateKey(Entry e) throws GeneralSecurityException {
        return privateKey(e, (int) number(e.metadata.authorizations, Tag.ALGORITHM));
    }

    private static PrivateKey privateKey(Entry e, int algorithm) throws GeneralSecurityException {
        return KeyFactory.getInstance(algorithm == EC ? "EC" : "RSA").generatePrivate(new PKCS8EncodedKeySpec(e.material));
    }

    // ---- using keys --------------------------------------------------------------------------------------------------------------

    private interface Run {
        default void aad(byte[] data) throws GeneralSecurityException {
            throw error(INVALID_ARGUMENT, "only GCM takes associated data");
        }

        byte[] update(byte[] data) throws GeneralSecurityException;

        byte[] finish(byte[] data, byte[] signature) throws GeneralSecurityException;
    }

    private synchronized CreateOperationResponse operation(KeyDescriptor key, KeyParameter[] params) throws GeneralSecurityException {
        Entry e = need(key);
        KeyParameter[] of = parameters(e.metadata.authorizations);
        int purpose = (int) number(params, Tag.PURPOSE, -1);
        allowed(of, params, Tag.PURPOSE, INCOMPATIBLE_PURPOSE);
        allowed(of, params, Tag.BLOCK_MODE, INCOMPATIBLE_BLOCK_MODE);
        allowed(of, params, Tag.PADDING, INCOMPATIBLE_PADDING);
        allowed(of, params, Tag.DIGEST, INCOMPATIBLE_DIGEST);
        long now = System.currentTimeMillis();
        if (now < number(of, Tag.ACTIVE_DATETIME, 0)) {
            throw error(KEY_NOT_YET_VALID, "the key is not valid yet");
        }
        if (now > number(of, purpose == ENCRYPT || purpose == SIGN ? Tag.ORIGINATION_EXPIRE_DATETIME : Tag.USAGE_EXPIRE_DATETIME, Long.MAX_VALUE)) {
            throw error(KEY_EXPIRED, "the key has expired");
        }

        // A key that needs the user: for some seconds after the user passed, or for the one operation that the user passed for
        CreateOperationResponse response = new CreateOperationResponse();
        long challenge = 0;
        int by = (int) number(of, Tag.USER_AUTH_TYPE, 0);
        if (number(of, Tag.NO_AUTH_REQUIRED, 0) == 0 && number(of, Tag.USER_SECURE_ID, 0) != 0) {
            long seconds = number(of, Tag.AUTH_TIMEOUT, 0);
            if (seconds > 0) {
                long last = passed(by);
                if (last < 0 || SystemClock.elapsedRealtime() - last > seconds * 1000) {
                    throw error(USER_NOT_AUTHENTICATED, "the user has not passed lately");
                }
            } else {
                challenge = random.nextLong() | 1;
                response.operationChallenge = new OperationChallenge();
                response.operationChallenge.challenge = challenge;
            }
        }

        int algorithm = (int) number(of, Tag.ALGORITHM, 0);
        Run run;
        if (purpose == AGREE && algorithm == EC) {
            run = agreement(privateKey(e));
        } else if ((purpose == SIGN || purpose == VERIFY) && algorithm == HMAC) {
            run = mac(e.material, params, purpose == SIGN);
        } else if (purpose == SIGN && (algorithm == RSA || algorithm == EC)) {
            run = signature(privateKey(e), algorithm, params);
        } else if ((purpose == ENCRYPT || purpose == DECRYPT) && algorithm == AES) {
            run = aes(e.material, of, params, purpose == ENCRYPT, response);
        } else if (purpose == DECRYPT && algorithm == RSA) {
            run = rsa(privateKey(e), params);
        } else {
            throw error(UNSUPPORTED_ALGORITHM, "no purpose " + purpose + " for algorithm " + algorithm);
        }

        boolean[] over = {false};
        long own = challenge;
        Check check = () -> {
            if (over[0]) {
                throw error(BAD_HANDLE, "the operation has ended");
            }
            if (own != 0 && (open.getOrDefault(own, 0) & by) == 0) {
                over[0] = true;
                throw error(USER_NOT_AUTHENTICATED, "the user has not passed for this operation");
            }
        };
        response.iOperation = (IKeystoreOperation) new Service(IKeystoreOperation.class)
                .on("updateAad", a -> step(over, check, () -> {
                    run.aad((byte[]) a[0]);
                    return null;
                }))
                .on("update", a -> step(over, check, () -> run.update((byte[]) a[0])))
                .on("finish", a -> {
                    try {
                        return step(over, check, () -> run.finish(a[0] == null ? new byte[0] : (byte[]) a[0], (byte[]) a[1]));
                    } finally {
                        over[0] = true;
                        open.remove(own);
                    }
                })
                .on("abort", a -> {
                    over[0] = true;
                    open.remove(own);
                    return null;
                }).proxy;
        return response;
    }

    private interface Check {
        void run();
    }

    private interface Step {
        byte[] run() throws GeneralSecurityException;
    }

    /** One call on an operation, with Android's error codes. An error ends the operation. */
    private static byte[] step(boolean[] over, Check check, Step step) {
        check.run();
        try {
            return step.run();
        } catch (GeneralSecurityException | RuntimeException e) {
            over[0] = true;
            if (e instanceof ServiceSpecificException own) {
                throw own;
            }
            int code = e instanceof AEADBadTagException ? VERIFICATION_FAILED : e instanceof IllegalBlockSizeException ? INVALID_INPUT_LENGTH
                    : e instanceof BadPaddingException ? INVALID_ARGUMENT : ResponseCode.SYSTEM_ERROR;
            throw error(code, e.toString());
        }
    }

    /** The user passed the prompt. If an app gave it an operation, that one may go on, and no other. */
    private Object allow(HardwareAuthToken token) {
        if (token.challenge != 0) {
            open.put(token.challenge, token.authenticatorType);
        }
        return null;
    }

    /** When the user last passed what this kind of key accepts (1 the screen lock, 2 a finger), or -1. */
    private static long passed(int by) {
        int authenticators = ((by & 1) != 0 ? 0x8000 : 0) | ((by & 2) != 0 ? 0xf : 0);
        try {
            long at = IAuthService.Stub.asInterface(ServiceManager.getService("auth")).getLastAuthenticationTime(0, authenticators);
            return at > 0 ? at : -1;
        } catch (RemoteException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Run agreement(PrivateKey own) {
        return new Run() {
            @Override
            public byte[] update(byte[] data) {
                throw error(INVALID_ARGUMENT, "the other side's key comes in one piece");
            }

            @Override
            public byte[] finish(byte[] data, byte[] signature) throws GeneralSecurityException {
                KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
                agreement.init(own);
                agreement.doPhase(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(data)), true);
                return agreement.generateSecret();
            }
        };
    }

    private static Run mac(byte[] secret, KeyParameter[] params, boolean sign) throws GeneralSecurityException {
        String name = "Hmac" + DIGEST[(int) number(params, Tag.DIGEST, 4)];
        Mac mac = Mac.getInstance(name);
        mac.init(new SecretKeySpec(secret, name));
        int length = (int) number(params, Tag.MAC_LENGTH, mac.getMacLength() * 8) / 8;
        return new Run() {
            @Override
            public byte[] update(byte[] data) {
                mac.update(data);
                return null;
            }

            @Override
            public byte[] finish(byte[] data, byte[] signature) {
                mac.update(data);
                byte[] all = mac.doFinal();
                if (sign) {
                    return Arrays.copyOf(all, length);
                }
                if (!MessageDigest.isEqual(Arrays.copyOf(all, signature.length), signature)) {
                    throw error(VERIFICATION_FAILED, "the MAC does not match");
                }
                return null;
            }
        };
    }

    private static Run signature(PrivateKey own, int algorithm, KeyParameter[] params) throws GeneralSecurityException {
        int padding = (int) number(params, Tag.PADDING, PAD_NONE), digest = (int) number(params, Tag.DIGEST, 0);
        if (algorithm == RSA && padding == PAD_NONE) {
            Cipher raw = Cipher.getInstance("RSA/ECB/NoPadding");
            raw.init(Cipher.ENCRYPT_MODE, own);
            return cipher(raw);
        }
        Signature signature = Signature.getInstance(DIGEST[digest] + "with" + (algorithm == EC ? "ECDSA" : padding == PSS ? "RSA/PSS" : "RSA"));
        signature.initSign(own);
        return new Run() {
            @Override
            public byte[] update(byte[] data) throws GeneralSecurityException {
                signature.update(data);
                return null;
            }

            @Override
            public byte[] finish(byte[] data, byte[] none) throws GeneralSecurityException {
                signature.update(data);
                return signature.sign();
            }
        };
    }

    private Run rsa(PrivateKey own, KeyParameter[] params) throws GeneralSecurityException {
        int padding = (int) number(params, Tag.PADDING, PAD_NONE);
        Cipher cipher = Cipher.getInstance("RSA/ECB/" + (padding == OAEP ? "OAEPPadding" : padding == PKCS1_ENCRYPT ? "PKCS1Padding" : "NoPadding"));
        if (padding == OAEP) {
            String digest = DIGEST[(int) number(params, Tag.DIGEST, 2)].replace("SHA", "SHA-");
            String mask = DIGEST[(int) number(params, Tag.RSA_OAEP_MGF_DIGEST, 2)].replace("SHA", "SHA-");
            cipher.init(Cipher.DECRYPT_MODE, own, new OAEPParameterSpec(digest, "MGF1", new MGF1ParameterSpec(mask), PSource.PSpecified.DEFAULT));
        } else {
            cipher.init(Cipher.DECRYPT_MODE, own);
        }
        return cipher(cipher);
    }

    private Run aes(byte[] secret, KeyParameter[] of, KeyParameter[] params, boolean encrypt, CreateOperationResponse response) throws GeneralSecurityException {
        int mode = (int) number(params, Tag.BLOCK_MODE, ECB);
        String name = mode == GCM ? "GCM" : mode == CTR ? "CTR" : mode == CBC ? "CBC" : "ECB";
        Cipher cipher = Cipher.getInstance("AES/" + name + (number(params, Tag.PADDING, PAD_NONE) == PKCS7 ? "/PKCS5Padding" : "/NoPadding"));
        int way = encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE;
        SecretKeySpec key = new SecretKeySpec(secret, "AES");
        if (mode == ECB) {
            cipher.init(way, key);
        } else {
            byte[] iv = blob(params, Tag.NONCE);
            if (iv != null && encrypt && number(of, Tag.CALLER_NONCE, 0) == 0) {
                throw error(NONCE_PROHIBITED, "the key makes its own IV");
            }
            if (iv == null) {
                if (!encrypt) {
                    throw error(INVALID_NONCE, "there is no IV");
                }
                iv = new byte[mode == GCM ? 12 : 16];
                random.nextBytes(iv);
                response.parameters = new KeyParameters();
                response.parameters.keyParameter = new KeyParameter[] {parameter(Tag.NONCE, KeyParameterValue.blob(iv))};
            }
            if (iv.length != (mode == GCM ? 12 : 16)) {
                throw error(INVALID_NONCE, "an IV of " + iv.length + " bytes");
            }
            cipher.init(way, key, mode == GCM ? new GCMParameterSpec((int) number(params, Tag.MAC_LENGTH, 128), iv) : new IvParameterSpec(iv));
        }
        return cipher(cipher);
    }

    private static Run cipher(Cipher cipher) {
        return new Run() {
            @Override
            public void aad(byte[] data) {
                cipher.updateAAD(data);
            }

            @Override
            public byte[] update(byte[] data) {
                return cipher.update(data);
            }

            @Override
            public byte[] finish(byte[] data, byte[] none) throws GeneralSecurityException {
                return cipher.doFinal(data);
            }
        };
    }

    // ---- parameters --------------------------------------------------------------------------------------------------------------

    private static ServiceSpecificException error(int code, String why) {
        return new ServiceSpecificException(code, why);
    }

    private static KeyParameter parameter(int tag, KeyParameterValue value) {
        KeyParameter p = new KeyParameter();
        p.tag = tag;
        p.value = value;
        return p;
    }

    /** What an operation asks for must be among what the key was made for. */
    private static void allowed(KeyParameter[] of, KeyParameter[] asked, int tag, int code) {
        for (KeyParameter a : asked) {
            if (a.tag == tag && Arrays.stream(of).noneMatch(p -> p.tag == tag && number(p.value) == number(a.value))) {
                throw error(code, "the key is not for " + number(a.value));
            }
        }
    }

    private static long number(KeyParameter[] params, int tag, long otherwise) {
        for (KeyParameter p : params) {
            if (p.tag == tag) {
                return number(p.value);
            }
        }
        return otherwise;
    }

    private static KeyParameter[] parameters(Authorization[] all) {
        return Arrays.stream(all).map(a -> a.keyParameter).toArray(KeyParameter[]::new);
    }

    private static long number(Authorization[] all, int tag) {
        return number(parameters(all), tag, -1);
    }

    private static byte[] blob(KeyParameter[] params, int tag) {
        for (KeyParameter p : params) {
            if (p.tag == tag) {
                return p.value.getBlob();
            }
        }
        return null;
    }

    private static long number(KeyParameterValue v) {
        return switch (v.getTag()) {
            case KeyParameterValue.algorithm -> v.getAlgorithm();
            case KeyParameterValue.blockMode -> v.getBlockMode();
            case KeyParameterValue.paddingMode -> v.getPaddingMode();
            case KeyParameterValue.digest -> v.getDigest();
            case KeyParameterValue.ecCurve -> v.getEcCurve();
            case KeyParameterValue.origin -> v.getOrigin();
            case KeyParameterValue.keyPurpose -> v.getKeyPurpose();
            case KeyParameterValue.hardwareAuthenticatorType -> v.getHardwareAuthenticatorType();
            case KeyParameterValue.securityLevel -> v.getSecurityLevel();
            case KeyParameterValue.boolValue -> v.getBoolValue() ? 1 : 0;
            case KeyParameterValue.integer -> v.getInteger();
            case KeyParameterValue.longInteger -> v.getLongInteger();
            case KeyParameterValue.dateTime -> v.getDateTime();
            default -> 0;
        };
    }
}
