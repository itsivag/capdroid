package dev.apkbox.bridge;

/** Video: Android's classes for it, with the Mac's codecs behind them. */
final class Video {
    /** On its own thread: it takes 6 ms, and other apps would have to wait for this one meanwhile. */
    static void start() {
        Thread thread = new Thread(() -> {
            try {
                install();
            } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on without
                Bridge.log("there is no video", e);
            }
        }, "apkbox-video-start");
        thread.setDaemon(true);
        thread.start();
    }

    private static void install() {
        Codecs.install();
        // They have to be loaded with all their native methods before some of these are replaced
        for (String name : new String[] {"MediaExtractor", "MediaMetadataRetriever", "MediaPlayer"}) Hidden.type("android.media." + name);
        Extractor.install();
        Retriever.install();
        Player.install();
    }
}
