package bin.mt.file.content;

import android.content.ContentResolver;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

public class MTDataFilesProvider extends DocumentsProvider {

    private static final String ROOT_ID = "root";
    private static final String DATA_ID = "data";
    private static final String ANDROID_DATA_ID = "android_data";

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

    private File getDataRoot() {
        return getContext().getDataDir();
    }

    private File getAndroidDataRoot() {
        File external = getContext().getExternalFilesDir(null);

        if (external != null && external.getParentFile() != null) {
            return external.getParentFile();
        }

        return new File(
                Environment.getExternalStorageDirectory(),
                "Android/data/" + getContext().getPackageName()
        );
    }

    private File getRoot(String rootId) throws FileNotFoundException {
        File root;

        if (DATA_ID.equals(rootId)) {
            root = getDataRoot();
        } else if (ANDROID_DATA_ID.equals(rootId)) {
            root = getAndroidDataRoot();
        } else {
            throw new FileNotFoundException("Unknown root");
        }

        try {
            return root.getCanonicalFile();
        } catch (IOException e) {
            throw new FileNotFoundException("Cannot access root");
        }
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(
                projection != null ? projection : ROOT_COLUMNS
        );

        MatrixCursor.RowBuilder row = cursor.newRow();
        row.add(DocumentsContract.Root.COLUMN_ROOT_ID, "aligram");
        row.add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, ROOT_ID);
        row.add(DocumentsContract.Root.COLUMN_TITLE, "Aligram");
        row.add(
                DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.FLAG_LOCAL_ONLY
                        | DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
        );
        row.add(DocumentsContract.Root.COLUMN_MIME_TYPES, "*/*");

        return cursor;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection)
            throws FileNotFoundException {

        MatrixCursor cursor = new MatrixCursor(
                projection != null ? projection : DOCUMENT_COLUMNS
        );

        if (ROOT_ID.equals(documentId)) {
            addRow(cursor, ROOT_ID, "Aligram", true, null, false);
            return cursor;
        }

        ResolvedDocument document = resolve(documentId);

        addRow(
                cursor,
                documentId,
                document.file.equals(document.root)
                        ? document.rootId
                        : document.file.getName(),
                document.file.isDirectory(),
                document.file,
                !document.file.equals(document.root)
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

        if (ROOT_ID.equals(parentDocumentId)) {
            addRow(cursor, DATA_ID, "data", true, getDataRoot(), false);
            addRow(
                    cursor,
                    ANDROID_DATA_ID,
                    "android_data",
                    true,
                    getAndroidDataRoot(),
                    false
            );
            return cursor;
        }

        ResolvedDocument parent = resolve(parentDocumentId);

        if (!parent.file.isDirectory()) {
            throw new FileNotFoundException("Not a directory");
        }

        File[] children = parent.file.listFiles();

        if (children == null) {
            return cursor;
        }

        for (File child : children) {
            try {
                String childId = createId(parent.rootId, child);

                addRow(
                        cursor,
                        childId,
                        child.getName(),
                        child.isDirectory(),
                        child,
                        true
                );
            } catch (IOException ignored) {
                // Пропускаем недоступные файлы.
            }
        }

        return cursor;
    }

    @Override
    public String getDocumentType(String documentId)
            throws FileNotFoundException {

        if (ROOT_ID.equals(documentId)) {
            return DocumentsContract.Document.MIME_TYPE_DIR;
        }

        ResolvedDocument document = resolve(documentId);

        if (document.file.isDirectory()) {
            return DocumentsContract.Document.MIME_TYPE_DIR;
        }

        return getMimeType(document.file.getName());
    }

    @Override
    public ParcelFileDescriptor openDocument(
            String documentId,
            String mode,
            android.os.CancellationSignal signal
    ) throws FileNotFoundException {

        ResolvedDocument document = resolve(documentId);

        if (!document.file.isFile()) {
            throw new FileNotFoundException("Not a file");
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

        ResolvedDocument parent = resolve(parentDocumentId);

        if (!parent.file.isDirectory()) {
            throw new FileNotFoundException("Not a directory");
        }

        File target = new File(parent.file, displayName);
        ensureSafe(parent.rootId, target);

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

            return createId(parent.rootId, target);

        } catch (IOException e) {
            throw new FileNotFoundException("Creation failed");
        }
    }

    @Override
    public void deleteDocument(String documentId)
            throws FileNotFoundException {

        ResolvedDocument document = resolve(documentId);

        if (document.file.equals(document.root)) {
            throw new FileNotFoundException("Cannot delete root");
        }

        deleteRecursively(document.file);
    }

    @Override
    public String renameDocument(
            String documentId,
            String displayName
    ) throws FileNotFoundException {

        validateName(displayName);

        ResolvedDocument document = resolve(documentId);

        if (document.file.equals(document.root)) {
            throw new FileNotFoundException("Cannot rename root");
        }

        File parent = document.file.getParentFile();

        if (parent == null) {
            throw new FileNotFoundException("Invalid parent");
        }

        File target = new File(parent, displayName);
        ensureSafe(document.rootId, target);

        if (target.exists()) {
            throw new FileNotFoundException("Already exists");
        }

        if (!document.file.renameTo(target)) {
            throw new FileNotFoundException("Rename failed");
        }

        try {
            return createId(document.rootId, target);
        } catch (IOException e) {
            throw new FileNotFoundException("Invalid renamed file");
        }
    }

    @Override
    public String moveDocument(
            String sourceDocumentId,
            String sourceParentDocumentId,
            String targetParentDocumentId
    ) throws FileNotFoundException {

        ResolvedDocument source = resolve(sourceDocumentId);
        ResolvedDocument sourceParent = resolve(sourceParentDocumentId);
        ResolvedDocument targetParent = resolve(targetParentDocumentId);

        if (source.file.equals(source.root)) {
            throw new FileNotFoundException("Cannot move root");
        }

        if (!source.rootId.equals(sourceParent.rootId)
                || !source.rootId.equals(targetParent.rootId)) {
            throw new FileNotFoundException("Cross-root move not allowed");
        }

        if (!source.file.getParentFile().equals(sourceParent.file)) {
            throw new FileNotFoundException("Invalid source parent");
        }

        if (!targetParent.file.isDirectory()) {
            throw new FileNotFoundException("Invalid target parent");
        }

        File target = new File(
                targetParent.file,
                source.file.getName()
        );

        ensureSafe(source.rootId, target);

        if (target.exists()) {
            throw new FileNotFoundException("Target exists");
        }

        if (!source.file.renameTo(target)) {
            throw new FileNotFoundException("Move failed");
        }

        try {
            return createId(source.rootId, target);
        } catch (IOException e) {
            throw new FileNotFoundException("Invalid moved file");
        }
    }

    @Override
    public boolean isChildDocument(
            String parentDocumentId,
            String documentId
    ) {
        try {
            if (ROOT_ID.equals(parentDocumentId)) {
                resolve(documentId);
                return true;
            }

            ResolvedDocument parent = resolve(parentDocumentId);
            ResolvedDocument child = resolve(documentId);

            if (!parent.rootId.equals(child.rootId)) {
                return false;
            }

            String parentPath = parent.file.getCanonicalPath();
            String childPath = child.file.getCanonicalPath();

            return childPath.startsWith(parentPath + File.separator);

        } catch (Exception e) {
            return false;
        }
    }

    private void addRow(
            MatrixCursor cursor,
            String id,
            String name,
            boolean directory,
            File file,
            boolean allowActions
    ) {
        MatrixCursor.RowBuilder row = cursor.newRow();

        row.add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, id);
        row.add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, name);
        row.add(
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                directory
                        ? DocumentsContract.Document.MIME_TYPE_DIR
                        : getMimeType(name)
        );
        row.add(
                DocumentsContract.Document.COLUMN_SIZE,
                file != null && file.isFile() ? file.length() : 0
        );
        row.add(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                file != null ? file.lastModified() : 0
        );

        int flags = 0;

        if (allowActions) {
            flags = DocumentsContract.Document.FLAG_SUPPORTS_DELETE
                    | DocumentsContract.Document.FLAG_SUPPORTS_RENAME;

            if (directory) {
                flags |= DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE;
            } else {
                flags |= DocumentsContract.Document.FLAG_SUPPORTS_WRITE;
            }
        }

        row.add(DocumentsContract.Document.COLUMN_FLAGS, flags);
    }

    private String getMimeType(String name) {
        int dot = name.lastIndexOf('.');

        if (dot >= 0 && dot < name.length() - 1) {
            String extension = name.substring(dot + 1).toLowerCase();
            String mime = android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(extension);

            if (mime != null) {
                return mime;
            }
        }

        return "application/octet-stream";
    }

    private ResolvedDocument resolve(String documentId)
            throws FileNotFoundException {

        String rootId;
        String relative;

        if (DATA_ID.equals(documentId)
                || documentId.startsWith(DATA_ID + "/")) {
            rootId = DATA_ID;
            relative = documentId.length() > DATA_ID.length()
                    ? documentId.substring(DATA_ID.length() + 1)
                    : "";
        } else if (ANDROID_DATA_ID.equals(documentId)
                || documentId.startsWith(ANDROID_DATA_ID + "/")) {
            rootId = ANDROID_DATA_ID;
            relative = documentId.length() > ANDROID_DATA_ID.length()
                    ? documentId.substring(ANDROID_DATA_ID.length() + 1)
                    : "";
        } else {
            throw new FileNotFoundException("Unknown document");
        }

        File root = getRoot(rootId);
        File file = root;

        if (!relative.isEmpty()) {
            String[] parts = relative.split("/");

            for (String part : parts) {
                if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                    throw new FileNotFoundException("Invalid path");
                }

                file = new File(file, part);
            }
        }

        ensureSafe(rootId, file);

        return new ResolvedDocument(rootId, root, file);
    }

    private String createId(String rootId, File file)
            throws IOException {

        File root = getRoot(rootId);
        String rootPath = root.getCanonicalPath();
        String filePath = file.getCanonicalPath();

        if (filePath.equals(rootPath)) {
            return rootId;
        }

        if (!filePath.startsWith(rootPath + File.separator)) {
            throw new IOException("Outside root");
        }

        String relative = filePath.substring(rootPath.length() + 1)
                .replace(File.separatorChar, '/');

        return rootId + "/" + relative;
    }

    private void ensureSafe(String rootId, File file)
            throws FileNotFoundException {

        try {
            File root = getRoot(rootId);
            String rootPath = root.getCanonicalPath();
            String filePath = file.getCanonicalPath();

            if (!filePath.equals(rootPath)
                    && !filePath.startsWith(rootPath + File.separator)) {
                throw new FileNotFoundException("Outside root");
            }

            checkNoSymlinks(root, file);

        } catch (IOException e) {
            if (e instanceof FileNotFoundException) {
                throw (FileNotFoundException) e;
            }

            throw new FileNotFoundException("Invalid path");
        }
    }

    private void checkNoSymlinks(File root, File target)
            throws IOException {

        String rootPath = root.getCanonicalPath();
        String targetPath = target.getAbsolutePath();

        if (!targetPath.equals(rootPath)
                && !targetPath.startsWith(rootPath + File.separator)) {
            throw new IOException("Outside root");
        }

        File current = root;
        checkNotSymlink(current);

        String relative = targetPath.equals(rootPath)
                ? ""
                : targetPath.substring(rootPath.length() + 1);

        if (relative.isEmpty()) {
            return;
        }

        String[] parts = relative.split(File.separator);

        for (String part : parts) {
            current = new File(current, part);

            if (!current.exists()) {
                break;
            }

            checkNotSymlink(current);
        }
    }

    private void checkNotSymlink(File file) throws IOException {
        try {
            int type = Os.lstat(file.getAbsolutePath()).st_mode
                    & OsConstants.S_IFMT;

            if (type == OsConstants.S_IFLNK) {
                throw new IOException("Symbolic link");
            }
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.ENOENT) {
                throw new IOException(e);
            }
        }
    }

    private void validateName(String name)
            throws FileNotFoundException {

        if (name == null || name.trim().isEmpty()
                || ".".equals(name) || "..".equals(name)
                || name.contains("/") || name.contains("\\")
                || name.indexOf('\0') >= 0) {
            throw new FileNotFoundException("Invalid name");
        }
    }

    private void deleteRecursively(File file)
            throws FileNotFoundException {

        boolean directory;

        try {
            int type = Os.lstat(file.getAbsolutePath()).st_mode
                    & OsConstants.S_IFMT;
            directory = type == OsConstants.S_IFDIR;
        } catch (ErrnoException e) {
            throw new FileNotFoundException("Cannot inspect file");
        }

        if (directory) {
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

    private static class ResolvedDocument {
        final String rootId;
        final File root;
        final File file;

        ResolvedDocument(String rootId, File root, File file) {
            this.rootId = rootId;
            this.root = root;
            this.file = file;
        }
    }
      }
