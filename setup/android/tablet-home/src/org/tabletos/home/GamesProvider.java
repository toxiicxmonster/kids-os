package org.tabletos.home;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/**
 * The apps the parents moved into the Games app (web page, Apps tab), for the
 * Games app to show as tiles: one "pkg" column, read-only. Guarded by a
 * signature permission, so only our own apps can read it.
 *
 *   content://org.tabletos.home.games/apps
 */
public class GamesProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        MatrixCursor rows = new MatrixCursor(new String[] {"pkg"});
        Context context = getContext();
        if (context == null) {
            return rows;
        }
        for (String pkg : HomeActivity.inGames(
                context.getSharedPreferences(HomeActivity.PREFS, Context.MODE_PRIVATE))) {
            rows.addRow(new Object[] {pkg});
        }
        return rows;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read-only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException("read-only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException("read-only");
    }
}
