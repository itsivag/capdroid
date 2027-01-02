package capdroid.engine;

import android.app.usage.IStorageStatsManager;
import android.app.usage.StorageStats;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.ParcelableException;
import android.os.StatFs;
import android.os.storage.StorageManager;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** Storage statistics for the app's own sandbox on the phone's internal volume. */
final class StorageStatistics {
    static Service service() {
        return new Service(IStorageStatsManager.class)
                .on("queryStatsForPackage", a -> {
                    volume((String) a[0]);
                    return stats(ownPackage((String) a[1], (Integer) a[2]));
                })
                .on("queryStatsForUid", a -> {
                    volume((String) a[0]);
                    var app = ownPackage(AppRunner.app, 0);
                    if (app.uid() != (Integer) a[1]) throw new SecurityException("storage stats for another UID");
                    return stats(app);
                })
                .on("getTotalBytes", a -> filesystem((String) a[0]).getTotalBytes())
                .on("getFreeBytes", a -> filesystem((String) a[0]).getAvailableBytes())
                .on("isQuotaSupported", a -> false)
                .on("isReservedSupported", a -> false);
    }

    private static void volume(String uuid) {
        if (!java.util.Objects.equals(uuid, StorageManager.UUID_PRIVATE_INTERNAL)) {
            throw new ParcelableException(new IOException("unknown storage volume"));
        }
    }

    private static InstalledPackages.Pkg ownPackage(String name, int user) {
        var app = InstalledPackages.current().get(name);
        if (app == null || user != 0) {
            throw new ParcelableException(new PackageManager.NameNotFoundException(name));
        }
        // Each engine sees its own real sandbox. Do not expose other apps' files
        // or invent usage totals for data hosted in another engine process.
        if (!name.equals(AppRunner.app)) throw new SecurityException("storage stats for another package");
        return app;
    }

    private static StatFs filesystem(String uuid) {
        volume(uuid);
        return new StatFs(ownPackage(AppRunner.app, 0).info.applicationInfo.dataDir);
    }

    private static StorageStats stats(InstalledPackages.Pkg app) {
        ApplicationInfo info = app.info.applicationInfo;
        StorageStats result = new StorageStats();
        try {
            result.uid = app.uid();
            result.userHandle = 0;
            result.apkBytes = bytes(info.sourceDir);
            if (info.splitSourceDirs != null) {
                for (String split : info.splitSourceDirs) result.apkBytes += bytes(split);
            }
            result.libBytes = bytes(info.nativeLibraryDir);
            result.codeBytes = result.apkBytes + result.libBytes;
            result.dataBytes = bytes(info.dataDir) + bytes(info.deviceProtectedDataDir);
            result.cacheBytes = bytes(new File(info.dataDir, "cache").getPath())
                    + bytes(new File(info.dataDir, "code_cache").getPath())
                    + bytes(new File(info.deviceProtectedDataDir, "cache").getPath())
                    + bytes(new File(info.deviceProtectedDataDir, "code_cache").getPath());
            return result;
        } catch (IOException e) {
            throw new ParcelableException(e);
        }
    }

    /** Logical file sizes, without following symlinks outside the sandbox. */
    private static long bytes(String location) throws IOException {
        if (location == null) return 0;
        Path path = Path.of(location);
        if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return 0;
        final long[] total = {0};
        Files.walkFileTree(path, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override public java.nio.file.FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) total[0] += attrs.size();
                return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException error) throws IOException {
                // Cache files can be removed while an application is running.
                if (!(error instanceof java.nio.file.NoSuchFileException)) throw error;
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        return total[0];
    }
}
