/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.history;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Persistent list of messages deleted by others, kept in its own database file
 * (ultimate_history.db) so that it survives Telegram cache clearing logic and
 * never conflicts with upstream schema migrations.
 * All methods do disk I/O: call them off the UI thread.
 */
final class DeletedMessagesStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "ultimate_history.db";
    private static final int DB_VERSION = 3;
    /** Earlier versions kept per message; older ones are pruned. */
    private static final int MAX_VERSIONS_PER_MESSAGE = 50;

    DeletedMessagesStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE deleted_messages (" +
                "account INTEGER NOT NULL, " +
                "dialog_id INTEGER NOT NULL, " +
                "message_id INTEGER NOT NULL, " +
                "deleted_at INTEGER NOT NULL, " +
                "PRIMARY KEY (account, dialog_id, message_id))");
        createEdits(db);
    }

    private static void createEdits(SQLiteDatabase db) {
        // One row per earlier version of an edited message (the text before each edit).
        db.execSQL("CREATE TABLE IF NOT EXISTS edited_versions (" +
                "account INTEGER NOT NULL, " +
                "dialog_id INTEGER NOT NULL, " +
                "message_id INTEGER NOT NULL, " +
                "version_date INTEGER NOT NULL, " +
                "text TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS edited_versions_msg ON edited_versions (account, dialog_id, message_id)");
        createEditsUnique(db);
    }

    /** v3: an edit delivered twice must not create two rows. */
    private static void createEditsUnique(SQLiteDatabase db) {
        db.execSQL("DELETE FROM edited_versions WHERE rowid NOT IN (SELECT MIN(rowid) FROM edited_versions " +
                "GROUP BY account, dialog_id, message_id, version_date, text)");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS edited_versions_unique ON edited_versions " +
                "(account, dialog_id, message_id, version_date, text)");
    }

    /** One earlier version of a message. */
    static final class Version {
        final int date;
        final String text;

        Version(int date, String text) {
            this.date = date;
            this.text = text;
        }
    }

    void insertEdit(int account, long dialogId, int messageId, int versionDate, String text) {
        ContentValues v = new ContentValues(5);
        v.put("account", account);
        v.put("dialog_id", dialogId);
        v.put("message_id", messageId);
        v.put("version_date", versionDate);
        v.put("text", text);
        SQLiteDatabase db = getWritableDatabase();
        db.insertWithOnConflict("edited_versions", null, v, SQLiteDatabase.CONFLICT_IGNORE);
        String[] key = {String.valueOf(account), String.valueOf(dialogId), String.valueOf(messageId)};
        db.execSQL("DELETE FROM edited_versions WHERE account = ? AND dialog_id = ? AND message_id = ? AND rowid NOT IN (" +
                "SELECT rowid FROM edited_versions WHERE account = ? AND dialog_id = ? AND message_id = ? " +
                "ORDER BY version_date DESC, rowid DESC LIMIT " + MAX_VERSIONS_PER_MESSAGE + ")",
                new Object[]{key[0], key[1], key[2], key[0], key[1], key[2]});
    }

    void deleteEditsOfDialog(int account, long dialogId) {
        getWritableDatabase().delete("edited_versions", "account = ? AND dialog_id = ?",
                new String[]{String.valueOf(account), String.valueOf(dialogId)});
    }

    void purgeDeleted() {
        getWritableDatabase().delete("deleted_messages", null, null);
    }

    void purgeEdits() {
        getWritableDatabase().delete("edited_versions", null, null);
    }

    List<Version> edits(int account, long dialogId, int messageId) {
        List<Version> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT version_date, text FROM edited_versions WHERE account = ? AND dialog_id = ? AND message_id = ? ORDER BY version_date, rowid",
                new String[]{String.valueOf(account), String.valueOf(dialogId), String.valueOf(messageId)})) {
            while (c.moveToNext()) out.add(new Version(c.getInt(0), c.getString(1)));
        }
        return out;
    }

    void loadEditsInto(DeletedRegistry index) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT DISTINCT account, dialog_id, message_id FROM edited_versions", null)) {
            while (c.moveToNext()) {
                index.mark(c.getInt(0), c.getLong(1), java.util.Collections.singletonList(c.getInt(2)));
            }
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Never drop user history; only add what a version introduced.
        if (oldVersion < 2) createEdits(db);
        if (oldVersion < 3) createEditsUnique(db);
    }

    void insert(int account, long dialogId, Collection<Integer> ids, long nowSeconds) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues v = new ContentValues(4);
            for (Integer id : ids) {
                v.clear();
                v.put("account", account);
                v.put("dialog_id", dialogId);
                v.put("message_id", id);
                v.put("deleted_at", nowSeconds);
                db.insertWithOnConflict("deleted_messages", null, v, SQLiteDatabase.CONFLICT_IGNORE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void deleteDialog(int account, long dialogId) {
        getWritableDatabase().delete("deleted_messages", "account = ? AND dialog_id = ?",
                new String[]{String.valueOf(account), String.valueOf(dialogId)});
    }

    void delete(int account, long dialogId, Collection<Integer> ids) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Integer id : ids) {
                db.delete("deleted_messages", "account = ? AND dialog_id = ? AND message_id = ?",
                        new String[]{String.valueOf(account), String.valueOf(dialogId), String.valueOf(id)});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Loads everything into the registry. Rows are tiny (3 numbers), so this stays small. */
    void loadInto(DeletedRegistry registry) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT account, dialog_id, message_id FROM deleted_messages ORDER BY account, dialog_id", null)) {
            int curAcc = Integer.MIN_VALUE;
            long curDialog = Long.MIN_VALUE;
            List<Integer> batch = new ArrayList<>();
            while (c.moveToNext()) {
                int acc = c.getInt(0);
                long dialog = c.getLong(1);
                if (acc != curAcc || dialog != curDialog) {
                    if (!batch.isEmpty()) registry.mark(curAcc, curDialog, batch);
                    batch = new ArrayList<>();
                    curAcc = acc;
                    curDialog = dialog;
                }
                batch.add(c.getInt(2));
            }
            if (!batch.isEmpty()) registry.mark(curAcc, curDialog, batch);
        }
    }
}
