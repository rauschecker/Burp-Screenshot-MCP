package com.burpscreenshot;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.proxy.ProxyHistoryFilter;
import burp.api.montoya.proxy.ProxyHttpRequestResponse;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HistoryLookupTest {
    @Test
    void selectsTheHistoryIdRatherThanTheListIndex() {
        var first = item(42);
        var second = item(7);
        var lookup = lookup(List.of(first, second));
        assertSame(second, lookup.find(7));
        assertThrows(IllegalArgumentException.class, () -> lookup.find(1));
    }

    @Test
    void rejectsAmbiguousIds() {
        var lookup = lookup(List.of(item(42), item(42)));
        assertThrows(IllegalStateException.class, () -> lookup.find(42));
    }

    private static ProxyHttpRequestResponse item(int id) {
        return (ProxyHttpRequestResponse) Proxy.newProxyInstance(
                HistoryLookupTest.class.getClassLoader(),
                new Class<?>[]{ProxyHttpRequestResponse.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("id")) {
                        return id;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static HistoryLookup lookup(List<ProxyHttpRequestResponse> items) {
        var history = (burp.api.montoya.proxy.Proxy) Proxy.newProxyInstance(
                HistoryLookupTest.class.getClassLoader(),
                new Class<?>[]{burp.api.montoya.proxy.Proxy.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("history") && args != null && args.length == 1) {
                        var filter = (ProxyHistoryFilter) args[0];
                        return items.stream().filter(filter::matches).toList();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        var api = (MontoyaApi) Proxy.newProxyInstance(
                HistoryLookupTest.class.getClassLoader(),
                new Class<?>[]{MontoyaApi.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("proxy")) {
                        return history;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        return new HistoryLookup(api);
    }
}
