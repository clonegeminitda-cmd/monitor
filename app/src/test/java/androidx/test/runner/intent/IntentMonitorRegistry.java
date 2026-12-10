package androidx.test.runner.intent;

/** Test-only shim (see androidx/test/README.txt). */
public final class IntentMonitorRegistry {
  private static volatile IntentMonitor instance;
  private IntentMonitorRegistry() {}
  public static void registerInstance(IntentMonitor m) { instance = m; }
  public static IntentMonitor getInstance() { return instance; }
}
