package com.apkbuilder.studio;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 只给系统安装器用的只读 ContentProvider：把构建出来的 APK 以 content:// 暴露出去。
 *
 * Android 7.0 起跨进程传 file:// URI 会抛 FileUriExposedException，所以不能直接把
 * 路径塞进 Intent；这个 provider 不导出（exported=false），只在我们自己
 * grantUriPermission 之后给安装器临时读权限。
 */
public final class ApkProvider extends ContentProvider {

    public static final String AUTHORITY = "com.apkbuilder.studio.apks";
    public static final String MIME_APK = "application/vnd.android.package-archive";

    public static Uri uriFor(File apk) {
        /* appendPath 会自己编码，别提前 Uri.encode（会变成 %252F） */
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("apk")
                .appendPath(apk.getAbsolutePath())
                .build();
    }

    private static File fileOf(Uri uri) throws FileNotFoundException {
        String p = uri.getLastPathSegment();
        if (p == null || p.isEmpty()) throw new FileNotFoundException("bad uri: " + uri);
        File f = new File(p);
        if (!f.isFile()) throw new FileNotFoundException(p);
        return f;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(fileOf(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return MIME_APK;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        try {
            File f = fileOf(uri);
            String[] cols = projection != null ? projection
                    : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor c = new MatrixCursor(cols, 1);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
                else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
                else row[i] = null;
            }
            c.addRow(row);
            return c;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
