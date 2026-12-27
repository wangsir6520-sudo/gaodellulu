package de.robv.android.xposed;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** JVM test double: records every hookAllMethods() registration. */
public final class XposedBridge {
    public static final class HookRecord {
        public final Class<?> clazz;
        public final String methodName;
        public final XC_MethodHook callback;
        HookRecord(Class<?> c, String m, XC_MethodHook h) {
            clazz = c; methodName = m; callback = h;
        }
        @Override public String toString() {
            return (clazz == null ? "<null>" : clazz.getName()) + "#" + methodName;
        }
    }

    private static final List<HookRecord> HOOKS = new ArrayList<HookRecord>();

    public static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> clazz, String methodName, XC_MethodHook callback) {
        HOOKS.add(new HookRecord(clazz, methodName, callback));
        return Collections.emptySet();
    }

    public static List<HookRecord> getHooks() { return HOOKS; }
    public static void clearHooks() { HOOKS.clear(); }
    public static void log(String msg) {}
}
