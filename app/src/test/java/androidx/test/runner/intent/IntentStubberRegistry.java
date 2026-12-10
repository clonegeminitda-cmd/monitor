package androidx.test.runner.intent;

/** Test-only shim (see androidx/test/README.txt). No stubber is ever loaded in these tests. */
public final class IntentStubberRegistry {
  private static volatile IntentStubber instance;
  private IntentStubberRegistry() {}
  public static void load(IntentStubber s) { instance = s; }
  public static boolean isLoaded() { return instance != null; }
  public static IntentStubber getInstance() { return instance; }
}
