package org.libheifjava;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Format information for HEIF/HEIC/AVIF files shared by the JavaFX loader and
 * the ImageIO plugin: file extensions, MIME types and the detection of the
 * ISO-BMFF "ftyp" box.
 *
 * @author Clemens Lanthaler
 */
public final class HeifFormat {

    /**
     * File extensions (lower case, without dot)
     */
    public static final List<String> EXTENSIONS = Collections.unmodifiableList(Arrays.asList("heic", "heif", "heix", "hif", "avif"));

    /**
     * MIME types
     */
    public static final List<String> MIME_TYPES = Collections.unmodifiableList(Arrays.asList("image/heic", "image/heif", "image/avif", "image/heic-sequence", "image/heif-sequence"));

    /**
     * Known HEIF/AVIF brands (major or compatible brand in the ftyp box)
     */
    public static final List<String> BRANDS = Collections.unmodifiableList(Arrays.asList(
            "heic", "heix", "heim", "heis", // HEVC coded HEIF (Apple heic, ...)
            "hevc", "hevx", "hevm", "hevs", // HEVC image sequences
            "heif", "mif1", "msf1", "mif2", "miaf", "micb", // generic HEIF (Canon/Nikon/Sony .hif)
            "avif", "avis" // AV1
    ));

    /**
     * Number of bytes at the start of a file which are needed by
     * {@link #isHeif(byte[], int)} to check all compatible brands
     */
    public static final int HEADER_SIZE = 64;

    private HeifFormat() {
    }

    /**
     * Checks if the given file header is a HEIF/HEIC/AVIF file: bytes 4-7 must
     * be "ftyp" and the major brand (bytes 8-11) or one of the compatible
     * brands must be a known HEIF/AVIF brand.
     *
     * @param header the first bytes of the file (ideally {@link #HEADER_SIZE})
     * @param length number of valid bytes in header
     * @return true if the header belongs to a HEIF/AVIF file
     */
    public static boolean isHeif(byte[] header, int length) {
        if (header == null || length < 12) {
            return false;
        }
        if (!"ftyp".equals(ascii(header, 4))) {
            return false;
        }
        if (BRANDS.contains(ascii(header, 8))) {
            return true;
        }
        // compatible brands start at byte 16 and end at the box size
        long boxSize = ((header[0] & 0xFFL) << 24) | ((header[1] & 0xFFL) << 16) | ((header[2] & 0xFFL) << 8) | (header[3] & 0xFFL);
        int end = (int) Math.min(Math.min(boxSize, length), header.length);
        for (int pos = 16; pos + 4 <= end; pos += 4) {
            if (BRANDS.contains(ascii(header, pos))) {
                return true;
            }
        }
        return false;
    }

    private static String ascii(byte[] data, int offset) {
        return new String(data, offset, 4, StandardCharsets.ISO_8859_1);
    }
}
