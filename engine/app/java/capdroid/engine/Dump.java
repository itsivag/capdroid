package capdroid.engine;

/** What `dumpsys` says about the services of this engine. */
class Dump {
    static String of(String service, String rest) {
        return switch (service) {
            case "activity" -> ActivityTasks.get().describe();
            case "window" -> WindowManagerState.get().describe();
            case "audio" -> AudioService.describe();
            default -> throw new IllegalArgumentException("Can't find service: " + service);
        };
    }
}
