package com.github.tvbox.osc.util.js;

import com.google.common.util.concurrent.SettableFuture;

import java.util.concurrent.Future;
import com.whl.quickjs.wrapper.JSCallFunction;
import com.whl.quickjs.wrapper.JSFunction;
import com.whl.quickjs.wrapper.JSObject;

public class Async {

    private final SettableFuture<Object> future;

    public static SettableFuture<Object> run(JSObject object, String name, Object[] args) {
        return new Async().call(object, name, args);
    }

    private Async() {
        this.future = SettableFuture.create();
    }

    private SettableFuture<Object> call(JSObject object, String name, Object[] args) {
        try {
            JSFunction function = object.getJSFunction(name);
            if (function == null) {
                future.set(null);
                return future;
            }
            // _http 需要知道本次调用对应的 pending，才能把发出的 Call 登记到它名下（超时后按请求取消）。
            // 内层重入时恢复外层的值，避免内层调用结束后外层发出的请求失去归属。
            Future<Object> prev = Global.getCurrentPending();
            Object result;
            try {
                Global.setCurrentPending(future);
                result = function.call(args);
            } finally {
                if (prev == null) Global.clearCurrentPending();
                else Global.setCurrentPending(prev);
            }
            if (result instanceof JSObject) {
                then(result);
            } else {
                future.set(result);
            }
        } catch (Throwable t) {
            future.setException(t);
        }
        return future;
    }

    private void then(Object result) {
        JSObject promise = (JSObject) result;
        JSFunction thenFn = promise.getJSFunction("then");
        if (thenFn != null) {
            // then(onFulfilled, onRejected)：只注册 resolve 回调时，reject 的 Promise 永远等满超时。
            // JSFunction.call(Object...) 会把两个 JSCallFunction 都登记进包装器（见 QuickJSContext.call）。
            thenFn.call(callback, rejectCallback);
        } else {
            // If there's no then, complete immediately
            future.set(result);
        }
    }

    private final JSCallFunction rejectCallback = new JSCallFunction() {
        @Override
        public Object call(Object... args) {
            // Promise reject：按 null 返回，不再等满超时
            future.set(null);
            return null;
        }
    };

    private final JSCallFunction callback = new JSCallFunction() {
        @Override
        public Object call(Object... args) {
            // args[0] holds the resolved value from the JS promise
            future.set(args.length > 0 ? args[0] : null);
            return null;
        }
    };
}
