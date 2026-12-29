package cheatcheck.android;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import cheatcheck.core.Source;

/** A file or folder inside a folder the player chose with Android's folder picker. */
final class Picked implements Source {
    private final Context c;
    private final Uri tree;
    private final String id, name, mime;
    private final long size, modified;

    private Picked(Context c, Uri tree, String id, String name, String mime, long size, long modified) {
        this.c = c;
        this.tree = tree;
        this.id = id;
        this.name = name;
        this.mime = mime;
        this.size = size;
        this.modified = modified;
    }

    static Picked root(Context c, Uri tree) {
        return new Picked(c, tree, DocumentsContract.getTreeDocumentId(tree), "", Document.MIME_TYPE_DIR, 0, 0);
    }

    public String name() { return name; }
    public String key() { return tree + "#" + id; }
    public boolean isDir() { return Document.MIME_TYPE_DIR.equals(mime); }
    public long size() { return size; }
    public long modified() { return modified; }

    public InputStream open() throws IOException {
        InputStream in = c.getContentResolver().openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id));
        if (in == null) throw new IOException("Could not open the file");
        return in;
    }

    public List<Source> children() {
        List<Source> out = new ArrayList<>();
        String[] cols = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
        try (Cursor q = c.getContentResolver().query(
                DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)) {
            while (q != null && q.moveToNext()) {
                String n = q.getString(1);
                out.add(new Picked(c, tree, q.getString(0), n == null ? "" : n, q.getString(2), q.getLong(3), q.getLong(4)));
            }
        } catch (RuntimeException e) {
            // The launcher was removed or the folder is gone. The rest of the scan goes on.
        }
        return out;
    }
}
