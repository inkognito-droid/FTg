
package bin.mt.file.content;

import android.content.ContentResolver;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MTDataFilesProvider extends DocumentsProvider {

    private static final String ROOT_DATA = "data";
    private static final String ROOT_ANDROID_DATA = "android_data";

    private static final String[] ROOT_COLUMNS = {
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_MIME_TYPES
    };

    private static final String[] DOCUMENT_COLUMNS = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS
    };

    private String packageName;
    private String authority;
    private File dataDir;
    private File androidDataDir;

    @Override
    public boolean onCreate() {
        packageName = getContext().getPackageName();
        authority = packageName + ".MTDataFilesProvider";

        dataDir = getContext().getFilesDir().getParentFile();

        File externalFiles = getContext().getExternalFilesDir(null);
        if (externalFiles != null) {
            androidDataDir = externalFiles.getParentFile();
        }

        return dataDir != null;
    }

    private String getAppLabel() {
        return getContext().getApplicationInfo()
                .loadLabel(getContext().getPackageManager())
                .toString();
    }

    private FileNotFoundException error(String message, Throwable cause) {
        FileNotFoundException exception = new FileNotFoundException(message);
        if (cause != null) {
            exception.initCause(cause);
        }
        return exception;
    }

    private boolean isSymlink(File file) throws FileNotFoundException {
        try {
            android.system.StructStat stat = Os.lstat(file.getAbsolutePath());
            return (stat.st_mode & OsConstants.S_IFMT) == OsConstants.S_IFLNK;
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.ENOENT) {
                return false;
            }
            throw error("Cannot inspect file", e);
        }
    }

    private boolean existsNoFollow(File file) throws FileNotFoundException {
        try {
            Os.lstat(file.getAbsolutePath());
            return true;
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.ENOENT) {
                return false;
            }
            throw error("Cannot inspect file", e);
        }
    }

    private File getRoot(String rootId) throws FileNotFoundException {
        File root;

        if (ROOT_DATA.equals(rootId)) {
            root = dataDir;
        } else if (ROOT_ANDROID_DATA.equals(rootId)) {
            root = androidDataDir;
        } else {
            throw new FileNotFoundException("Unknown root");
        }

        if (root == null || isSymlink(root) || !root.exists() || !root.isDirectory()) {
            throw new FileNotFoundException("Root unavailable");
        }

        try {
            return root.getCanonicalFile();
        } catch (IOException e) {
            throw error("Cannot access root", e);
        }
    }

    private static void add(
            MatrixCursor.RowBuilder row,
            MatrixCursor cursor,
            String column,
            Object value
    ) {
        int index = cursor.getColumnIndex(column);
        if (index >= 0) {
            row.add(column, value);
        }
    }

    private String createDocumentId(String rootId, File file)
            throws FileNotFoundException {
        if (isSymlink(file)) {
            throw new FileNotFoundException("Symbolic link");
        }

        try {
            File root = getRoot(rootId);
            String rootPath = root.getCanonicalPath();
            String filePath = file.getCanonicalPath();

            if (filePath.equals(rootPath)) {
                return packageName + "/" + rootId;
            }

            if (!filePath.startsWith(rootPath + File.separator)) {
                throw new FileNotFoundException("Outside root");
            }

            String relative = filePath.substring(rootPath.length() + 1)
                    .replace(File.separatorChar, '/');

            return packageName + "/" + rootId + "/" + relative;
        } catch (IOException e) {
            throw error("Invalid path", e);
        }
    }

    private Document resolve(String documentId) throws FileNotFoundException {
        String prefix = packageName + "/";
        if (documentId == null || !documentId.startsWith(prefix)) {
            throw new FileNotFoundException("Unknown document");
        }

        String relative = documentId.substring(prefix.length());
        int separator = relative.indexOf('/');

        String rootId = separator < 0 ? relative : relative.substring(0, separator);
        String subPath = separator < 0 ? "" : relative.substring(separator + 1);

        File root = getRoot(rootId);
        File file = root;

        if (!subPath.isEmpty()) {
            String[] parts = subPath.split("/", -1);
            for (String part : parts) {
                if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                    throw new FileNotFoundException("Invalid path");
                }

                file = new File(file, part);
                if (isSymlink(file)) {
                    throw new FileNotFoundException("Symbolic links are not supported");
                }
            }
        }

        try {
            String rootPath = root.getCanonicalPath();
            String filePath = file.getCanonicalPath();

            if (!filePath.equals(rootPath)
                    && !filePath.startsWith(rootPath + File.separator)) {
                throw new FileNotFoundException("Outside root");
            }

            return new Document(rootId, root, file);
        } catch (IOException e) {
            throw error("Invalid path", e);
        }
    }

    private Uri documentUri(String documentId) {
        return DocumentsContract.buildDocumentUri(authority, documentId);
    }

    private Uri childrenUri(String documentId) {
        return DocumentsContract.buildChildDocumentsUri(authority, documentId);
    }

    private void notifyChildrenChanged(String parentDocumentId) {
        getContext().getContentResolver().notifyChange(
                childrenUri(parentDocumentId), null, false);
    }

    private void notifyDocumentChanged(String documentId) {
        getContext().getContentResolver().notifyChange(
                documentUri(documentId), null, false);
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(
                projection != null ? projection : ROOT_COLUMNS);

        MatrixCursor.RowBuilder row = cursor.newRow();
        add(row, cursor, DocumentsContract.Root.COLUMN_ROOT_ID, packageName);
        add(row, cursor, DocumentsContract.Root.COLUMN_DOCUMENT_ID, packageName);
        add(row, cursor, DocumentsContract.Root.COLUMN_TITLE, getAppLabel());
        add(row, cursor, DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.FLAG_LOCAL_ONLY
                        | DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD);
        add(row, cursor, DocumentsContract.Root.COLUMN_MIME_TYPES, "*/*");

        cursor.setNotificationUri(
                getContext().getContentResolver(),
                DocumentsContract.buildRootsUri(authority));
        return cursor;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection)
            throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(
                projection != null ? projection : DOCUMENT_COLUMNS);

        if (packageName.equals(documentId)) {
            addDocumentRow(cursor, packageName, getAppLabel(), true, null, true);
        } else {
            Document document = resolve(documentId);
            if (!document.file.exists()) {
                throw new FileNotFoundException("Document not found");
            }

            String name = document.file.equals(document.root)
                    ? document.rootId : document.file.getName();

            addDocumentRow(cursor, documentId, name,
                    document.file.isDirectory(), document.file,
                    document.file.equals(document.root));
        }

        cursor.setNotificationUri(
                getContext().getContentResolver(), documentUri(documentId));
        return cursor;
    }

    @Override
    public Cursor queryChildDocuments(
            String parentDocumentId,
            String[] projection,
            String sortOrder
    ) throws FileNotFoundException {
        return queryChildren(parentDocumentId, projection, null);
    }

    @Override
    public Cursor queryChildDocuments(
            String parentDocumentId,
            String[] projection,
            Bundle queryArgs
    ) throws FileNotFoundException {
        return queryChildren(parentDocumentId, projection, queryArgs);
    }

    private Cursor queryChildren(
            String parentDocumentId,
            String[] projection,
            Bundle queryArgs
    ) throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(
                projection != null ? projection : DOCUMENT_COLUMNS);

        List<File> children = new ArrayList<>();
        String rootId;

        if (packageName.equals(parentDocumentId)) {
            rootId = null;

            if (dataDir != null && dataDir.exists()
                    && dataDir.isDirectory() && !isSymlink(dataDir)) {
                children.add(dataDir);
            }

            if (androidDataDir != null && androidDataDir.exists()
                    && androidDataDir.isDirectory() && !isSymlink(androidDataDir)) {
                children.add(androidDataDir);
            }
        } else {
            Document parent = resolve(parentDocumentId);
            if (!parent.file.isDirectory()) {
                throw new FileNotFoundException("Not a directory");
            }

            File[] files = parent.file.listFiles();
            if (files == null) {
                throw new FileNotFoundException("Cannot list directory");
            }

            for (File child : files) {
                if (!isSymlink(child)) {
                    children.add(child);
                }
            }
            rootId = parent.rootId;
        }

        final String[] sortColumns = queryArgs == null
                ? null
                : queryArgs.getStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS);

        final int sortDirection = queryArgs == null
                ? ContentResolver.QUERY_SORT_DIRECTION_ASCENDING
                : queryArgs.getInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,
                        ContentResolver.QUERY_SORT_DIRECTION_ASCENDING);

        final boolean descending =
                sortDirection == ContentResolver.QUERY_SORT_DIRECTION_DESCENDING;

        children.sort((first, second) -> {
            int result = 0;

            if (sortColumns != null) {
                for (String column : sortColumns) {
                    result = compareByColumn(first, second, column);
                    if (result != 0) {
                        break;
                    }
                }
            } else {
                result = first.getName().compareToIgnoreCase(second.getName());
            }

            if (result == 0) {
                result = first.getName().compareToIgnoreCase(second.getName());
            }

            return descending ? -result : result;
        });

        int offset = queryArgs == null ? 0
                : Math.max(0, queryArgs.getInt(ContentResolver.QUERY_ARG_OFFSET, 0));
        int limit = queryArgs == null ? Integer.MAX_VALUE
                : queryArgs.getInt(ContentResolver.QUERY_ARG_LIMIT, Integer.MAX_VALUE);

        if (limit < 0) {
            limit = Integer.MAX_VALUE;
        }

        int start = Math.min(offset, children.size());
        long requestedEnd = (long) start + limit;
        int end = (int) Math.min(children.size(), requestedEnd);

        for (int i = start; i < end; i++) {
            File child = children.get(i);
            String id = rootId == null
                    ? packageName + "/" + (child.equals(dataDir)
                        ? ROOT_DATA : ROOT_ANDROID_DATA)
                    : createDocumentId(rootId, child);

            String name = rootId == null
                    ? (child.equals(dataDir) ? ROOT_DATA : ROOT_ANDROID_DATA)
                    : child.getName();

            addDocumentRow(cursor, id, name, child.isDirectory(), child,
                    rootId == null);
        }

        if (queryArgs != null) {
            Bundle extras = new Bundle();
            ArrayList<String> honored = new ArrayList<>();

            if (sortColumns != null) {
                honored.add(ContentResolver.QUERY_ARG_SORT_COLUMNS);
            }
            if (queryArgs.containsKey(ContentResolver.QUERY_ARG_SORT_DIRECTION)) {
                honored.add(ContentResolver.QUERY_ARG_SORT_DIRECTION);
            }
            if (queryArgs.containsKey(ContentResolver.QUERY_ARG_OFFSET)) {
                honored.add(ContentResolver.QUERY_ARG_OFFSET);
            }
            if (queryArgs.containsKey(ContentResolver.QUERY_ARG_LIMIT)) {
                honored.add(ContentResolver.QUERY_ARG_LIMIT);
            }

            if (!honored.isEmpty()) {
                extras.putStringArray(ContentResolver.EXTRA_HONORED_ARGS,
                        honored.toArray(new String[0]));
            }
            cursor.setExtras(extras);
        }

        cursor.setNotificationUri(
                getContext().getContentResolver(), childrenUri(parentDocumentId));
        return cursor;
    }

    private int compareByColumn(File first, File second, String column) {
        if (DocumentsContract.Document.COLUMN_DISPLAY_NAME.equals(column)) {
            return first.getName().compareToIgnoreCase(second.getName());
        }
        if (DocumentsContract.Document.COLUMN_LAST_MODIFIED.equals(column)) {
            return Long.compare(first.lastModified(), second.lastModified());
        }
        if (DocumentsContract.Document.COLUMN_SIZE.equals(column)) {
            return Long.compare(first.isFile() ? first.length() : 0L,
                    second.isFile() ? second.length() : 0L);
        }
        if (DocumentsContract.Document.COLUMN_MIME_TYPE.equals(column)) {
            return getMimeType(first.getName()).compareTo(
                    getMimeType(second.getName()));
        }
        return 0;
    }

    private void addDocumentRow(
            MatrixCursor cursor,
            String id,
            String name,
            boolean directory,
            File file,
            boolean root
    ) {
        MatrixCursor.RowBuilder row = cursor.newRow();

        add(row, cursor, DocumentsContract.Document.COLUMN_DOCUMENT_ID, id);
        add(row, cursor, DocumentsContract.Document.COLUMN_DISPLAY_NAME, name);
        add(row, cursor, DocumentsContract.Document.COLUMN_MIME_TYPE,
                directory ? DocumentsContract.Document.MIME_TYPE_DIR : getMimeType(name));
        add(row, cursor, DocumentsContract.Document.COLUMN_SIZE,
                file != null && file.isFile() ? file.length() : 0L);
        add(row, cursor, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                file != null ? file.lastModified() : 0L);

        int flags = 0;
        if (directory && file != null && file.canWrite()) {
            flags |= DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE;
        }

        if (!root && file != null) {
            File parent = file.getParentFile();
            if (parent != null && parent.canWrite()) {
                flags |= DocumentsContract.Document.FLAG_SUPPORTS_DELETE;
                flags |= DocumentsContract.Document.FLAG_SUPPORTS_RENAME;
            }
            if (!directory && file.canWrite()) {
                flags |= DocumentsContract.Document.FLAG_SUPPORTS_WRITE;
            }
        }

        add(row, cursor, DocumentsContract.Document.COLUMN_FLAGS, flags);
    }

    @Override
    public String getDocumentType(String documentId) throws FileNotFoundException {
        if (packageName.equals(documentId)) {
            return DocumentsContract.Document.MIME_TYPE_DIR;
        }

        Document document = resolve(documentId);
        if (!document.file.exists()) {
            throw new FileNotFoundException("Document not found");
        }

        return document.file.isDirectory()
                ? DocumentsContract.Document.MIME_TYPE_DIR
                : getMimeType(document.file.getName());
    }

    @Override
    public ParcelFileDescriptor openDocument(
            String documentId,
            String mode,
            CancellationSignal signal
    ) throws FileNotFoundException {
        if (mode == null || mode.isEmpty()) {
            throw new FileNotFoundException("Invalid mode");
        }

        Document document = resolve(documentId);
        if (isSymlink(document.file) || !document.file.exists()
                || !document.file.isFile()) {
            throw new FileNotFoundException("Not a regular file");
        }

        if (mode.contains("r") && !document.file.canRead()) {
            throw new FileNotFoundException("Read not allowed");
        }
        if (mode.contains("w") && !document.file.canWrite()) {
            throw new FileNotFoundException("Write not allowed");
        }

        if (signal != null) {
            signal.throwIfCanceled();
        }

        try {
            return ParcelFileDescriptor.open(
                    document.file, ParcelFileDescriptor.parseMode(mode));
        } catch (IllegalArgumentException e) {
            throw error("Invalid mode", e);
        }
    }

    @Override
    public String createDocument(
            String parentDocumentId,
            String mimeType,
            String displayName
    ) throws FileNotFoundException {
        validateName(displayName);

        Document parent = resolve(parentDocumentId);
        if (!parent.file.isDirectory() || !parent.file.canWrite()
                || isSymlink(parent.file)) {
            throw new FileNotFoundException("Cannot write to directory");
        }

        File target = new File(parent.file, displayName);
        if (existsNoFollow(target)) {
            throw new FileNotFoundException("Already exists");
        }

        try {
            boolean created = DocumentsContract.Document.MIME_TYPE_DIR.equals(mimeType)
                    ? target.mkdir() : target.createNewFile();

            if (!created) {
                throw new FileNotFoundException("Creation failed");
            }

            String newId = createDocumentId(parent.rootId, target);
            notifyChildrenChanged(parentDocumentId);
            notifyDocumentChanged(newId);
            return newId;
        } catch (IOException e) {
            throw error("Creation failed", e);
        }
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        Document document = resolve(documentId);
        if (document.file.equals(document.root)) {
            throw new FileNotFoundException("Cannot delete root");
        }

        File parent = document.file.getParentFile();
        if (parent == null || !parent.canWrite()) {
            throw new FileNotFoundException("Delete not allowed");
        }

        String parentId = createDocumentId(document.rootId, parent);
        deleteRecursively(document.file);
        notifyChildrenChanged(parentId);
        notifyDocumentChanged(documentId);
    }

    @Override
    public String renameDocument(String documentId, String displayName)
            throws FileNotFoundException {
        validateName(displayName);

        Document document = resolve(documentId);
        if (document.file.equals(document.root)) {
            throw new FileNotFoundException("Cannot rename root");
        }

        if (displayName.equals(document.file.getName())) {
            return documentId;
        }

        File parent = document.file.getParentFile();
        if (parent == null || !parent.canWrite()) {
            throw new FileNotFoundException("Rename not allowed");
        }

        File target = new File(parent, displayName);
        if (existsNoFollow(target)) {
            throw new FileNotFoundException("Target already exists");
        }

        if (!document.file.renameTo(target)) {
            throw new FileNotFoundException("Rename failed");
        }

        String newId = createDocumentId(document.rootId, target);
        String parentId = createDocumentId(document.rootId, parent);
        notifyChildrenChanged(parentId);
        notifyDocumentChanged(documentId);
        notifyDocumentChanged(newId);
        return newId;
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            if (packageName.equals(parentDocumentId)) {
                resolve(documentId);
                return true;
            }

            if (parentDocumentId.equals(documentId)) {
                return false;
            }

            Document parent = resolve(parentDocumentId);
            Document child = resolve(documentId);

            if (!parent.rootId.equals(child.rootId)
                    || !parent.file.isDirectory() || !child.file.exists()) {
                return false;
            }

            String parentPath = parent.file.getCanonicalPath();
            String childPath = child.file.getCanonicalPath();
            return childPath.startsWith(parentPath + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    private void deleteRecursively(File file) throws FileNotFoundException {
        if (!existsNoFollow(file)) {
            throw new FileNotFoundException("Document not found");
        }

        if (isSymlink(file)) {
            if (!file.delete()) {
                throw new FileNotFoundException("Delete failed");
            }
            return;
        }

        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) {
                throw new FileNotFoundException("Cannot list directory");
            }
            for (File child : children) {
                deleteRecursively(child);
            }
        }

        if (!file.delete()) {
            throw new FileNotFoundException("Delete failed");
        }
    }

    private void validateName(String name) throws FileNotFoundException {
        if (name == null || name.trim().isEmpty()
                || ".".equals(name) || "..".equals(name)
                || name.contains("/") || name.contains("\\")
                || name.indexOf('\0') >= 0) {
            throw new FileNotFoundException("Invalid name");
        }
    }

    private String getMimeType(String name) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mime = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(extension);
            if (mime != null) {
                return mime;
            }
        }
        return "application/octet-stream";
    }

    private static class Document {
        final String rootId;
        final File root;
        final File file;

        Document(String rootId, File root, File file) {
            this.rootId = rootId;
            this.root = root;
            this.file = file;
        }
    }
}
