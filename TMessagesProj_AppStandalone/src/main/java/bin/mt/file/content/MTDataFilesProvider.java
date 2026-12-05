
package bin.mt.file.content;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Locale;

public class MTDataFilesProvider extends DocumentsProvider {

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
    private File dataDir;
    private File androidDataDir;

    @Override
    public boolean onCreate() {
        packageName = getContext().getPackageName();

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

    private File getRoot(String rootId)
            throws FileNotFoundException {

        File root;

        if ("data".equals(rootId)) {
            root = dataDir;
        } else if ("android_data".equals(rootId)) {
            root = androidDataDir;
        } else {
            throw new FileNotFoundException("Unknown root");
        }

        if (root == null || !root.exists() || !root.isDirectory()) {
            throw new FileNotFoundException("Root unavailable");
        }

        try {
            return root.getCanonicalFile();
        } catch (IOException e) {
            throw new FileNotFoundException("Cannot access root");
        }
    }

    private boolean isSymlink(File file) {
        try {
            android.system.StructStat stat =
                    Os.lstat(file.getAbsolutePath());

            return (stat.st_mode & OsConstants.S_IFMT)
                    == OsConstants.S_IFLNK;

        } catch (ErrnoException e) {
            return false;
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
            row.add(index, value);
        }
    }

    private String createDocumentId(
            String rootId,
            File file
    ) throws FileNotFoundException {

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

            String relative = filePath.substring(
                    rootPath.length() + 1
            ).replace(File.separatorChar, '/');

            return packageName + "/" + rootId + "/" + relative;

        } catch (IOException e) {
            throw new FileNotFoundException("Invalid path");
        }
    }

    private Document resolve(String documentId)
            throws FileNotFoundException {

        String prefix = packageName + "/";

        if (documentId == null || !documentId.startsWith(prefix)) {
            throw new FileNotFoundException("Unknown document");
        }

        String relative = documentId.substring(prefix.length());

        int separator = relative.indexOf('/');

        String rootId = separator < 0
                ? relative
                : relative.substring(0, separator);

        String subPath = separator < 0
                ? ""
                : relative.substring(separator + 1);

        File root = getRoot(rootId);
        File file = root;

        if (!subPath.isEmpty()) {
            String[] parts = subPath.split("/");

            for (String part : parts) {
                if (part.isEmpty()
                        || ".".equals(part)
                        || "..".equals(part)) {
                    throw new FileNotFoundException("Invalid path");
                }

                file = new File(file, part);

                if (isSymlink(file)) {
                    throw new FileNotFoundException(
                            "Symbolic links are not supported"
                    );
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
            throw new FileNotFoundException("Invalid path");
        }
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(
                projection != null ? projection : ROOT_COLUMNS
        );

        MatrixCursor.RowBuilder row = cursor.newRow();

        add(row, cursor,
                DocumentsContract.Root.COLUMN_ROOT_ID,
                packageName);

        add(row, cursor,
                DocumentsContract.Root.COLUMN_DOCUMENT_ID,
                packageName);

        add(row, cursor,
                DocumentsContract.Root.COLUMN_TITLE,
                getAppLabel());

        add(row, cursor,
                DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.FLAG_LOCAL_ONLY
                        | DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD);

        add(row, cursor,
                DocumentsContract.Root.COLUMN_MIME_TYPES,
                "*/*");

        return cursor;
    }

    @Override
    public Cursor queryDocument(
            String documentId,
            String[] projection
    ) throws FileNotFoundException {

        MatrixCursor cursor = new MatrixCursor(
                projection != null ? projection : DOCUMENT_COLUMNS
        );

        if (packageName.equals(documentId)) {
            addDocumentRow(
                    cursor,
                    packageName,
                    getAppLabel(),
                    true,
                    null,
                    true
            );

            return cursor;
        }

        Document document = resolve(documentId);

        if (!document.file.exists()) {
            throw new FileNotFoundException("Document not found");
        }

        String name = document.file.equals(document.root)
                ? document.rootId
                : document.file.getName();

        addDocumentRow(
                cursor,
                documentId,
                name,
                document.file.isDirectory(),
                document.file,
                document.file.equals(document.root)
        );

        return cursor;
    }

    @Override
    public Cursor queryChildDocuments(
            String parentDocumentId,
            String[] projection,
            String sortOrder
    ) throws FileNotFoundException {

        MatrixCursor cursor = new MatrixCursor(
                projection != null ? projection : DOCUMENT_COLUMNS
        );

        if (packageName.equals(parentDocumentId)) {

            if (dataDir != null
                    && dataDir.exists()
                    && dataDir.isDirectory()) {

                addDocumentRow(
                        cursor,
                        packageName + "/data",
                        "data",
                        true,
                        dataDir,
                        true
                );
            }

            if (androidDataDir != null
                    && androidDataDir.exists()
                    && androidDataDir.isDirectory()) {

                addDocumentRow(
                        cursor,
                        packageName + "/android_data",
                        "android_data",
                        true,
                        androidDataDir,
                        true
                );
            }

            return cursor;
        }

        Document parent = resolve(parentDocumentId);

        if (!parent.file.isDirectory()) {
            throw new FileNotFoundException("Not a directory");
        }

        File[] children = parent.file.listFiles();

        if (children == null) {
            return cursor;
        }

        for (File child : children) {

            if (isSymlink(child)) {
                continue;
            }

            String childId = createDocumentId(
                    parent.rootId,
                    child
            );

            addDocumentRow(
                    cursor,
                    childId,
                    child.getName(),
                    child.isDirectory(),
                    child,
                    false
            );
        }

        return cursor;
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

        add(row, cursor,
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                id);

        add(row, cursor,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                name);

        add(row, cursor,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                directory
                        ? DocumentsContract.Document.MIME_TYPE_DIR
                        : getMimeType(name));

        add(row, cursor,
                DocumentsContract.Document.COLUMN_SIZE,
                file != null && file.isFile()
                        ? file.length()
                        : 0L);

        add(row, cursor,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                file != null ? file.lastModified() : 0L);

        int flags = 0;

        if (directory) {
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

        add(row, cursor,
                DocumentsContract.Document.COLUMN_FLAGS,
                flags);
    }

    @Override
    public String getDocumentType(String documentId)
            throws FileNotFoundException {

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

        Document document = resolve(documentId);

        if (!document.file.exists() || !document.file.isFile()) {
            throw new FileNotFoundException("Not a file");
        }

        if (mode != null
                && mode.contains("w")
                && !document.file.canWrite()) {
            throw new FileNotFoundException("Write not allowed");
        }

        if (signal != null) {
            signal.throwIfCanceled();
        }

        return ParcelFileDescriptor.open(
                document.file,
                ParcelFileDescriptor.parseMode(mode)
        );
    }

    @Override
    public String createDocument(
            String parentDocumentId,
            String mimeType,
            String displayName
    ) throws FileNotFoundException {

        validateName(displayName);

        Document parent = resolve(parentDocumentId);

        if (!parent.file.isDirectory() || !parent.file.canWrite()) {
            throw new FileNotFoundException("Cannot write to directory");
        }

        File target = new File(parent.file, displayName);

        if (target.exists()) {
            throw new FileNotFoundException("Already exists");
        }

        try {
            boolean created;

            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mimeType)) {
                created = target.mkdir();
            } else {
                created = target.createNewFile();
            }

            if (!created) {
                throw new FileNotFoundException("Creation failed");
            }

            return createDocumentId(parent.rootId, target);

        } catch (IOException e) {
            throw new FileNotFoundException("Creation failed");
        }
    }

    @Override
    public void deleteDocument(String documentId)
            throws FileNotFoundException {

        Document document = resolve(documentId);

        if (document.file.equals(document.root)) {
            throw new FileNotFoundException("Cannot delete root");
        }

        File parent = document.file.getParentFile();

        if (parent == null || !parent.canWrite()) {
            throw new FileNotFoundException("Delete not allowed");
        }

        deleteRecursively(document.file);
    }

    @Override
    public String renameDocument(
            String documentId,
            String displayName
    ) throws FileNotFoundException {

        validateName(displayName);

        Document document = resolve(documentId);

        if (document.file.equals(document.root)) {
            throw new FileNotFoundException("Cannot rename root");
        }

        File parent = document.file.getParentFile();

        if (parent == null || !parent.canWrite()) {
            throw new FileNotFoundException("Rename not allowed");
        }

        File target = new File(parent, displayName);

        if (target.exists() || !document.file.renameTo(target)) {
            throw new FileNotFoundException("Rename failed");
        }

        return createDocumentId(document.rootId, target);
    }

    @Override
    public boolean isChildDocument(
            String parentDocumentId,
            String documentId
    ) {
        try {
            if (packageName.equals(parentDocumentId)) {
                resolve(documentId);
                return true;
            }

            Document parent = resolve(parentDocumentId);
            Document child = resolve(documentId);

            if (!parent.rootId.equals(child.rootId)) {
                return false;
            }

            String parentPath = parent.file.getCanonicalPath();
            String childPath = child.file.getCanonicalPath();

            return childPath.startsWith(
                    parentPath + File.separator
            );

        } catch (Exception e) {
            return false;
        }
    }

    private void deleteRecursively(File file)
            throws FileNotFoundException {

        if (isSymlink(file)) {
            if (!file.delete()) {
                throw new FileNotFoundException("Delete failed");
            }
            return;
        }

        if (file.isDirectory()) {
            File[] children = file.listFiles();

            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }

        if (!file.delete()) {
            throw new FileNotFoundException("Delete failed");
        }
    }

    private void validateName(String name)
            throws FileNotFoundException {

        if (name == null
                || name.trim().isEmpty()
                || ".".equals(name)
                || "..".equals(name)
                || name.contains("/")
                || name.contains("\\")
                || name.indexOf('\0') >= 0) {

            throw new FileNotFoundException("Invalid name");
        }
    }

    private String getMimeType(String name) {
        int dot = name.lastIndexOf('.');

        if (dot >= 0 && dot < name.length() - 1) {
            String extension = name.substring(dot + 1)
                    .toLowerCase(Locale.ROOT);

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
