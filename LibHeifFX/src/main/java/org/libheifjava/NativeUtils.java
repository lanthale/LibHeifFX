/*
 * Class NativeUtils is published under the The MIT License:
 *
 * Copyright (c) 2012 Adam Heinrich <adam@adamh.cz>
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package org.libheifjava;

import java.io.*;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Path;
import java.util.Arrays;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.ProviderNotFoundException;
import java.nio.file.StandardCopyOption;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A simple library class which helps with loading dynamic libraries stored in
 * the JAR archive. These libraries usually contain implementation of some
 * methods in native code (using JNI - Java Native Interface).
 *
 * @see
 * <a href="http://adamheinrich.com/blog/2012/how-to-load-native-jni-library-from-jar">http://adamheinrich.com/blog/2012/how-to-load-native-jni-library-from-jar</a>
 * @see
 * <a href="https://github.com/adamheinrich/native-utils">https://github.com/adamheinrich/native-utils</a>
 *
 */
public class NativeUtils {

    /**
     * The minimum length a prefix for a file has to have according to
     * {@link File#createTempFile(String, String)}}.
     */
    private static final int MIN_PREFIX_LENGTH = 3;
    public static final String NATIVE_FOLDER_PATH_PREFIX = "nativeutils";
    public static final String DEFAULT_FOLDER_PREFIX = "libheiffx-";

    /**
     * Temporary directory which will contain the DLLs.
     */
    private static File temporaryDir;

    /**
     * Private constructor - this class will never be instanced
     */
    private NativeUtils() {
    }

    /**
     * Loads library from current JAR archive
     *
     * The file from JAR is copied into the given directory (only if it is
     * missing or different) and the paths are returned; the files are kept
     * for the next start. Method uses String as
     * filename because the pathname is "abstract", not system-dependent.
     *
     * @param tempDir Directory where to place the lib files. On OSX it is no
     * longer allowed to use the temp directory by the system. Instat you have
     * to specify the user directory or on linux the LD_LIBRARAY_PATH directory
     * @param path The path of file inside JAR as absolute path (beginning with
     * '/'), e.g. /package/File.ext
     * @throws IOException If temporary file creation or read/write operation
     * fails
     * @throws IllegalArgumentException If source file (param path) does not
     * exist
     * @throws IllegalArgumentException If the path is not absolute or if the
     * filename is shorter than three characters (restriction of
     * {@link File#createTempFile(java.lang.String, java.lang.String)}).
     * @throws FileNotFoundException If the file could not be found inside the
     * JAR.
     */
    public static String[] loadLibraryFromJar(String tempDir, String... path) throws IOException {
        Logger.getLogger(NativeUtils.class.getName()).log(Level.FINEST, null, "Extracting native lib to " + tempDir + "...");
        if (null == path || !path[0].startsWith("/")) {
            throw new IllegalArgumentException("The path has to be absolute (start with '/').");
        }

        // Obtain filename from path
        String[] parts = path[0].split("/");
        String filename = (parts.length > 1) ? parts[parts.length - 1] : null;

        // Check if the filename is okay
        if (filename == null || filename.length() < MIN_PREFIX_LENGTH) {
            throw new IllegalArgumentException("The filename has to be at least 3 characters long.");
        }

        if (tempDir == null) {
            // Prepare temporary file
            if (temporaryDir == null) {
                temporaryDir = createTempDirectory(NATIVE_FOLDER_PATH_PREFIX);
                //temporaryDir.deleteOnExit();
            }
        } else {
            temporaryDir = new File(tempDir);
            if (temporaryDir.exists() == false) {
                temporaryDir.mkdirs();
                //temporaryDir.deleteOnExit();
            }
        }

        String[] nativeLibs = new String[path.length];
        for (int i = 0; i < path.length; i++) {
            String part = path[i];
            File target = new File(temporaryDir, new File(part).getName());
            extractIfChanged(part, target);
            nativeLibs[i] = target.toString();
        }
        Logger.getLogger(NativeUtils.class.getName()).log(Level.FINEST, null, "Extracting native lib to " + tempDir + "...finished");
        return nativeLibs;
    }

    /**
     * Default directory for the native libs if no directory is given:
     * ${java.io.tmpdir}/libheiffx-&lt;version&gt;. The directory is reused by
     * every start, so the libs are extracted only once per version.
     *
     * @param version version of the native libs (part of the directory name)
     * @return the directory (not yet created)
     */
    public static File defaultDirectory(String version) {
        return new File(System.getProperty("java.io.tmpdir"), DEFAULT_FOLDER_PREFIX + version);
    }

    /**
     * Removes the empty directories "nativeutils*" (and their empty
     * "plugins" sub directory) left in the temp directory by older versions,
     * which created a new directory on every start. Non empty directories are
     * never touched.
     */
    public static void cleanupLegacyTempDirectories() {
        File tmp = new File(System.getProperty("java.io.tmpdir"));
        File[] dirs = tmp.listFiles((dir, name) -> name.startsWith(NATIVE_FOLDER_PATH_PREFIX));
        if (dirs == null) {
            return;
        }
        for (File dir : dirs) {
            if (dir.isDirectory()) {
                new File(dir, "plugins").delete(); // only succeeds if empty
                dir.delete(); // only succeeds if empty
            }
        }
    }

    /**
     * Copies the resource to the target file, but only if the file is missing
     * or has a different content. The file is written to a temporary file in
     * the same directory first and then renamed, so a concurrently starting
     * process never sees a half written lib. An unchanged lib is never
     * rewritten, which is important on Windows where a lib loaded by another
     * running process is locked.
     */
    private static void extractIfChanged(String resource, File target) throws IOException {
        byte[] content;
        try (InputStream is = NativeUtils.class.getResourceAsStream(resource)) {
            if (is == null) {
                Logger.getLogger(NativeUtils.class.getName()).log(Level.SEVERE, "Cannot find lib {0}!", resource);
                throw new FileNotFoundException("File " + resource + " was not found inside JAR.");
            }
            content = is.readAllBytes();
        }
        Path targetPath = target.toPath();
        if (Files.isRegularFile(targetPath) && Files.size(targetPath) == content.length
                && Arrays.equals(Files.readAllBytes(targetPath), content)) {
            return; // already extracted by an earlier start
        }
        Path tmp = Files.createTempFile(targetPath.getParent(), target.getName() + ".", ".tmp");
        try {
            Files.write(tmp, content);
            try {
                Files.move(tmp, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
            Logger.getLogger(NativeUtils.class.getName()).log(Level.FINE, "Extracted native lib {0}", target);
        } catch (IOException e) {
            Logger.getLogger(NativeUtils.class.getName()).log(Level.SEVERE, "Cannot write lib " + target
                    + " (maybe an outdated version is still in use by another process)", e);
            throw e;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean isPosixCompliant() {
        try {
            return FileSystems.getDefault()
                    .supportedFileAttributeViews()
                    .contains("posix");
        } catch (FileSystemNotFoundException
                | ProviderNotFoundException
                | SecurityException e) {
            return false;
        }
    }

    private static File createTempDirectory(String prefix) throws IOException {
        String tempDir = System.getProperty("java.io.tmpdir");
        File generatedDir = new File(tempDir, prefix + System.nanoTime());

        if (!generatedDir.mkdir()) {
            throw new IOException("Failed to create temp directory " + generatedDir.getName());
        }

        return generatedDir;
    }
}
