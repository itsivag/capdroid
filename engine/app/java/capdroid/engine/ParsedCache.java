package capdroid.engine;

import android.os.Parcel;
import android.util.Log;
import com.android.internal.pm.parsing.IPackageCacher;
import com.android.internal.pm.parsing.pkg.PackageImpl;
import com.android.internal.pm.parsing.pkg.ParsedPackage;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32;

/**
 * Keeps what Android's parser has read from the APKs, as Android's package manager does in /data/system/package_cache: each start needs the
 * manifests of Android itself, the WebView, the keyboard and the app. A file here holds one of them. It counts only for the same files, the
 * same engine and the same features of the phone; otherwise, or if it is damaged, the APK is read again.
 */
class ParsedCache implements IPackageCacher {
    /** Of this instance. Null: nothing is kept. */
    static File folder;

    private final Set<String> features;

    ParsedCache(Set<String> features) {
        this.features = features;
    }

    @Override
    public ParsedPackage getCachedResult(File code, int flags) {
        if (folder == null) {
            return null;
        }
        File file = file(code, flags);
        try (DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(Files.readAllBytes(file.toPath())))) {
            in.readUTF();
            if (!in.readUTF().equals(key(code, flags))) {
                return null;
            }
            long sum = in.readLong();
            byte[] bytes = in.readAllBytes();
            if (sum(bytes) != sum) {
                throw new IOException("damaged");
            }
            Parcel parcel = Parcel.obtain();
            try {
                parcel.unmarshall(bytes, 0, bytes.length);
                parcel.setDataPosition(0);
                return new PackageImpl(parcel);
            } finally {
                parcel.recycle();
            }
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException | RuntimeException e) {
            Log.w("capdroid", "cannot use " + file + ", reading " + code + " again", e);
            return null;
        }
    }

    @Override
    public void cacheResult(File code, int flags, ParsedPackage parsed) {
        // A side process looks into the folder of the app that it belongs to, and leaves it as it is
        if (folder == null || Files.isSymbolicLink(folder.toPath())) {
            return;
        }
        File file = file(code, flags), made = new File(folder, "." + file.getName() + "." + android.os.Process.myPid());
        Parcel parcel = Parcel.obtain();
        try {
            ((PackageImpl) parsed).writeToParcel(parcel, 0);
            byte[] bytes = parcel.marshall();
            ByteArrayOutputStream all = new ByteArrayOutputStream(bytes.length + 1000);
            try (DataOutputStream out = new DataOutputStream(all)) {
                out.writeUTF(code.getPath());
                out.writeUTF(key(code, flags));
                out.writeLong(sum(bytes));
                out.write(bytes);
            }
            folder.mkdirs();
            forget();
            Files.write(made.toPath(), all.toByteArray());
            Files.move(made.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            Log.w("capdroid", "cannot keep what was read from " + code, e);
            made.delete();
        } finally {
            parcel.recycle();
        }
    }

    /** Apps get another folder with each update: what was in the old ones is not needed any more. */
    private static void forget() {
        File[] all = folder.listFiles();
        for (File one : all == null ? new File[0] : all) {
            try (DataInputStream in = new DataInputStream(Files.newInputStream(one.toPath()))) {
                if (new File(in.readUTF()).exists()) {
                    continue;
                }
            } catch (IOException e) {
                // Not one of ours, or never finished
                if (System.currentTimeMillis() - one.lastModified() < 60_000) {
                    continue;
                }
            }
            one.delete();
        }
    }

    private static File file(File code, int flags) {
        return new File(folder, String.format("%016x-%x", code.getPath().hashCode() * 31L + code.getPath().length(), flags));
    }

    /** All that the result depends on. */
    private String key(File code, int flags) {
        // With an app around, the parser adds the permissions that others were split into
        StringBuilder key = new StringBuilder("1 ").append(flags).append(android.app.ActivityThread.currentApplication() != null);
        File jars = SystemAssets.framework.getParentFile();
        for (String jar : new String[] {"framework.jar", "framework-res.apk", "capdroid-engine.jar"}) {
            add(key, new File(jars, jar));
        }
        File[] parts = code.isDirectory() ? code.listFiles((f, name) -> name.endsWith(".apk")) : new File[] {code};
        for (File part : new TreeSet<>(java.util.Arrays.asList(parts == null ? new File[0] : parts))) {
            add(key, part);
        }
        return key.append(' ').append(new TreeSet<>(features).hashCode()).toString();
    }

    private static void add(StringBuilder key, File file) {
        try {
            // What lies behind a link, and to the nanosecond: a build can make two in a second
            key.append('\n').append(file.getPath()).append(' ').append(Files.size(file.toPath())).append(' ')
                    .append(Files.getLastModifiedTime(file.toPath()).to(java.util.concurrent.TimeUnit.NANOSECONDS));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static long sum(byte[] bytes) {
        CRC32 sum = new CRC32();
        sum.update(ByteBuffer.wrap(bytes));
        return sum.getValue();
    }
}
