package org.libheifjava;

import com.drew.imaging.heif.HeifMetadataReader;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.Tag;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Set;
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

    private static final Logger LOG = Logger.getLogger(LibheifImage.class.getName());

    /** ICC curve tags of metadata-extractor which only contain binary garbage as description */
    private static final Set<String> IGNORED_TAG_NAMES = Set.of("Red TRC", "Green TRC", "Blue TRC");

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
        LOG.finest("Init native libs...");
        operatingSystem = System.getProperty("os.name").toUpperCase();
        arch = System.getProperty("os.arch").toUpperCase();
        LOG.log(Level.FINEST, "OS: {0}, arch: {1}", new Object[]{operatingSystem, arch});
        if (tempDir == null) {
            // fixed directory per libheif version: extracted once, reused by every start
            tempDir = NativeUtils.defaultDirectory(LIBHEIF_VERSION).getAbsolutePath();
            NativeUtils.cleanupLegacyTempDirectories();
        }
        checkPlatformLibsPresent(operatingSystem, arch);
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

        if (LOG.isLoggable(Level.FINEST)) {
            LOG.log(Level.FINEST, "loadLibraryFromJar: {0}, tempdir: {1}", new Object[]{Arrays.toString(libs), tempDir});
        }
        for (String strTemp : libs) {
            System.load(strTemp);
        }
        loaderLookup = SymbolLookup.loaderLookup();
        initLibheif(extractedPlugins == null ? null : new File(extractedPlugins[0]).getParent());
        checkRuntime();
        // set at the end: only fully loaded libs count as loaded
        loadLibraryFromJar = libs;
        LOG.finest("Init native libs...finished");
    }

    /**
     * Checks that the jar contains the native libs of this platform: the
     * platform jars (Maven classifier osx-arm64, osx-x86_64, linux-x86_64,
     * win-x86_64) contain only the libs of one platform, the jar with the
     * classifier "all" the libs of all platforms.
     */
    private static void checkPlatformLibsPresent(String os, String arch) throws IOException {
        String platform;
        if (os.contains("WIN")) {
            platform = "win-x86_64";
        } else if (os.contains("MAC")) {
            platform = arch.contains("AARCH64") ? "osx-arm64" : "osx-x86_64";
        } else if (os.contains("NUX")) {
            platform = "linux-x86_64";
        } else {
            return; // reported as unsupported platform
        }
        String marker = switch (platform) {
            case "win-x86_64" -> WIN_X86_64_CORE[WIN_X86_64_CORE.length - 1];
            case "osx-arm64" -> OSX_ARM64_CORE[OSX_ARM64_CORE.length - 1];
            case "linux-x86_64" -> LINUX_X86_64_CORE[LINUX_X86_64_CORE.length - 1];
            default -> "/lib/osx-x86_64/libheif.1.dylib";
        };
        if (LibheifImage.class.getResource(marker) == null) {
            throw new IOException("The native libs for " + platform + " are not part of this LibHeifFX jar. "
                    + "Use the jar with the classifier '" + platform + "' or 'all' (all platforms).");
        }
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
     * Calls heif_init() (on every platform) and, if a plugin directory is
     * given, loads the codec plugins from it with heif_load_plugins(). Since
     * libheif 1.14 the decoders (libde265, dav1d, aom, ...) are separate
     * plugins and must be loaded explicitly, because the plugin directory
     * compiled into libheif does not exist on the target system.
     *
     * The functions are not part of the jextract generated bindings
     * (org.libheif.nativ) and are therefore bound here manually.
     *
     * @param pluginDir directory of the extracted plugins or null if the
     * codecs are compiled into libheif
     * @throws IOException if libheif cannot be initialized or no plugin could
     * be loaded
     */
    private static void initLibheif(String pluginDir) throws IOException {
        Linker linker = Linker.nativeLinker();
        GroupLayout errorLayout = org.libheif.nativ.heif_error.layout();
        try (Arena arena = Arena.ofConfined()) {
            var heifInitSymbol = loaderLookup.find("heif_init");
            if (heifInitSymbol.isPresent()) {
                MethodHandle heifInit = linker.downcallHandle(heifInitSymbol.get(),
                        FunctionDescriptor.of(errorLayout, ValueLayout.ADDRESS));
                MemorySegment err = (MemorySegment) heifInit.invokeExact((SegmentAllocator) arena, MemorySegment.NULL);
                checkError(err, "heif_init failed");
            } else {
                LOG.warning("heif_init not found: the bundled libheif is older than 1.13");
            }
            if (pluginDir == null) {
                return;
            }
            MethodHandle heifLoadPlugins = linker.downcallHandle(
                    loaderLookup.findOrThrow("heif_load_plugins"),
                    FunctionDescriptor.of(errorLayout, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            MemorySegment nLoaded = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment err = (MemorySegment) heifLoadPlugins.invokeExact((SegmentAllocator) arena, arena.allocateFrom(pluginDir), MemorySegment.NULL, nLoaded, 0);
            int loaded = nLoaded.get(ValueLayout.JAVA_INT, 0);
            if (loaded == 0) {
                checkError(err, "Cannot load libheif plugins from " + pluginDir);
                throw new IOException("No libheif codec plugin could be loaded from " + pluginDir);
            }
            // some plugins may fail (e.g. missing optional dependency), the others still work
            logHeifError("heif_load_plugins", err);
            LOG.log(Level.FINE, "libheif: {0} plugins loaded from {1}", new Object[]{loaded, pluginDir});
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Cannot initialize libheif" + (pluginDir == null ? "" : " plugins from " + pluginDir), ex);
        }
    }

    /**
     * Logs the version of the loaded libheif and warns if it differs from
     * {@link #LIBHEIF_VERSION} or if decoders for HEIC/AVIF are missing.
     */
    private static void checkRuntime() {
        try {
            String version = org.libheif.nativ.heif_h.heif_get_version().reinterpret(Long.MAX_VALUE).getString(0);
            if (!LIBHEIF_VERSION.equals(version)) {
                LOG.log(Level.WARNING, "Loaded libheif {0} differs from the expected version {1}", new Object[]{version, LIBHEIF_VERSION});
            } else {
                LOG.log(Level.FINE, "libheif {0} loaded", version);
            }
            boolean hevc = org.libheif.nativ.heif_h.heif_have_decoder_for_format(org.libheif.nativ.heif_h.heif_compression_HEVC()) != 0;
            boolean av1 = org.libheif.nativ.heif_h.heif_have_decoder_for_format(org.libheif.nativ.heif_h.heif_compression_AV1()) != 0;
            if (!hevc || !av1) {
                LOG.log(Level.WARNING, "libheif decoders available: HEIC/HEVC={0}, AVIF/AV1={1}", new Object[]{hevc, av1});
            }
        } catch (Throwable ex) {
            // only diagnostics (e.g. symbol missing in an older libheif)
            LOG.log(Level.FINE, "Cannot query libheif version/decoders", ex);
        }
    }

    static void logHeifError(String function, MemorySegment err) {
        int code = org.libheif.nativ.heif_error.code(err);
        if (code != 0) {
            MemorySegment msg = org.libheif.nativ.heif_error.message(err);
            String text = msg.equals(MemorySegment.NULL) ? "" : msg.reinterpret(Long.MAX_VALUE).getString(0).strip();
            LOG.log(Level.WARNING, "{0} returned error {1}/{2}: {3}",
                    new Object[]{function, code, org.libheif.nativ.heif_error.subcode(err), text});
        }
    }

    /**
     * @return the lookup of the loaded native libs (for manually bound
     * functions, e.g. {@link HeifSequenceBindings})
     */
    static SymbolLookup symbolLookup() {
        if (loaderLookup == null) {
            throw new IllegalStateException("Please call LibheifImage.loadLibs as static method first!");
        }
        return loaderLookup;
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

    // --- configuration (applies to every new decoding) ---

    /** Maximum pixels of an RGBA byte array: (2^31 - 9) / 4 */
    private static final long MAX_JAVA_ARRAY_PIXELS = (Integer.MAX_VALUE - 8) / 4;

    private static volatile int maxDecodingThreads = Runtime.getRuntime().availableProcessors();
    private static volatile long maxImagePixels = MAX_JAVA_ARRAY_PIXELS;

    /**
     * Sets the maximum number of threads libheif uses to decode the tiles of
     * a grid image in parallel (iPhone HEICs consist of 512x512 tiles).
     * Default: number of available processors.
     *
     * @param threads number of threads, &gt;= 1
     */
    public static void setMaxDecodingThreads(int threads) {
        if (threads < 1) {
            throw new IllegalArgumentException("threads < 1: " + threads);
        }
        maxDecodingThreads = threads;
    }

    /**
     * @return maximum number of threads for decoding one image
     */
    public static int getMaxDecodingThreads() {
        return maxDecodingThreads;
    }

    /**
     * Sets the maximum image size in pixels libheif accepts (security limit
     * against "decompression bombs"). Larger images are rejected with a
     * {@link HeifException} ({@link HeifException#isSecurityLimitExceeded()})
     * before any memory is allocated for the pixels. Default and maximum:
     * the largest image that fits into a Java RGBA byte array (~536 MPixel).
     *
     * @param pixels maximum number of pixels (width * height), &gt; 0
     */
    public static void setMaxImagePixels(long pixels) {
        if (pixels <= 0) {
            throw new IllegalArgumentException("pixels <= 0: " + pixels);
        }
        maxImagePixels = Math.min(pixels, MAX_JAVA_ARRAY_PIXELS);
    }

    /**
     * @return maximum image size in pixels
     */
    public static long getMaxImagePixels() {
        return maxImagePixels;
    }

    private static volatile boolean convertToSrgb = true;

    /**
     * Enables/disables the conversion of images with an embedded ICC profile
     * (e.g. Display P3 of iPhone photos) to sRGB. Default: enabled, because
     * Java2D, ImageIO and JavaFX assume sRGB pixels; without conversion the
     * colors of wide gamut images look washed out.
     * <p>
     * Note: only ICC profiles are converted. Images that only declare their
     * color space with nclx (common for AVIF) are returned unconverted.
     *
     * @param convert true to convert to sRGB
     */
    public static void setConvertToSrgb(boolean convert) {
        convertToSrgb = convert;
    }

    /**
     * @return true if images with an ICC profile are converted to sRGB
     */
    public static boolean isConvertToSrgb() {
        return convertToSrgb;
    }

    private static volatile int maxSequenceFrames = 1000;

    /**
     * Sets the maximum number of frames read from an image sequence
     * (animation/video); further frames are ignored. Protects against
     * running out of memory, e.g. in JavaFX, which keeps all frames of an
     * animation in memory. Default: 1000.
     *
     * @param frames maximum number of frames, &gt;= 1
     */
    public static void setMaxSequenceFrames(int frames) {
        if (frames < 1) {
            throw new IllegalArgumentException("frames < 1: " + frames);
        }
        maxSequenceFrames = frames;
    }

    /**
     * @return maximum number of frames read from an image sequence
     */
    public static int getMaxSequenceFrames() {
        return maxSequenceFrames;
    }

    private HeifDecodingListener decodingListener;

    /**
     * Sets the listener for progress and cancellation of the following
     * decodings of this instance.
     *
     * @param listener the listener or null
     */
    public synchronized void setDecodingListener(HeifDecodingListener listener) {
        this.decodingListener = listener;
    }

    // --- image information without decoding ---

    /**
     * Reads the information of the primary image of the file given in the
     * constructor without decoding the image (fast: only the container
     * boxes are parsed).
     *
     * @return information about the primary image
     * @throws IOException if the file cannot be read
     */
    public HeifImageInfo readInfo() throws IOException {
        return readInfo(null, requireFile(), 0);
    }

    /**
     * Reads the information of the primary image of the given HEIF/AVIF file
     * content without decoding the image.
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @return information about the primary image
     * @throws IOException if the bytes cannot be parsed
     */
    public HeifImageInfo readInfo(byte[] sourceFileAsByteArray) throws IOException {
        return readInfo(requireBytes(sourceFileAsByteArray), null, 0);
    }

    /**
     * Reads the information of an image of the given HEIF/AVIF file content
     * without decoding it.
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @param imageIndex 0 = primary image, 1.. = the other top level images in
     * file order (see {@link HeifImageInfo#numberOfImages()})
     * @return information about the image
     * @throws IOException if the bytes cannot be parsed
     */
    public HeifImageInfo readInfo(byte[] sourceFileAsByteArray, int imageIndex) throws IOException {
        return readInfo(requireBytes(sourceFileAsByteArray), null, imageIndex);
    }

    private synchronized HeifImageInfo readInfo(byte[] bytes, String fileName, int imageIndex) throws IOException {
        try (HeifSession session = new HeifSession(bytes, fileName)) {
            HeifImageInfo info = session.info(imageIndex);
            imageWidth = info.width();
            imageHeight = info.height();
            return info;
        }
    }

    // --- metadata blocks ---

    /**
     * Returns the Exif data of the primary image as TIFF structure (starting
     * with "II*\0" or "MM\0*"), e.g. for an Exif parser.
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @return the Exif data or null if there is none
     * @throws IOException if the bytes cannot be parsed
     */
    public byte[] readExif(byte[] sourceFileAsByteArray) throws IOException {
        return metadata(requireBytes(sourceFileAsByteArray), null, true);
    }

    /**
     * Returns the Exif data of the primary image of the file given in the
     * constructor as TIFF structure.
     *
     * @return the Exif data or null if there is none
     * @throws IOException if the file cannot be read
     */
    public byte[] readExif() throws IOException {
        return metadata(null, requireFile(), true);
    }

    /**
     * Returns the XMP packet (RDF/XML) of the primary image.
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @return the XMP data (UTF-8) or null if there is none
     * @throws IOException if the bytes cannot be parsed
     */
    public byte[] readXmp(byte[] sourceFileAsByteArray) throws IOException {
        return metadata(requireBytes(sourceFileAsByteArray), null, false);
    }

    /**
     * Returns the XMP packet (RDF/XML) of the primary image of the file given
     * in the constructor.
     *
     * @return the XMP data (UTF-8) or null if there is none
     * @throws IOException if the file cannot be read
     */
    public byte[] readXmp() throws IOException {
        return metadata(null, requireFile(), false);
    }

    private synchronized byte[] metadata(byte[] bytes, String fileName, boolean exif) throws IOException {
        try (HeifSession session = new HeifSession(bytes, fileName)) {
            return exif ? session.readExif(0) : session.readXmp(0);
        }
    }

    // --- decoding ---

    /**
     * Decodes the primary image of the given HEIF/AVIF file content into
     * RGBA bytes (R, G, B, A per pixel, rows without padding), e.g. for the
     * JavaFX image type RGBA.
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @return the decoded image
     * @throws IOException if the bytes cannot be decoded (usually a
     * {@link HeifException})
     */
    @SuppressWarnings("unchecked")
    public DecodedImage<byte[]> decodeRgba(byte[] sourceFileAsByteArray) throws IOException {
        return (DecodedImage<byte[]>) decode(requireBytes(sourceFileAsByteArray), null, 0, -1, 0, 0, HeifSession.PixelFormat.RGBA);
    }

    /**
     * Decodes an image of the given HEIF/AVIF file content into bytes: R, G, B
     * if the image has no alpha channel (25% less memory), otherwise R, G, B,
     * A (see {@link DecodedImage#alpha()}).
     * <p>
     * If minWidth or minHeight is &gt; 0 and the image has a thumbnail with at
     * least this size, the smallest such thumbnail is decoded instead of the
     * full image (much faster for previews).
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @param imageIndex 0 = primary image, 1.. = the other top level images
     * @param minWidth minimum width of a thumbnail to use, &lt;= 0 = any
     * @param minHeight minimum height of a thumbnail to use, &lt;= 0 = any;
     * if both are &lt;= 0 the full image is decoded
     * @return the decoded image
     * @throws IOException if the bytes cannot be decoded (usually a
     * {@link HeifException})
     */
    @SuppressWarnings("unchecked")
    public DecodedImage<byte[]> decodeBytes(byte[] sourceFileAsByteArray, int imageIndex, int minWidth, int minHeight) throws IOException {
        return (DecodedImage<byte[]>) decode(requireBytes(sourceFileAsByteArray), null, imageIndex, -1, minWidth, minHeight, HeifSession.PixelFormat.RGB_OR_RGBA);
    }

    /**
     * Decodes the primary image of the given HEIF/AVIF file content into ARGB
     * ints (0xAARRGGBB, rows without padding), e.g. for
     * BufferedImage.TYPE_INT_ARGB.
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @return the decoded image
     * @throws IOException if the bytes cannot be decoded (usually a
     * {@link HeifException})
     */
    public DecodedImage<int[]> decodeArgb(byte[] sourceFileAsByteArray) throws IOException {
        return decodeArgb(sourceFileAsByteArray, 0, -1);
    }

    /**
     * Decodes an image or one of its thumbnails of the given HEIF/AVIF file
     * content into ARGB ints (0xAARRGGBB, rows without padding).
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @param imageIndex 0 = primary image, 1.. = the other top level images
     * @param thumbnailIndex index of the thumbnail (see
     * {@link HeifImageInfo#thumbnails()}) or -1 for the image itself
     * @return the decoded image
     * @throws IOException if the bytes cannot be decoded (usually a
     * {@link HeifException})
     */
    @SuppressWarnings("unchecked")
    public DecodedImage<int[]> decodeArgb(byte[] sourceFileAsByteArray, int imageIndex, int thumbnailIndex) throws IOException {
        return (DecodedImage<int[]>) decode(requireBytes(sourceFileAsByteArray), null, imageIndex, thumbnailIndex, 0, 0, HeifSession.PixelFormat.ARGB);
    }

    /**
     * Decodes the primary image of the file given in the constructor into
     * ARGB ints (0xAARRGGBB, rows without padding).
     *
     * @return the decoded image
     * @throws IOException if the file cannot be decoded (usually a
     * {@link HeifException})
     */
    @SuppressWarnings("unchecked")
    public DecodedImage<int[]> decodeArgb() throws IOException {
        return (DecodedImage<int[]>) decode(null, requireFile(), 0, -1, 0, 0, HeifSession.PixelFormat.ARGB);
    }

    /**
     * Loading the native image from the given stream and give it as byte array
     * back
     *
     * @param sourceFileAsByteArray the stream as array of bytes (raw bytes)
     * @return an array of rgba bytes (R, G, B, A per pixel) of the image which
     * can be feed to the image class
     * @throws IOException if the given byte array cannot be read
     * @see #decodeRgba(byte[])
     */
    public byte[] readPixelDataFromStream(byte[] sourceFileAsByteArray) throws IOException {
        return decodeRgba(sourceFileAsByteArray).pixels();
    }

    /**
     * Decodes the given HEIF/AVIF file content and returns the pixels as ARGB
     * int values (same layout as {@link #readPixelData()}), e.g. for
     * BufferedImage.TYPE_INT_ARGB
     *
     * @param sourceFileAsByteArray the raw bytes of the HEIF/AVIF file
     * @return ARGB pixels, row by row without padding
     * @throws IOException if the given byte array cannot be decoded
     * @see #decodeArgb(byte[])
     */
    public int[] readArgbPixelDataFromBytes(byte[] sourceFileAsByteArray) throws IOException {
        return decodeArgb(sourceFileAsByteArray).pixels();
    }

    /**
     * Reads from give URL as string the file. Please use the constructor
     * LibheifImage(String imageFile) before.
     *
     * @return ARGB pixels (0xAARRGGBB), row by row without padding
     * @throws IOException if the given file cannot be read
     * @see #decodeArgb()
     */
    public int[] readPixelData() throws IOException {
        return decodeArgb().pixels();
    }

    private String requireFile() {
        if (imageFileURL == null) {
            throw new IllegalArgumentException("imageFileURL == null!");
        }
        return imageFileURL;
    }

    private static byte[] requireBytes(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("sourceFileAsByteArray == null!");
        }
        return bytes;
    }

    /**
     * Decodes an image (or a thumbnail) either from memory or from a file,
     * see {@link HeifSession#decode}.
     */
    private synchronized DecodedImage<?> decode(byte[] bytes, String fileName, int imageIndex, int thumbnailIndex,
            int minWidth, int minHeight, HeifSession.PixelFormat format) throws IOException {
        try (HeifSession session = new HeifSession(bytes, fileName)) {
            DecodedImage<?> result = session.decode(imageIndex, thumbnailIndex, minWidth, minHeight, format, decodingListener);
            // legacy getters
            int bytesPerPixel = format == HeifSession.PixelFormat.ARGB ? 4 : result.bytesPerPixel();
            imageWidth = result.width();
            imageHeight = result.height();
            imageBits = bytesPerPixel * 8;
            imageColors = bytesPerPixel;
            stride = result.width() * bytesPerPixel;
            return result;
        }
    }

    static void checkError(MemorySegment error, String text) throws HeifException {
        int errorcode = org.libheif.nativ.heif_error.code(error);
        if (errorcode != 0) {
            MemorySegment msg = org.libheif.nativ.heif_error.message(error);
            String detail = msg.equals(MemorySegment.NULL) ? "" : msg.reinterpret(Long.MAX_VALUE).getString(0).strip();
            throw new HeifException(text, errorcode, org.libheif.nativ.heif_error.subcode(error), detail);
        }
    }

    /**
     * Retrieves the metadata (Exif, XMP, ICC, ...) of the file given in the
     * constructor. The native libs are not required.
     *
     * Note: libheif already applies the HEIF transformations (irot/imir) when
     * decoding; the Exif orientation must not be applied a second time.
     *
     * @return map of tag name to description (on duplicate tag names the last
     * directory wins)
     * @throws IOException if the file cannot be read
     */
    public HashMap<String, String> getMetaData() throws IOException {
        if (imageFileURL == null) {
            throw new IllegalArgumentException("imageFileURL == null!");
        }
        HashMap<String, String> retMap = new HashMap<>();
        Metadata metadata;
        try (InputStream in = new FileInputStream(new File(imageFileURL))) {
            metadata = HeifMetadataReader.readMetadata(in);
        }
        fillCameraInfo(metadata);
        for (Directory directory : metadata.getDirectories()) {
            for (Tag tag : directory.getTags()) {
                if (!IGNORED_TAG_NAMES.contains(tag.getTagName())) {
                    retMap.put(tag.getTagName(), tag.getDescription());
                }
            }
        }
        return retMap;
    }

    private static final DateTimeFormatter EXIF_DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss");

    private void fillCameraInfo(Metadata metadata) {
        ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
        ExifSubIFDDirectory sub = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
        if (ifd0 != null && ifd0.getString(ExifDirectoryBase.TAG_MODEL) != null) {
            cameraModel = ifd0.getString(ExifDirectoryBase.TAG_MODEL).trim();
        }
        String date = sub != null ? sub.getString(ExifDirectoryBase.TAG_DATETIME_ORIGINAL) : null;
        if (date == null && ifd0 != null) {
            date = ifd0.getString(ExifDirectoryBase.TAG_DATETIME);
        }
        if (date != null) {
            try {
                shootingDateTime = LocalDateTime.parse(date.trim(), EXIF_DATE);
            } catch (DateTimeParseException ex) {
                LOG.log(Level.FINE, "Cannot parse Exif date {0}", date);
            }
        }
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
        return imageWidth;
    }

    /**
     * Gets the height of the given image
     *
     * @return height as short (int) of the given image
     */
    public int getImageHeight() {
        return imageHeight;
    }

    /**
     * Bits per pixel of the last returned pixel data (24 for RGB, 32 for
     * RGBA/ARGB), not the bit depth of the source image (see
     * {@link HeifImageInfo#bitDepth()})
     *
     * @return the bits per pixel
     */
    public int getImageBits() {
        return imageBits;
    }

    /**
     * Image colors
     *
     * @return if RGB or ARGB (3 or 4 color model)
     */
    public int getImageColors() {
        return imageColors;
    }

    /**
     * Bytes per row of the last returned pixel data (no padding)
     *
     * @return stride in bytes
     */
    public int getStride() {
        return stride;
    }

    /**
     * Bytes per pixel of the last returned pixel data
     *
     * @return number of bands (3 or 4)
     */
    public int getNumBands() {
        return (imageBits / 8);
    }

    /**
     * @return camera model from Exif, available after {@link #getMetaData()}
     */
    public String getCameraModel() {
        return cameraModel;
    }

    /**
     * @return date/time of the shot (Exif DateTimeOriginal, local time of the
     * camera), available after {@link #getMetaData()}
     */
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
