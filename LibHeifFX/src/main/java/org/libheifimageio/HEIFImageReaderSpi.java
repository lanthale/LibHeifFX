package org.libheifimageio;

import java.io.IOException;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.imageio.ImageReader;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.stream.ImageInputStream;
import org.libheifjava.HeifFormat;
import org.libheifjava.LibheifImage;

/**
 * ImageIO service provider for HEIF/HEIC/AVIF images based on libheif.
 * <p>
 * The provider is registered automatically (module-info "provides" and
 * META-INF/services), so {@code ImageIO.read(file)} works without any code.
 * The native libs are extracted and loaded lazily on the first decoded image.
 * The directory for the native libs can be set with
 * {@link #setNativeLibraryDirectory(String)} or the system property
 * {@value #NATIVE_DIR_PROPERTY} (important on macOS, where the system temp
 * directory may not be usable); default is a new temp directory.
 *
 * @author Clemens Lanthaler
 */
public class HEIFImageReaderSpi extends ImageReaderSpi {

    /**
     * System property for the directory where the native libs are extracted
     */
    public static final String NATIVE_DIR_PROPERTY = "libheif.nativeDir";

    private static final String VENDOR = "LibHeifFX";
    private static final String VERSION = LibheifImage.LIBHEIF_VERSION;
    private static final String[] NAMES = {"heif", "HEIF", "heic", "HEIC", "avif", "AVIF"};

    private static volatile String nativeLibraryDirectory;

    public HEIFImageReaderSpi() {
        super(VENDOR, VERSION, NAMES,
                HeifFormat.EXTENSIONS.toArray(new String[0]),
                HeifFormat.MIME_TYPES.toArray(new String[0]),
                HEIFImageReader.class.getName(),
                new Class<?>[]{ImageInputStream.class},
                null, // no writer
                false, null, null, null, null,
                false, null, null, null, null);
    }

    /**
     * Sets the directory where the native libs are extracted. Must be called
     * before the first image is decoded.
     *
     * @param directory directory for the native libs, null for a temp directory
     */
    public static void setNativeLibraryDirectory(String directory) {
        nativeLibraryDirectory = directory;
    }

    /**
     * Loads the native libs if not done yet (also shared with the JavaFX
     * loader of org.libheiffx).
     *
     * @throws IOException if the native libs cannot be extracted or loaded
     */
    static void ensureNativeLibsLoaded() throws IOException {
        if (!LibheifImage.isLoaded()) {
            String dir = nativeLibraryDirectory != null ? nativeLibraryDirectory : System.getProperty(NATIVE_DIR_PROPERTY);
            try {
                LibheifImage.loadLibs(dir);
            } catch (IOException | RuntimeException | LinkageError ex) {
                Logger.getLogger(HEIFImageReaderSpi.class.getName()).log(Level.SEVERE, "Cannot load native libheif", ex);
                throw ex instanceof IOException io ? io : new IOException("Cannot load native libheif", ex);
            }
        }
    }

    @Override
    public boolean canDecodeInput(Object source) throws IOException {
        if (!(source instanceof ImageInputStream stream)) {
            return false;
        }
        byte[] header = new byte[HeifFormat.HEADER_SIZE];
        stream.mark();
        try {
            int len = 0;
            while (len < header.length) {
                int n = stream.read(header, len, header.length - len);
                if (n < 0) {
                    break;
                }
                len += n;
            }
            return HeifFormat.isHeif(header, len);
        } finally {
            stream.reset();
        }
    }

    @Override
    public ImageReader createReaderInstance(Object extension) {
        return new HEIFImageReader(this);
    }

    @Override
    public String getDescription(Locale locale) {
        return "HEIF/HEIC/AVIF image reader (libheif)";
    }
}
