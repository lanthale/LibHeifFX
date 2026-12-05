/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package org.libheifjava;

import com.drew.imaging.heif.HeifMetadataReader;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.Tag;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;

/**
 * Loads the native libheif lib and process the image in the native space. This
 * is the entry point of the whole libheif lib to be used
 *
 * @author Clemens Lanthaler
 */
public class LibheifImage {

    private static String arch;

    /**
     * Version of the bundled native libheif (also used for the default
     * directory of the native libs: ${java.io.tmpdir}/libheiffx-&lt;version&gt;)
     */
    public static final String LIBHEIF_VERSION = "1.23.7";

    private final String imageFileURL;
    private int imageWidth;
    private int imageHeight;
    private int imageBits;
    private int imageColors;
    private int stride;
    private static String[] loadLibraryFromJar;
    private static String operatingSystem;
    private String cameraModel;
    private LocalDateTime shootingDateTime;
    private static SymbolLookup loaderLookup;

    public LibheifImage(String imageFile) {
        this.imageFileURL = imageFile;
    }

    /**
     * Creates an instance without a file, to decode images from memory with
     * {@link #readPixelDataFromStream(byte[])} or
     * {@link #readArgbPixelDataFromBytes(byte[])}
     */
    public LibheifImage() {
        this.imageFileURL = null;
    }

    // --- libheif 1.23.7: core libs (loaded with System.load in dependency order)
    // and codec libs/plugins (only extracted; libheif loads the plugins itself,
    // they find their dependencies via @loader_path/.. bzw. $ORIGIN/..)
    private static final String[] OSX_ARM64_CORE = {
        "/lib/osx-arm64/libsharpyuv.0.dylib",
        "/lib/osx-arm64/libbrotlicommon.1.dylib",
        "/lib/osx-arm64/libbrotlidec.1.dylib",
        "/lib/osx-arm64/libbrotlienc.1.dylib",
        "/lib/osx-arm64/libheif.1.dylib"
    };
    private static final String[] OSX_ARM64_CODECS = {
        "/lib/osx-arm64/libde265.0.dylib",
        "/lib/osx-arm64/libdav1d.7.dylib",
        "/lib/osx-arm64/libvmaf.3.dylib",
        "/lib/osx-arm64/libaom.3.dylib",
        "/lib/osx-arm64/libjpeg.8.dylib",
        "/lib/osx-arm64/libopenjp2.7.dylib",
        "/lib/osx-arm64/libopenh264.8.dylib",
        "/lib/osx-arm64/libvvdec.3.dylib"
    };
    private static final String[] OSX_ARM64_PLUGINS = {
        "/lib/osx-arm64/plugins/libheif-libde265.so",
        "/lib/osx-arm64/plugins/libheif-dav1d.so",
        "/lib/osx-arm64/plugins/libheif-aomdec.so",
        "/lib/osx-arm64/plugins/libheif-jpegdec.so",
        "/lib/osx-arm64/plugins/libheif-j2kdec.so",
        "/lib/osx-arm64/plugins/libheif-openh264dec.so",
        "/lib/osx-arm64/plugins/libheif-vvdec.so"
    };
    private static final String[] LINUX_X86_64_CORE = {
        "/lib/linux-x86_64/libsharpyuv.so.0",
        "/lib/linux-x86_64/libheif.so.1"
    };
    private static final String[] LINUX_X86_64_CODECS = {
        "/lib/linux-x86_64/libde265.so.0",
        "/lib/linux-x86_64/libdav1d.so.7",
        "/lib/linux-x86_64/libaom.so.3",
        "/lib/linux-x86_64/libjpeg.so.62"
    };
    private static final String[] LINUX_X86_64_PLUGINS = {
        "/lib/linux-x86_64/plugins/libheif-libde265.so",
        "/lib/linux-x86_64/plugins/libheif-dav1d.so",
        "/lib/linux-x86_64/plugins/libheif-aomdec.so",
        "/lib/linux-x86_64/plugins/libheif-jpegdec.so"
    };

    // Windows: MSYS2 UCRT64 build (mingw-w64-ucrt-x86_64-libheif 1.23.7-2), codecs are
    // compiled into libheif.dll (no plugins). Windows does not search the directory of a
    // DLL for its dependencies, therefore the order below is the dependency order.
    private static final String[] WIN_X86_64_CORE = {
        "/lib/win-x86_64/libwinpthread-1.dll",
        "/lib/win-x86_64/libgcc_s_seh-1.dll",
        "/lib/win-x86_64/libstdc++-6.dll",
        "/lib/win-x86_64/libaom.dll",
        "/lib/win-x86_64/libbrotlicommon.dll",
        "/lib/win-x86_64/libbrotlidec.dll",
        "/lib/win-x86_64/libbrotlienc.dll",
        "/lib/win-x86_64/libdav1d-7.dll",
        "/lib/win-x86_64/libde265-0.dll",
        "/lib/win-x86_64/libjpeg-8.dll",
        "/lib/win-x86_64/libcryptopp.dll",
        "/lib/win-x86_64/libkvazaar-7.dll",
        "/lib/win-x86_64/libopenh264-8.dll",
        "/lib/win-x86_64/libopenjp2-7.dll",
        "/lib/win-x86_64/libopenjph-0.33.dll",
        "/lib/win-x86_64/librav1e.dll",
        "/lib/win-x86_64/libsharpyuv-0.dll",
        "/lib/win-x86_64/libSvtAv1Enc-4.dll",
        "/lib/win-x86_64/libx264-165.dll",
        "/lib/win-x86_64/libx265-217.dll",
        "/lib/win-x86_64/libz-1.dll",
        "/lib/win-x86_64/libheif.dll"
    };

    /**
     * Unpacks all native libs and places them in a temp directory and include
     * them in the directory
     *
     * @param tempDir directory where the native libs are placed; null uses
     * the fixed directory ${java.io.tmpdir}/libheiffx-&lt;version&gt; which is
     * reused by every start (the libs are only written if missing or changed)
     * @throws IOException if it is not possible to load/unpack the native libs
     * into a temp directory
     */
    public static synchronized void loadLibs(String tempDir) throws IOException {
        if (loadLibraryFromJar != null) {
            return; // already loaded (e.g. by the JavaFX loader and the ImageIO plugin)
        }
        Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "Init native libs...");
        operatingSystem = System.getProperty("os.name").toUpperCase();
        arch = System.getProperty("os.arch").toUpperCase();
        Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "OS was: " + operatingSystem);
        if (tempDir == null) {
            // fixed directory per libheif version: extracted once, reused by every start
            tempDir = NativeUtils.defaultDirectory(LIBHEIF_VERSION).getAbsolutePath();
            NativeUtils.cleanupLegacyTempDirectories();
        }
        String[] libs = null;
        String[] extractedPlugins = null;
        if (operatingSystem.contains("WIN")) {
            libs = NativeUtils.loadLibraryFromJar(tempDir, WIN_X86_64_CORE);
        } else if (operatingSystem.contains("MAC") && !arch.contains("AARCH64")) {
            libs = NativeUtils.loadLibraryFromJar(tempDir, "/lib/osx-x86_64/libde265.0.dylib", "/lib/osx-x86_64/libx265.199.dylib", "/lib/osx-x86_64/libiconv.2.dylib", "/lib/osx-x86_64/libresolv.9.dylib", "/lib/osx-x86_64/libheif.1.dylib");
        } else if (operatingSystem.contains("MAC") && arch.contains("AARCH64")) {
            libs = NativeUtils.loadLibraryFromJar(tempDir, OSX_ARM64_CORE);
            extractedPlugins = extractCodecsAndPlugins(libs, OSX_ARM64_CODECS, OSX_ARM64_PLUGINS);
        } else if (operatingSystem.contains("NUX")) {
            libs = NativeUtils.loadLibraryFromJar(tempDir, LINUX_X86_64_CORE);
            extractedPlugins = extractCodecsAndPlugins(libs, LINUX_X86_64_CODECS, LINUX_X86_64_PLUGINS);
        }
        if (libs == null) {
            throw new IOException("Unsupported platform: " + operatingSystem + " / " + arch);
        }

        Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "loadLibraryFromJar: " + Arrays.toString(libs) + " , tempdir: " + tempDir);
        for (String strTemp : libs) {
            System.load(strTemp);
        }
        loaderLookup = SymbolLookup.loaderLookup();
        if (extractedPlugins != null) {
            initLibheifWithPlugins(new File(extractedPlugins[0]).getParent());
        }
        // set at the end: only fully loaded libs count as loaded
        loadLibraryFromJar = libs;
        Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "Init native libs...finished");
    }

    /**
     * Extracts the codec libs next to the core libs and the codec plugins into
     * the sub directory "plugins" (the plugins reference their dependencies
     * relative to their own location with "..").
     *
     * @return paths of the extracted plugins
     */
    private static String[] extractCodecsAndPlugins(String[] coreLibs, String[] codecs, String[] plugins) throws IOException {
        File libDir = new File(coreLibs[0]).getParentFile();
        NativeUtils.loadLibraryFromJar(libDir.getAbsolutePath(), codecs);
        return NativeUtils.loadLibraryFromJar(new File(libDir, "plugins").getAbsolutePath(), plugins);
    }

    /**
     * Calls heif_init() and loads the codec plugins from the given directory
     * with heif_load_plugins(). Since libheif 1.14 the decoders (libde265,
     * dav1d, aom, ...) are separate plugins and must be loaded explicitly,
     * because the plugin directory compiled into libheif does not exist on the
     * target system.
     *
     * The functions are not part of the jextract generated bindings
     * (org.libheif.nativ) and are therefore bound here manually.
     */
    private static void initLibheifWithPlugins(String pluginDir) {
        Linker linker = Linker.nativeLinker();
        GroupLayout errorLayout = org.libheif.nativ.heif_error.layout();
        try (Arena arena = Arena.ofConfined()) {
            MethodHandle heifInit = linker.downcallHandle(
                    loaderLookup.findOrThrow("heif_init"),
                    FunctionDescriptor.of(errorLayout, ValueLayout.ADDRESS));
            MemorySegment err = (MemorySegment) heifInit.invokeExact((SegmentAllocator) arena, MemorySegment.NULL);
            logHeifError("heif_init", err);

            MethodHandle heifLoadPlugins = linker.downcallHandle(
                    loaderLookup.findOrThrow("heif_load_plugins"),
                    FunctionDescriptor.of(errorLayout, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            MemorySegment nLoaded = arena.allocate(ValueLayout.JAVA_INT);
            err = (MemorySegment) heifLoadPlugins.invokeExact((SegmentAllocator) arena, arena.allocateFrom(pluginDir), MemorySegment.NULL, nLoaded, 0);
            logHeifError("heif_load_plugins", err);
            Logger.getLogger(LibheifImage.class.getName()).log(Level.FINE, "libheif: {0} plugins loaded from {1}", new Object[]{nLoaded.get(ValueLayout.JAVA_INT, 0), pluginDir});
        } catch (Throwable ex) {
            Logger.getLogger(LibheifImage.class.getName()).log(Level.SEVERE, "Cannot initialize libheif plugins from " + pluginDir, ex);
        }
    }

    private static void logHeifError(String function, MemorySegment err) {
        int code = org.libheif.nativ.heif_error.code(err);
        if (code != 0) {
            MemorySegment msg = org.libheif.nativ.heif_error.message(err);
            String text = msg.equals(MemorySegment.NULL) ? "" : msg.reinterpret(Long.MAX_VALUE).getString(0);
            Logger.getLogger(LibheifImage.class.getName()).log(Level.WARNING, "{0} returned error {1}/{2}: {3}",
                    new Object[]{function, code, org.libheif.nativ.heif_error.subcode(err), text});
        }
    }

    /**
     * Returns true if the native libs are already loaded with
     * {@link #loadLibs(String)}
     *
     * @return true if the native libs are loaded
     */
    public static synchronized boolean isLoaded() {
        return loadLibraryFromJar != null;
    }

    /**
     * Loading the native image from the given stream and give it as byte array
     * back
     *
     * @param sourceFileAsByteArray the stream as array of bytes (raw bytes)
     * @return an array of rgba bytes (R, G, B, A per pixel) of the image which
     * can be feed to the image class
     * @throws IOException if the given byte array cannot be read
     */
    public byte[] readPixelDataFromStream(byte[] sourceFileAsByteArray) throws IOException {
        if (sourceFileAsByteArray == null) {
            throw new IllegalArgumentException("sourceFileAsByteArray == null!");
        }
        int[] data = decode(sourceFileAsByteArray, null);
        byte[] retData = new byte[imageWidth * imageHeight * getNumBands()];
        IntToByte(retData, data, imageWidth * imageHeight);
        return retData;
    }

    /**
     * Decodes the given HEIF/AVIF file content and returns the pixels as ARGB
     * int values (same layout as {@link #readPixelData()}), e.g. for
     * BufferedImage.TYPE_INT_ARGB
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @return ARGB pixels, row by row without padding
     * @throws IOException if the given byte array cannot be decoded
     */
    public int[] readArgbPixelDataFromBytes(byte[] sourceFileAsByteArray) throws IOException {
        if (sourceFileAsByteArray == null) {
            throw new IllegalArgumentException("sourceFileAsByteArray == null!");
        }
        return rgbaToArgb(decode(sourceFileAsByteArray, null));
    }

    /**
     * Decodes the primary image either from memory or from a file into
     * interleaved RGBA, one int per pixel in native (little endian) order
     * (0xAABBGGRR), without row padding.
     */
    private synchronized int[] decode(byte[] bytes, String fileName) throws IOException {
        if (loadLibraryFromJar == null) {
            Logger.getLogger(LibheifImage.class.getName()).log(Level.SEVERE, null, "Please call loadLibs as static method first!");
            throw new IllegalArgumentException("Please call loadLibs as static method first!");
        }
        try (var scope = Arena.ofShared()) {
            MemorySegment ctx = org.libheif.nativ.heif_h.heif_context_alloc();
            MemorySegment handle = MemorySegment.NULL;
            MemorySegment image = MemorySegment.NULL;
            try {
                MemorySegment errorOpening;
                if (bytes != null) {
                    MemorySegment nativeBytes = scope.allocateFrom(ValueLayout.JAVA_BYTE, bytes);
                    errorOpening = org.libheif.nativ.heif_h.heif_context_read_from_memory_without_copy(scope, ctx, nativeBytes, nativeBytes.byteSize(), MemorySegment.NULL);
                } else {
                    errorOpening = org.libheif.nativ.heif_h.heif_context_read_from_file(scope, ctx, scope.allocateFrom(fileName), MemorySegment.NULL);
                }
                checkError(errorOpening, "Cannot open image file because reading of file data is not possible");

                MemorySegment handleSeg = scope.allocate(org.libheif.nativ.heif_h.C_POINTER);
                checkError(org.libheif.nativ.heif_h.heif_context_get_primary_image_handle(scope, ctx, handleSeg),
                        "Cannot open image file because codec is not supported");
                handle = handleSeg.get(ValueLayout.ADDRESS, 0);

                MemorySegment imageSeg = scope.allocate(org.libheif.nativ.heif_h.C_POINTER);
                checkError(org.libheif.nativ.heif_h.heif_decode_image(scope, handle, imageSeg, org.libheif.nativ.heif_h.heif_colorspace_RGB(), org.libheif.nativ.heif_h.heif_chroma_interleaved_RGBA(), MemorySegment.NULL),
                        "Cannot decode image");
                image = imageSeg.get(ValueLayout.ADDRESS, 0);

                int channel = org.libheif.nativ.heif_h.heif_channel_interleaved();
                imageHeight = org.libheif.nativ.heif_h.heif_image_get_height(image, channel);
                imageWidth = org.libheif.nativ.heif_h.heif_image_get_width(image, channel);
                imageBits = org.libheif.nativ.heif_h.heif_image_get_bits_per_pixel(image, channel);
                imageColors = 4;

                MemorySegment strideSegm = scope.allocate(org.libheif.nativ.heif_h.C_INT);
                MemorySegment imageData = org.libheif.nativ.heif_h.heif_image_get_plane_readonly(image, channel, strideSegm);
                stride = strideSegm.get(ValueLayout.JAVA_INT, 0);
                // stride may contain row padding, therefore copy row by row
                MemorySegment plane = imageData.reinterpret((long) stride * imageHeight);
                int[] data = new int[imageWidth * imageHeight];
                for (int y = 0; y < imageHeight; y++) {
                    MemorySegment.copy(plane, ValueLayout.JAVA_INT_UNALIGNED, (long) stride * y, data, y * imageWidth, imageWidth);
                }
                return data;
            } finally {
                if (!image.equals(MemorySegment.NULL)) {
                    org.libheif.nativ.heif_h.heif_image_release(image);
                }
                if (!handle.equals(MemorySegment.NULL)) {
                    org.libheif.nativ.heif_h.heif_image_handle_release(handle);
                }
                org.libheif.nativ.heif_h.heif_context_free(ctx);
            }
        }
    }

    private static void checkError(MemorySegment error, String text) throws IOException {
        int errorcode = org.libheif.nativ.heif_error.code(error);
        if (errorcode != 0) {
            MemorySegment msg = org.libheif.nativ.heif_error.message(error);
            String detail = msg.equals(MemorySegment.NULL) ? "" : ": " + msg.reinterpret(Long.MAX_VALUE).getString(0);
            throw new IOException(text + " (" + errorcode + "/" + org.libheif.nativ.heif_error.subcode(error) + detail + ")!");
        }
    }

    private static int[] rgbaToArgb(int[] data) {
        for (int i = 0; i < data.length; i++) {
            int rgba = data[i];
            int r = (rgba) & 0xFF;
            int g = (rgba >> 8) & 0xFF;
            int b = (rgba >> 16) & 0xFF;
            int a = (rgba >> 24) & 0xFF;
            data[i] = (a << 24 | r << 16 | g << 8 | b);
        }
        return data;
    }

    private int IntToByte(byte arrayDst[], int arrayOrg[], int maxOrg) {
        int i;
        int idxDst;
        int maxDst;
        //
        maxDst = maxOrg * getNumBands();
        //
        if (arrayDst == null) {
            return 0;
        }
        if (arrayOrg == null) {
            return 0;
        }
        if (arrayDst.length < maxDst) {
            return 0;
        }
        if (arrayOrg.length < maxOrg) {
            return 0;
        }
        //
        idxDst = 0;
        for (i = 0; i < maxOrg; i++) {
            // Copia o int, byte a byte.
            arrayDst[idxDst] = (byte) (arrayOrg[i]);
            idxDst++;
            arrayDst[idxDst] = (byte) (arrayOrg[i] >> 8);
            idxDst++;
            arrayDst[idxDst] = (byte) (arrayOrg[i] >> 16);
            idxDst++;
            arrayDst[idxDst] = (byte) (arrayOrg[i] >> 24);
            idxDst++;
        }
        //
        return idxDst;
    }

    /**
     * Reads from give URL as string the file. Please use before constructor
     * LibrawImage(String imageFile)
     *
     * @return int array of RGB values which can be further processed
     * @throws IOException if the given file cannot be read
     */
    public synchronized int[] readPixelData() throws IOException {
        if (imageFileURL == null) {
            throw new IllegalArgumentException("imageFileURL == null!");
        }
        return rgbaToArgb(decode(null, imageFileURL));
    }

    /**
     * Convert RGB byte array to the corresponding INT values for javafx
     *
     * @param rawBytes byte array of RGB bytes
     * @return an int array of the RGB bytes
     */
    private synchronized int[] convertToINT(byte[] rawBytes) {
        int[] raw = new int[rawBytes.length * 4 / 3];
        for (int j = 0; j < rawBytes.length / 3; j++) {
            raw[j] = 0xFF000000
                    | ((rawBytes[3 * j + 0] & 0xFF) << 16)
                    | ((rawBytes[3 * j + 1] & 0xFF) << 8)
                    | ((rawBytes[3 * j + 2] & 0xFF));
        }
        return raw;
    }

    /**
     * Retrievs for the given file in the constructor the metadata Important:
     * The timestamps are in EpocheInSeconds and not milliseconds
     *
     * @return Hashmap of all meta data
     * @throws IOException
     */
    public HashMap<String, String> getMetaData() throws IOException {
        if (imageFileURL == null) {
            Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "imageFileURL == null! " + imageFileURL);
            throw new IllegalArgumentException("imageFileURL == null!");
        }
        if (loadLibraryFromJar == null) {
            Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "Please call loadLibs as static method first!");
            throw new IllegalArgumentException("Please call loadLibs as static method first!");
        }
        HashMap<String, String> retMap = new HashMap<>();
        Metadata metadata;
        FileInputStream in = new FileInputStream(new File(imageFileURL));
        metadata = HeifMetadataReader.readMetadata(in);
        String invalidTagNames = "Red TRC;Green TRC;Blue TRC";
        for (Directory directory : metadata.getDirectories()) {
            for (Tag tag : directory.getTags()) {
                if (!invalidTagNames.contains(tag.getTagName())) {
                    retMap.put(tag.getTagName(), tag.getDescription());
                }
            }
        }
        return retMap;
    }

    /**
     * URL of the given file
     *
     * @return the URL to be read by readPixelData
     */
    public String getImageFileURL() {
        return imageFileURL;
    }

    /**
     * Gets the width of the native image
     *
     * @return width as short (int) of the native image
     */
    public int getImageWidth() {
        Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "Native image width " + imageWidth);
        return imageWidth;
    }

    /**
     * Gets the height of the given image
     *
     * @return height as short (int) of the given image
     */
    public int getImageHeight() {
        Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "Native image height " + imageHeight);
        return imageHeight;
    }

    /**
     * Image bit depth (e.g. 16bit, 8 bit, ...)
     *
     * @return the image bits
     */
    public int getImageBits() {
        Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "Native image bits " + imageBits);
        return imageBits;
    }

    /**
     * Image colors
     *
     * @return if RGB or ARGB (3 or 4 color model)
     */
    public int getImageColors() {
        Logger.getLogger(LibheifImage.class.getName()).log(Level.FINEST, null, "Native image colors " + imageColors);
        return imageColors;
    }

    /**
     * One line of the native image
     *
     * @return line of the image
     */
    public int getStride() {
        return stride;
    }

    /**
     * same as getStride but without the including the width of the image
     *
     * @return numBands
     */
    public int getNumBands() {
        return (imageBits / 8);
    }

    public String getCameraModel() {
        return cameraModel;
    }

    public LocalDateTime getShootingDateTime() {
        return shootingDateTime;
    }

    /**
     * String representation of the image
     *
     * @return debug string which values are stored in the class
     */
    @Override
    public String toString() {
        return "LibHeifImage{" + "imageFileURL=" + imageFileURL + ", imageWidth=" + imageWidth + ", imageHeight=" + imageHeight + ", imageBits=" + imageBits + ", imageColors=" + imageColors + ", stride=" + stride + '}';
    }

}
