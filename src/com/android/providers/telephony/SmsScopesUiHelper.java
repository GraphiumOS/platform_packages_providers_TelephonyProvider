/*
 * Copyright (C) 2026 GraphiumOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.providers.telephony;

import static android.ext.smsscopes.SmsScope.TYPE_OWN_MESSAGES;
import static android.ext.smsscopes.SmsScope.TYPE_THREAD;

import android.content.Context;
import android.content.pm.GosPackageState;
import android.database.Cursor;
import android.ext.smsscopes.SmsScope;
import android.ext.smsscopes.SmsScopesApi;
import android.ext.smsscopes.SmsScopesStorage;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.LongSparseArray;

import java.util.ArrayList;

// Helper methods for the SMS Scopes UI in PermissionController. All methods are called with
// cleared calling identity, after the caller was checked to be PermissionController.
class SmsScopesUiHelper {
    private static final int MAX_THREADS = 200;
    private static final int MAX_SNIPPET_LENGTH = 60;

    static Bundle getAppScopesViewModel(Context ctx, String packageName) {
        SmsScopesStorage scopes = SmsScopesStorage.deserialize(
                GosPackageState.get(packageName, ctx.getUser()));
        LongSparseArray<SmsScope> threads = queryThreads(ctx);

        var result = new Bundle();
        for (int type = 0; type < SmsScope.TYPE_COUNT; ++type) {
            long[] ids = scopes.getIds(type);
            var list = new ArrayList<SmsScope>(ids.length);
            for (long id : ids) {
                SmsScope scope = switch (type) {
                    case TYPE_THREAD -> threads.get(id);
                    case TYPE_OWN_MESSAGES -> new SmsScope(type, id,
                            ctx.getString(R.string.smsscopes_own_messages),
                            ctx.getString(R.string.smsscopes_own_messages_summary));
                    default -> throw new IllegalStateException();
                };
                // title == null means that the item was deleted, UI shows it as a missing item
                list.add(scope != null ? scope : new SmsScope(type, id, null, null));
            }
            if (!list.isEmpty()) {
                result.putParcelableArrayList(Integer.toString(type), list);
            }
        }
        return result;
    }

    static Bundle getThreads(Context ctx) {
        var list = new ArrayList<SmsScope>();
        queryThreads(ctx, list);
        var res = new Bundle();
        res.putParcelableArrayList(SmsScopesApi.KEY_RESULT, list);
        return res;
    }

    private static LongSparseArray<SmsScope> queryThreads(Context ctx) {
        return queryThreads(ctx, null);
    }

    /**
     * One entry per conversation: title is the address, summary is the date and the latest
     * message. Entries are also added to {@code ordered}, newest first, if it's not null.
     */
    private static LongSparseArray<SmsScope> queryThreads(Context ctx,
            ArrayList<SmsScope> ordered) {
        var res = new LongSparseArray<SmsScope>();
        Uri uri = Uri.parse("content://mms-sms/conversations");
        try (Cursor c = ctx.getContentResolver().query(uri, null, null, null, "date DESC")) {
            if (c == null) {
                return res;
            }
            int threadIdx = c.getColumnIndex("thread_id");
            int addressIdx = c.getColumnIndex("address");
            int bodyIdx = c.getColumnIndex("body");
            int dateIdx = c.getColumnIndex("date");
            if (threadIdx < 0) {
                return res;
            }
            while (c.moveToNext() && res.size() < MAX_THREADS) {
                long threadId = c.getLong(threadIdx);
                if (res.indexOfKey(threadId) >= 0) {
                    continue;
                }
                String address = addressIdx >= 0 ? c.getString(addressIdx) : null;
                String body = bodyIdx >= 0 ? c.getString(bodyIdx) : null;
                long date = dateIdx >= 0 ? c.getLong(dateIdx) : 0;

                String title = !TextUtils.isEmpty(address) ? address
                        : ctx.getString(R.string.smsscopes_unknown_address);
                var summary = new StringBuilder();
                if (date != 0) {
                    summary.append(DateUtils.formatDateTime(ctx, date,
                            DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_ALL));
                }
                if (!TextUtils.isEmpty(body)) {
                    if (summary.length() != 0) {
                        summary.append(" · ");
                    }
                    summary.append(body.length() > MAX_SNIPPET_LENGTH
                            ? body.substring(0, MAX_SNIPPET_LENGTH) + "…" : body);
                }
                var scope = new SmsScope(TYPE_THREAD, threadId, title, summary.toString());
                res.put(threadId, scope);
                if (ordered != null) {
                    ordered.add(scope);
                }
            }
        }
        return res;
    }
}
