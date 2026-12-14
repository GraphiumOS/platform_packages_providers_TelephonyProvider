/*
 * Copyright (C) 2026 GraphiumOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.providers.telephony;

import android.net.Uri;

import java.util.List;
import java.util.Set;

/** SMS Scopes: scoped version of the "sms" provider. */
public class ScopedSmsProvider extends ScopedMessagesProvider {
    // sms, sms/<box>, sms/#, sms/<box>/#
    private static final Set<String> BOXES = Set.of(
            "inbox", "sent", "draft", "outbox", "failed", "queued", "conversations");

    @Override
    public boolean onCreate() {
        TAG = "ScopedSmsProvider";
        return super.onCreate();
    }

    @Override
    String realAuthority() {
        return "sms";
    }

    @Override
    Uri sanitizeUri(Uri uri) {
        List<String> s = uri.getPathSegments();
        int n = s.size();
        if (n == 0) {
            return buildUri(s);
        }
        if (n == 1 && (BOXES.contains(s.get(0)) || isId(s.get(0)))) {
            return buildUri(s);
        }
        if (n == 2 && BOXES.contains(s.get(0)) && isId(s.get(1))) {
            return buildUri(s);
        }
        return null;
    }
}
