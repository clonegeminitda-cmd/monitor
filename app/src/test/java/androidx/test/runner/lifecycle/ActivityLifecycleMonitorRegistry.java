package androidx.test.runner.lifecycle;

/** Test-only shim (see androidx/test/README.txt). */
public final class ActivityLifecycleMonitorRegistry {
  private static volatile ActivityLifecycleMonitor instance;
  private ActivityLifecycleMonitorRegistry() {}
  public static void registerInstance(ActivityLifecycleMonitor m) { instance = m; }
  public static ActivityLifecycleMonitor getInstance() {
    if (instance == null) throw new IllegalStateException("No lifecycle monitor registered");
    return instance;
  }
}
