package de.robv.android.xposed;

import java.lang.reflect.Member;

public abstract class XC_MethodHook {
    public static class Unhook {}
    public static class MethodHookParam {
        public Object[] args;
        public Object thisObject;
        public Member method;
        public Object result;
        public Throwable throwable;
        public boolean returnEarly;
        public Object getResult() { return result; }
        public void setResult(Object result) { this.result = result; this.returnEarly = true; }
        public void setThrowable(Throwable t) {}
    }
    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}
}
