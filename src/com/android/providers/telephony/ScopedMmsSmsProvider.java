/*
 * Copyright (C) 2026 GraphiumOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.providers.telephony;

import android.net.Uri;

import java.util.List;

/**
 * SMS Scopes: scoped version of the combined "mms-sms" provider. Supports the conversation list
 * and the messages of a conversation.
 */
public class ScopedMmsSmsProvider extends ScopedMessagesProvider {

    @Override
    public boolean onCreate() {
        TAG = "ScopedMmsSmsProvider";
        return super.onCreate();
    }

    @Override
    String realAuthority() {
        return "mms-sms";
    }

    @Override
    Uri sanitizeUri(Uri uri) {
        List<String> s = uri.getPathSegments();
        int n = s.size();
        // conversations, conversations/#, complete-conversations
        if (n == 1 && ("conversations".equals(s.get(0))
                || "complete-conversations".equals(s.get(0)))) {
            return buildUri(s);
        }
        if (n == 2 && "conversations".equals(s.get(0)) && isId(s.get(1))) {
            return buildUri(s);
        }
        return null;
    }
}
