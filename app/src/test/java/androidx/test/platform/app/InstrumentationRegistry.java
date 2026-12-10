package androidx.test.platform.app;

import android.app.Instrumentation;
import android.os.Bundle;

/** Test-only shim (see androidx/test/README.txt). */
public final class InstrumentationRegistry {
  private static volatile Instrumentation instrumentation;
  private static volatile Bundle arguments = new Bundle();
  private InstrumentationRegistry() {}
  public static void registerInstance(Instrumentation i, Bundle args) { instrumentation = i; arguments = args == null ? new Bundle() : args; }
  public static Instrumentation getInstrumentation() {
    if (instrumentation == null) throw new IllegalStateException("No instrumentation registered");
    return instrumentation;
  }
  public static Bundle getArguments() { return new Bundle(arguments); }
}
