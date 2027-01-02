package dev.apkbox.bridge;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.system.Os;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Authenticator-owned, non-backed-up credentials. Accounts, their data and visibility
 *  survive restarts; the database never lives in the shared bridge bus directory. */
final class AccountStore {
    private final SQLiteDatabase db;

    AccountStore(Context context) throws Exception {
        File directory = new File(context.getNoBackupFilesDir(), "capdroid-accounts");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("cannot create account store");
        Os.chmod(directory.getPath(), 0700);
        File file = new File(directory, "accounts.db");
        db = SQLiteDatabase.openOrCreateDatabase(file, null);
        Os.chmod(file.getPath(), 0600);
        db.setForeignKeyConstraintsEnabled(true);
        try (Cursor secure = db.rawQuery("PRAGMA secure_delete=ON", null)) {
            if (!secure.moveToFirst() || secure.getInt(0) != 1) throw new IllegalStateException("secure deletion unavailable");
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS accounts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, type TEXT NOT NULL, password TEXT, previous TEXT, UNIQUE(name,type))");
        db.execSQL("CREATE TABLE IF NOT EXISTS items (account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, kind TEXT NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(account_id,kind,key))");
    }

    private String[] where(Account account) { return new String[] {account.name, account.type}; }
    private long id(Account account) {
        try (Cursor cursor = db.rawQuery("SELECT id FROM accounts WHERE name=? AND type=?", where(account))) {
            return cursor.moveToFirst() ? cursor.getLong(0) : -1;
        }
    }

    synchronized boolean has(Account account) { return id(account) >= 0; }

    synchronized boolean add(Account account, String password, android.os.Bundle extras, Map<?, ?> visibility) {
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("name", account.name);
            values.put("type", account.type);
            values.put("password", password);
            long id = db.insertWithOnConflict("accounts", null, values, SQLiteDatabase.CONFLICT_IGNORE);
            if (id == -1) return false;
            if (extras != null) for (String key : extras.keySet()) {
                Object value = extras.get(key);
                if (value instanceof String) set(id, "data", key, (String) value);
            }
            if (visibility != null) for (Map.Entry<?, ?> entry : visibility.entrySet()) {
                if (entry.getKey() instanceof String && entry.getValue() instanceof Integer) visibility(id, (String) entry.getKey(), (Integer) entry.getValue());
            }
            db.setTransactionSuccessful();
            return true;
        } finally { db.endTransaction(); }
    }

    synchronized Account[] list(String type) {
        List<Account> list = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("SELECT name,type FROM accounts" + (type == null ? "" : " WHERE type=?") + " ORDER BY id",
                type == null ? null : new String[] {type})) {
            while (cursor.moveToNext()) list.add(new Account(cursor.getString(0), cursor.getString(1)));
        }
        return list.toArray(new Account[0]);
    }

    synchronized String password(Account account) { return field(account, "password"); }
    synchronized String previous(Account account) { return field(account, "previous"); }
    private String field(Account account, String field) {
        try (Cursor cursor = db.rawQuery("SELECT " + field + " FROM accounts WHERE name=? AND type=?", where(account))) {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        }
    }

    synchronized void password(Account account, String password) {
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("password", password);
            db.update("accounts", values, "name=? AND type=?", where(account));
            db.delete("items", "account_id=? AND kind='token'", new String[] {Long.toString(id(account))});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    synchronized String get(Account account, String kind, String key) {
        if (key == null) return null;
        try (Cursor cursor = db.rawQuery("SELECT value FROM items WHERE account_id=? AND kind=? AND key=?",
                new String[] {Long.toString(id(account)), kind, key})) {
            return cursor.moveToFirst() ? cursor.getString(0) : null;
        }
    }

    synchronized void set(Account account, String kind, String key, String value) { set(id(account), kind, key, value); }
    private void set(long id, String kind, String key, String value) {
        if (id < 0 || key == null) return;
        if (value == null) {
            db.delete("items", "account_id=? AND kind=? AND key=?", new String[] {Long.toString(id), kind, key});
            return;
        }
        ContentValues values = new ContentValues();
        values.put("account_id", id);
        values.put("kind", kind);
        values.put("key", key);
        values.put("value", value);
        db.insertWithOnConflict("items", null, values, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized void invalidate(String type, String token) {
        if (token != null) db.delete("items", "kind='token' AND value=? AND account_id IN (SELECT id FROM accounts WHERE type=?)", new String[] {token, type});
    }

    synchronized boolean remove(Account account) { return db.delete("accounts", "name=? AND type=?", where(account)) != 0; }

    synchronized boolean rename(Account account, String name) {
        if (name == null || name.isEmpty()) return false;
        ContentValues values = new ContentValues();
        values.put("name", name);
        values.put("previous", account.name);
        return db.updateWithOnConflict("accounts", values, "name=? AND type=?", where(account), SQLiteDatabase.CONFLICT_IGNORE) != 0;
    }

    synchronized boolean visibility(Account account, String app, int value) { return visibility(id(account), app, value); }
    private boolean visibility(long id, String app, int value) {
        if (id < 0 || app == null || app.isEmpty() || value < 0 || value > 4) return false;
        set(id, "visibility", app, value == AccountManager.VISIBILITY_UNDEFINED ? null : Integer.toString(value));
        return true;
    }

    synchronized int declaredVisibility(Account account, String app) {
        String value = get(account, "visibility", app);
        return value == null ? AccountManager.VISIBILITY_UNDEFINED : Integer.parseInt(value);
    }

    synchronized Map<String, Integer> visibility(Account account) {
        Map<String, Integer> result = new LinkedHashMap<>();
        try (Cursor cursor = db.rawQuery("SELECT key,value FROM items WHERE account_id=? AND kind='visibility'", new String[] {Long.toString(id(account))})) {
            while (cursor.moveToNext()) result.put(cursor.getString(0), Integer.parseInt(cursor.getString(1)));
        }
        return result;
    }
}
