package com.burpscreenshot;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.proxy.ProxyHttpRequestResponse;

import java.util.List;
import java.util.Objects;

final class HistoryLookup {
    private final MontoyaApi api;

    HistoryLookup(MontoyaApi api) {
        this.api = Objects.requireNonNull(api);
    }

    ProxyHttpRequestResponse find(int id) {
        List<ProxyHttpRequestResponse> matches = api.proxy().history(item -> item.id() == id);
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("HTTP history ID not found in the current project: " + id);
        }
        if (matches.size() != 1) {
            throw new IllegalStateException("HTTP history ID is not unique in the current project: " + id);
        }
        return matches.get(0);
    }
}
