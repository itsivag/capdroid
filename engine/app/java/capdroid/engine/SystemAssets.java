package capdroid.engine;

import java.io.File;

/** Android's own files. */
class SystemAssets {
    static File framework;

    static String frameworkApkPath() {
        return framework.getPath();
    }
}
