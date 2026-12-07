package org.libheifjava;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * An opened HEIF/HEIC/AVIF file with all its images. The container is parsed
 * only once; afterwards the images, thumbnails and metadata can be read in any
 * order. Must be closed to release the native memory:
 * <pre>{@code
 * try (HeifFile heif = HeifFile.open(path)) {
 *     for (HeifImageInfo info : heif.images()) { ... }
 *     DecodedImage<int[]> second = heif.decodeArgb(1);
 * }
 * }</pre>
 * Image index 0 is always the primary image, 1.. are the other top level
 * images in file order (e.g. burst shots or image collections). Thumbnails,
 * alpha and depth images are not counted.
 * <p>
 * The methods are synchronized: one instance can be shared between threads,
 * but decodes one image at a time. The settings of {@link LibheifImage}
 * (threads, security limit, sRGB conversion) apply.
 *
 * @author Clemens Lanthaler
 */
public final class HeifFile implements AutoCloseable {

    private final HeifSession session;
    private List<HeifImageInfo> images;
    private HeifDecodingListener decodingListener;

    private HeifFile(HeifSession session) {
        this.session = session;
    }

    /**
     * Opens a file; libheif reads it directly from disk.
     *
     * @param file the HEIF/AVIF file
     * @return the opened file
     * @throws IOException if the file cannot be read or is no HEIF/AVIF file
     * (usually a {@link HeifException})
     * @throws IllegalStateException if {@link LibheifImage#loadLibs(String)}
     * was not called
     */
    public static HeifFile open(Path file) throws IOException {
        if (!Files.isReadable(file)) {
            throw new IOException("Cannot read file " + file);
        }
        return new HeifFile(new HeifSession(null, file.toAbsolutePath().toString()));
    }

    /**
     * Opens HEIF/AVIF file content from memory (a native copy is kept until
     * {@link #close()}).
     *
     * @param bytes the raw bytes of the HEIF/AVIF file
     * @return the opened file
     * @throws IOException if the bytes are no HEIF/AVIF file (usually a
     * {@link HeifException})
     * @throws IllegalStateException if {@link LibheifImage#loadLibs(String)}
     * was not called
     */
    public static HeifFile open(byte[] bytes) throws IOException {
        if (bytes == null) {
            throw new IllegalArgumentException("bytes == null");
        }
        return new HeifFile(new HeifSession(bytes, null));
    }

    /**
     * Sets the listener for progress and cancellation of the following
     * decodings.
     *
     * @param listener the listener or null
     */
    public synchronized void setDecodingListener(HeifDecodingListener listener) {
        this.decodingListener = listener;
    }

    // --- images ---

    /**
     * @return number of images (top level images)
     */
    public synchronized int getNumberOfImages() {
        return session.numberOfImages();
    }

    /**
     * Information about all images without decoding them; index 0 is the
     * primary image.
     *
     * @return unmodifiable list of the images (cached)
     * @throws IOException if an image cannot be read
     */
    public synchronized List<HeifImageInfo> images() throws IOException {
        if (images == null) {
            int count = session.numberOfImages();
            List<HeifImageInfo> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                list.add(session.info(i));
            }
            images = List.copyOf(list);
        }
        return images;
    }

    /**
     * @param imageIndex 0 = primary image, 1.. = the other images
     * @return information about the image (without decoding it)
     * @throws IOException if the image cannot be read
     * @throws IndexOutOfBoundsException if the index is invalid
     */
    public synchronized HeifImageInfo info(int imageIndex) throws IOException {
        List<HeifImageInfo> all = images();
        if (imageIndex < 0 || imageIndex >= all.size()) {
            throw new IndexOutOfBoundsException("imageIndex " + imageIndex + " not in [0, " + all.size() + ")");
        }
        return all.get(imageIndex);
    }

    // --- decoding ---

    /**
     * Decodes an image into ARGB ints (0xAARRGGBB), e.g. for
     * BufferedImage.TYPE_INT_ARGB.
     *
     * @param imageIndex 0 = primary image, 1.. = the other images
     * @return the decoded image
     * @throws IOException if the image cannot be decoded (usually a
     * {@link HeifException})
     */
    public DecodedImage<int[]> decodeArgb(int imageIndex) throws IOException {
        return decodeThumbnailArgb(imageIndex, -1);
    }

    /**
     * Decodes a thumbnail of an image into ARGB ints (0xAARRGGBB).
     *
     * @param imageIndex 0 = primary image, 1.. = the other images
     * @param thumbnailIndex index in {@link HeifImageInfo#thumbnails()}, -1 =
     * the image itself
     * @return the decoded thumbnail
     * @throws IOException if the thumbnail cannot be decoded
     */
    @SuppressWarnings("unchecked")
    public synchronized DecodedImage<int[]> decodeThumbnailArgb(int imageIndex, int thumbnailIndex) throws IOException {
        return (DecodedImage<int[]>) session.decode(imageIndex, thumbnailIndex, 0, 0, HeifSession.PixelFormat.ARGB, decodingListener);
    }

    /**
     * Decodes an image into RGBA bytes (R, G, B, A per pixel), e.g. for the
     * JavaFX image type RGBA.
     *
     * @param imageIndex 0 = primary image, 1.. = the other images
     * @return the decoded image
     * @throws IOException if the image cannot be decoded
     */
    @SuppressWarnings("unchecked")
    public synchronized DecodedImage<byte[]> decodeRgba(int imageIndex) throws IOException {
        return (DecodedImage<byte[]>) session.decode(imageIndex, -1, 0, 0, HeifSession.PixelFormat.RGBA, decodingListener);
    }

    /**
     * Decodes an image into bytes: R, G, B if it has no alpha channel,
     * otherwise R, G, B, A (see {@link DecodedImage#alpha()}). If minWidth or
     * minHeight is &gt; 0 and the image has a thumbnail with at least this
     * size, the smallest such thumbnail is decoded instead (fast previews).
     *
     * @param imageIndex 0 = primary image, 1.. = the other images
     * @param minWidth minimum width of a thumbnail to use, &lt;= 0 = any
     * @param minHeight minimum height of a thumbnail to use, &lt;= 0 = any;
     * if both are &lt;= 0 the full image is decoded
     * @return the decoded image or thumbnail
     * @throws IOException if the image cannot be decoded
     */
    @SuppressWarnings("unchecked")
    public synchronized DecodedImage<byte[]> decodeBytes(int imageIndex, int minWidth, int minHeight) throws IOException {
        return (DecodedImage<byte[]>) session.decode(imageIndex, -1, minWidth, minHeight, HeifSession.PixelFormat.RGB_OR_RGBA, decodingListener);
    }

    // --- metadata ---

    /**
     * @param imageIndex 0 = primary image, 1.. = the other images
     * @return the Exif data of the image as TIFF structure or null
     * @throws IOException if the metadata cannot be read
     */
    public synchronized byte[] readExif(int imageIndex) throws IOException {
        return session.readExif(imageIndex);
    }

    /**
     * @param imageIndex 0 = primary image, 1.. = the other images
     * @return the XMP packet (RDF/XML, UTF-8) of the image or null
     * @throws IOException if the metadata cannot be read
     */
    public synchronized byte[] readXmp(int imageIndex) throws IOException {
        return session.readXmp(imageIndex);
    }

    /**
     * Releases the native memory; further calls throw an
     * IllegalStateException.
     */
    @Override
    public synchronized void close() {
        session.close();
    }
}
