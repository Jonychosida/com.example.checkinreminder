package de.robv.android.xposed;

public abstract class XC_MethodHook {
    public static class Unhook {
        public void unhook() {}
    }
    public static class MethodHookParam {
        public Object thisObject;
        public Object[] args;
        private Object result;
        private boolean resultSet = false;

        public Object getResult() { return result; }
        public void setResult(Object result) { this.result = result; this.resultSet = true; }
        public boolean hasResult() { return resultSet; }
    }

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}
}
