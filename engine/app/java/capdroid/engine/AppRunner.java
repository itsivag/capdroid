package capdroid.engine;

/** How this process was started. */
class AppRunner {
    static String instance = "", app = "";
    static int target = 36;     // the Android version that the app knows

    static String instanceName() {
        return instance;
    }
}
