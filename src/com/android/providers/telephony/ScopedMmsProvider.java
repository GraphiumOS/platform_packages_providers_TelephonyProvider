/*
 * Copyright (C) 2026 GraphiumOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.providers.telephony;

import android.net.Uri;

import java.util.List;
import java.util.Set;

/**
 * SMS Scopes: scoped version of the "mms" provider. Only message rows are returned; parts
 * (attachments) and addresses aren't available.
 */
public class ScopedMmsProvider extends ScopedMessagesProvider {
    // mms, mms/<box>, mms/#, mms/<box>/#
    private static final Set<String> BOXES = Set.of("inbox", "sent", "drafts", "outbox");

    @Override
    public boolean onCreate() {
        TAG = "ScopedMmsProvider";
        return super.onCreate();
    }

    @Override
    String realAuthority() {
        return "mms";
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
