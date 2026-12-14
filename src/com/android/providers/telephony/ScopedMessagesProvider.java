/*
 * Copyright (C) 2026 GraphiumOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.providers.telephony;

import static android.ext.smsscopes.SmsScope.TYPE_OWN_MESSAGES;
import static android.ext.smsscopes.SmsScope.TYPE_THREAD;

import android.Manifest;
import android.annotation.Nullable;
import android.content.ContentProvider;
import android.content.IContentProvider;
import android.content.pm.GosPackageState;
import android.content.pm.GosPackageStateFlag;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteQueryBuilder;
import android.ext.smsscopes.SmsScopesApi;
import android.ext.smsscopes.SmsScopesStorage;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.text.TextUtils;

import com.android.internal.app.RedirectedContentProvider;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * GraphiumOS SMS Scopes: base class of the read-only message providers for apps that have SMS
 * Scopes enabled. They return only messages of the conversations that the user allowed, and
 * messages that the app wrote itself if the user allowed that. Writes are ignored.
 *
 * <p>The caller's projection, selection and sort order are never passed to the real provider:
 * allowed rows are fetched with a fixed query, copied into a private in-memory database, and the
 * caller's query runs on that copy only. A crafted selection can't reveal other messages.
 *
 * <p>MMS attachments (parts) can't be read.
 */
public abstract class ScopedMessagesProvider extends RedirectedContentProvider {

    static final String COLUMN_THREAD_ID = "thread_id";
    static final String COLUMN_CREATOR = "creator";

    /** The authority of the real provider. */
    abstract String realAuthority();

    /**
     * Rebuilds the URI from known-safe parts, without query parameters.
     *
     * @return null for unsupported URIs, for which an empty cursor is returned
     */
    @Nullable
    abstract Uri sanitizeUri(Uri uri);

    @Override
    public boolean onCreate() {
        authorityOverride = realAuthority();
        super.onCreate();
        return true;
    }

    private volatile ContentProvider cachedProvider;

    ContentProvider realProvider() {
        ContentProvider res = cachedProvider;
        if (res != null) {
            return res;
        }
        synchronized (this) {
            res = cachedProvider;
            if (res == null) {
                IContentProvider iprovider = requireContext().getContentResolver()
                        .acquireProvider(realAuthority());
                res = Objects.requireNonNull(
                        ContentProvider.coerceToLocalContentProvider(iprovider));
                cachedProvider = res;
            }
            return res;
        }
    }

    private GosPackageState getCallerGosPackageState() {
        GosPackageState ps = GosPackageState.get(Objects.requireNonNull(getCallingPackage()),
                requireContext().getUser());
        if (!ps.hasFlag(GosPackageStateFlag.SMS_SCOPES_ENABLED)) {
            throw new SecurityException();
        }
        return ps;
    }

    @Override
    public Cursor queryInner(Uri uri, @Nullable String[] projection, @Nullable String selection,
            @Nullable String[] selectionArgs, @Nullable String sortOrder) {
        GosPackageState ps = getCallerGosPackageState();
        String callerPkg = getCallingPackage();
        SmsScopesStorage storage = SmsScopesStorage.deserialize(ps);
        Uri sanitized = sanitizeUri(uri);

        MatrixCursor allowedRows = Binder.withCleanCallingIdentity(() -> {
            if (sanitized == null) {
                return null;
            }
            try (Cursor c = realProvider().query(sanitized, null, null, null, null)) {
                if (c == null) {
                    return null;
                }
                return filterRows(c, storage.getIds(TYPE_THREAD),
                        storage.getIds(TYPE_OWN_MESSAGES).length != 0 ? callerPkg : null);
            }
        });

        Cursor res;
        if (allowedRows == null) {
            res = new MatrixCursor(projection != null ? projection : new String[] { "_id" });
        } else {
            try (allowedRows) {
                res = queryInMemory(allowedRows, projection, selection, selectionArgs, sortOrder);
            }
        }
        res.setNotificationUri(requireContext().getContentResolver(),
                Uri.parse("content://" + realAuthority()));
        return res;
    }

    /**
     * Copies the rows of {@code c} whose thread is allowed, or that were written by
     * {@code ownMessagesPackage} if it's not null.
     */
    private static MatrixCursor filterRows(Cursor c, long[] allowedThreads,
            @Nullable String ownMessagesPackage) {
        String[] columns = c.getColumnNames();
        var mc = new MatrixCursor(columns);
        int threadIdx = c.getColumnIndex(COLUMN_THREAD_ID);
        int creatorIdx = c.getColumnIndex(COLUMN_CREATOR);
        long[] sortedThreads = allowedThreads.clone();
        Arrays.sort(sortedThreads);

        Object[] row = new Object[columns.length];
        // the provider is called directly, not through Binder: the cursor position might have
        // been moved by the provider
        c.moveToPosition(-1);
        while (c.moveToNext()) {
            boolean allowed = false;
            if (threadIdx >= 0 && !c.isNull(threadIdx)
                    && Arrays.binarySearch(sortedThreads, c.getLong(threadIdx)) >= 0) {
                allowed = true;
            } else if (ownMessagesPackage != null && creatorIdx >= 0
                    && ownMessagesPackage.equals(c.getString(creatorIdx))) {
                allowed = true;
            }
            if (!allowed) {
                continue;
            }
            for (int i = 0; i < columns.length; ++i) {
                row[i] = getValue(c, i);
            }
            mc.addRow(row);
        }
        return mc;
    }

    static Object getValue(Cursor c, int i) {
        return switch (c.getType(i)) {
            case Cursor.FIELD_TYPE_INTEGER -> Long.valueOf(c.getLong(i));
            case Cursor.FIELD_TYPE_FLOAT -> Double.valueOf(c.getDouble(i));
            case Cursor.FIELD_TYPE_STRING -> c.getString(i);
            case Cursor.FIELD_TYPE_BLOB -> c.getBlob(i);
            default -> null;
        };
    }

    private static final String MEM_TABLE = "scoped";

    /** Runs the caller's query on a private in-memory copy of the allowed rows. */
    private static Cursor queryInMemory(MatrixCursor rows, @Nullable String[] projection,
            @Nullable String selection, @Nullable String[] selectionArgs,
            @Nullable String sortOrder) {
        String[] columns = rows.getColumnNames();
        try (SQLiteDatabase db = SQLiteDatabase.create(null)) {
            var create = new StringBuilder("CREATE TABLE " + MEM_TABLE + " (");
            for (int i = 0; i < columns.length; ++i) {
                if (i != 0) {
                    create.append(',');
                }
                create.append('"').append(columns[i].replace("\"", "\"\"")).append('"');
            }
            create.append(')');
            db.execSQL(create.toString());

            var insert = new StringBuilder("INSERT INTO " + MEM_TABLE + " VALUES (");
            for (int i = 0; i < columns.length; ++i) {
                insert.append(i == 0 ? "?" : ",?");
            }
            insert.append(')');
            String insertSql = insert.toString();

            db.beginTransaction();
            try {
                Object[] values = new Object[columns.length];
                rows.moveToPosition(-1);
                while (rows.moveToNext()) {
                    for (int i = 0; i < columns.length; ++i) {
                        values[i] = getValue(rows, i);
                    }
                    db.execSQL(insertSql, values);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }

            var qb = new SQLiteQueryBuilder();
            qb.setTables(MEM_TABLE);
            qb.setStrict(true);
            qb.setStrictGrammar(true);
            try (Cursor c = qb.query(db, projection, selection, selectionArgs, null, null,
                    sortOrder)) {
                String[] resColumns = c.getColumnNames();
                var res = new MatrixCursor(resColumns, c.getCount());
                Object[] row = new Object[resColumns.length];
                while (c.moveToNext()) {
                    for (int i = 0; i < resColumns.length; ++i) {
                        row[i] = getValue(c, i);
                    }
                    res.addRow(row);
                }
                return res;
            }
        }
    }

    /** Builds a URI from path segments that were checked by the subclass. */
    Uri buildUri(List<String> segments) {
        var b = new Uri.Builder().scheme("content").authority(realAuthority());
        for (String s : segments) {
            b.appendPath(s);
        }
        return b.build();
    }

    static boolean isId(String s) {
        return !TextUtils.isEmpty(s) && TextUtils.isDigitsOnly(s);
    }

    @Nullable
    @Override
    public Bundle call(String method, @Nullable String arg, @Nullable Bundle extras) {
        Bundle superRes = super.call(method, arg, extras);
        switch (method) {
            case SmsScopesApi.METHOD_GET_VIEW_MODEL: {
                checkUiCaller();
                Objects.requireNonNull(arg);
                return Binder.withCleanCallingIdentity(() ->
                        SmsScopesUiHelper.getAppScopesViewModel(requireContext(), arg));
            }
            case SmsScopesApi.METHOD_GET_THREADS: {
                checkUiCaller();
                return Binder.withCleanCallingIdentity(() ->
                        SmsScopesUiHelper.getThreads(requireContext()));
            }
        }
        return superRes;
    }

    private void checkUiCaller() {
        // UI is implemented in PermissionController
        requireContext().enforceCallingPermission(Manifest.permission.GRANT_RUNTIME_PERMISSIONS,
                null);
    }
}
