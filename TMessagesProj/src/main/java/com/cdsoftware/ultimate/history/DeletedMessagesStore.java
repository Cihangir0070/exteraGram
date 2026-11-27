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
    private static final int DB_VERSION = 1;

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
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v1 only. Future versions migrate here; never drop user history.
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
