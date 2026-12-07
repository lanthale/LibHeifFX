package org.libheifjava;

import java.awt.color.ICC_Profile;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.libheif.nativ.heif_decoding_options;
import org.libheif.nativ.heif_h;

/**
 * An opened libheif context: the container is parsed once, afterwards the
 * images, thumbnails and metadata can be read and decoded several times. The
 * security limits and the number of decoding threads are applied before the
 * file is parsed. All image handles are released on {@link #close()}.
 * <p>
 * Not thread safe: the callers ({@link LibheifImage}, {@link HeifFile})
 * synchronize the access.
 *
 * @author Clemens Lanthaler
 */
final class HeifSession implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(HeifSession.class.getName());

    /** RGBA plane read as big endian ints: 0xRRGGBBAA, independent of the platform byte order */
    private static final ValueLayout.OfInt RGBA_BIG_ENDIAN = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN);

    /** Pixel format of the decoded data */
    enum PixelFormat {
        /** R, G, B, A bytes */
        RGBA,
        /** R, G, B bytes if the image has no alpha channel, otherwise RGBA */
        RGB_OR_RGBA,
        /** 0xAARRGGBB ints */
        ARGB
    }

    /** lives as long as the session: native copy of the file bytes */
    private final Arena arena = Arena.ofShared();
    private final MemorySegment ctx;
    private final Map<Integer, MemorySegment> imageHandles = new HashMap<>();
    private final Map<Long, MemorySegment> thumbnailHandles = new HashMap<>();
    private final List<MemorySegment> handles = new ArrayList<>();
    private int[] imageIds;
    private boolean closed;

    /**
     * Opens and parses the given file content or file.
     *
     * @param bytes the HEIF/AVIF file content or null
     * @param fileName the file, used if bytes is null
     */
    HeifSession(byte[] bytes, String fileName) throws IOException {
        if (!LibheifImage.isLoaded()) {
            arena.close();
            LOG.severe("Please call loadLibs as static method first!");
            throw new IllegalStateException("Please call LibheifImage.loadLibs as static method first!");
        }
        ctx = heif_h.heif_context_alloc();
        if (ctx.equals(MemorySegment.NULL)) {
            arena.close();
            throw new IOException("Cannot allocate libheif context (out of memory?)");
        }
        try (Arena tmp = Arena.ofConfined()) {
            applyLimits(ctx);
            MemorySegment error;
            if (bytes != null) {
                // the native copy lives in the session arena until the context is freed
                MemorySegment nativeBytes = arena.allocateFrom(ValueLayout.JAVA_BYTE, bytes);
                error = heif_h.heif_context_read_from_memory_without_copy(tmp, ctx, nativeBytes, nativeBytes.byteSize(), MemorySegment.NULL);
            } else {
                error = heif_h.heif_context_read_from_file(tmp, ctx, tmp.allocateFrom(fileName), MemorySegment.NULL);
            }
            LibheifImage.checkError(error, "Cannot read HEIF/AVIF container");
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("HEIF file already closed");
        }
    }

    // --- images and thumbnails ---

    /**
     * @return number of top level images
     */
    int numberOfImages() {
        checkOpen();
        return heif_h.heif_context_get_number_of_top_level_images(ctx);
    }

    /**
     * Item IDs in image index order: index 0 = primary image, then the other
     * top level images in file order.
     */
    private int[] imageIds() throws IOException {
        if (imageIds == null) {
            try (Arena tmp = Arena.ofConfined()) {
                int count = heif_h.heif_context_get_number_of_top_level_images(ctx);
                MemorySegment ids = tmp.allocate(ValueLayout.JAVA_INT, Math.max(1, count));
                count = heif_h.heif_context_get_list_of_top_level_image_IDs(ctx, ids, count);
                MemorySegment primary = tmp.allocate(ValueLayout.JAVA_INT);
                LibheifImage.checkError(heif_h.heif_context_get_primary_image_ID(tmp, ctx, primary), "Cannot get primary image");
                int primaryId = primary.get(ValueLayout.JAVA_INT, 0);
                int[] result = new int[Math.max(1, count)];
                result[0] = primaryId;
                int index = 1;
                for (int i = 0; i < count && index < result.length; i++) {
                    int id = ids.getAtIndex(ValueLayout.JAVA_INT, i);
                    if (id != primaryId) {
                        result[index++] = id;
                    }
                }
                imageIds = result;
            }
        }
        return imageIds;
    }

    /**
     * @param imageIndex 0 = primary image, 1.. = the other top level images
     * in file order
     * @return the (cached) image handle
     */
    MemorySegment imageHandle(int imageIndex) throws IOException {
        checkOpen();
        MemorySegment handle = imageHandles.get(imageIndex);
        if (handle != null) {
            return handle;
        }
        int[] ids = imageIds();
        if (imageIndex < 0 || imageIndex >= ids.length) {
            throw new IndexOutOfBoundsException("imageIndex " + imageIndex + " not in [0, " + ids.length + ")");
        }
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment out = tmp.allocate(heif_h.C_POINTER);
            LibheifImage.checkError(heif_h.heif_context_get_image_handle(tmp, ctx, ids[imageIndex], out), "Cannot get image " + imageIndex);
            handle = track(out);
        }
        imageHandles.put(imageIndex, handle);
        return handle;
    }

    /**
     * @return the (cached) handle of the thumbnail of the given image
     */
    MemorySegment thumbnailHandle(int imageIndex, int thumbnailIndex) throws IOException {
        MemorySegment image = imageHandle(imageIndex);
        long key = ((long) imageIndex << 32) | (thumbnailIndex & 0xFFFFFFFFL);
        MemorySegment handle = thumbnailHandles.get(key);
        if (handle != null) {
            return handle;
        }
        int count = heif_h.heif_image_handle_get_number_of_thumbnails(image);
        if (thumbnailIndex < 0 || thumbnailIndex >= count) {
            throw new IndexOutOfBoundsException("thumbnailIndex " + thumbnailIndex + " not in [0, " + count + ")");
        }
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment ids = tmp.allocate(ValueLayout.JAVA_INT, count);
            heif_h.heif_image_handle_get_list_of_thumbnail_IDs(image, ids, count);
            MemorySegment out = tmp.allocate(heif_h.C_POINTER);
            LibheifImage.checkError(heif_h.heif_image_handle_get_thumbnail(tmp, image, ids.getAtIndex(ValueLayout.JAVA_INT, thumbnailIndex), out),
                    "Cannot get thumbnail " + thumbnailIndex);
            handle = track(out);
        }
        thumbnailHandles.put(key, handle);
        return handle;
    }

    private MemorySegment track(MemorySegment out) {
        MemorySegment handle = out.get(ValueLayout.ADDRESS, 0);
        handles.add(handle);
        return handle;
    }

    /**
     * @return information about the image including its thumbnails
     */
    HeifImageInfo info(int imageIndex) throws IOException {
        MemorySegment handle = imageHandle(imageIndex);
        List<HeifImageInfo> thumbnails = new ArrayList<>();
        int count = heif_h.heif_image_handle_get_number_of_thumbnails(handle);
        for (int i = 0; i < count; i++) {
            thumbnails.add(info(thumbnailHandle(imageIndex, i), List.of()));
        }
        return info(handle, thumbnails);
    }

    private HeifImageInfo info(MemorySegment handle, List<HeifImageInfo> thumbnails) throws IOException {
        return new HeifImageInfo(
                heif_h.heif_image_handle_get_width(handle),
                heif_h.heif_image_handle_get_height(handle),
                heif_h.heif_image_handle_get_luma_bits_per_pixel(handle),
                heif_h.heif_image_handle_has_alpha_channel(handle) != 0,
                heif_h.heif_image_handle_is_premultiplied_alpha(handle) != 0,
                heif_h.heif_context_get_number_of_top_level_images(ctx),
                thumbnails,
                iccProfile(handle));
    }

    private static byte[] iccProfile(MemorySegment handle) throws IOException {
        long size = heif_h.heif_image_handle_get_raw_color_profile_size(handle);
        if (size <= 0 || size > 16 * 1024 * 1024) {
            return null;
        }
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment data = tmp.allocate(size);
            LibheifImage.checkError(heif_h.heif_image_handle_get_raw_color_profile(tmp, handle, data), "Cannot read ICC profile");
            return data.toArray(ValueLayout.JAVA_BYTE);
        }
    }

    // --- metadata ---

    /**
     * @return the first metadata block of the given type (and content type)
     * or null
     */
    byte[] readMetadataBlock(int imageIndex, String type, String contentType) throws IOException {
        MemorySegment handle = imageHandle(imageIndex);
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment filter = tmp.allocateFrom(type);
            int count = heif_h.heif_image_handle_get_number_of_metadata_blocks(handle, filter);
            if (count <= 0) {
                return null;
            }
            MemorySegment ids = tmp.allocate(ValueLayout.JAVA_INT, count);
            count = heif_h.heif_image_handle_get_list_of_metadata_block_IDs(handle, filter, ids, count);
            for (int i = 0; i < count; i++) {
                int id = ids.getAtIndex(ValueLayout.JAVA_INT, i);
                if (contentType != null) {
                    MemorySegment ct = heif_h.heif_image_handle_get_metadata_content_type(handle, id);
                    if (ct.equals(MemorySegment.NULL) || !contentType.equals(ct.reinterpret(Long.MAX_VALUE).getString(0))) {
                        continue;
                    }
                }
                long size = heif_h.heif_image_handle_get_metadata_size(handle, id);
                if (size <= 0 || size > Integer.MAX_VALUE - 8) {
                    continue;
                }
                MemorySegment data = tmp.allocate(size);
                LibheifImage.checkError(heif_h.heif_image_handle_get_metadata(tmp, handle, id, data), "Cannot read " + type + " metadata");
                return data.toArray(ValueLayout.JAVA_BYTE);
            }
            return null;
        }
    }

    /**
     * @return the Exif data as TIFF structure or null
     */
    byte[] readExif(int imageIndex) throws IOException {
        return toTiff(readMetadataBlock(imageIndex, "Exif", null));
    }

    /**
     * @return the XMP packet or null
     */
    byte[] readXmp(int imageIndex) throws IOException {
        return readMetadataBlock(imageIndex, "mime", "application/rdf+xml");
    }

    /** Strips the 4 byte offset (big endian) in front of the TIFF header of a HEIF Exif block */
    private static byte[] toTiff(byte[] exifBlock) {
        if (exifBlock == null || exifBlock.length < 4) {
            return null;
        }
        long offset = ((exifBlock[0] & 0xFFL) << 24) | ((exifBlock[1] & 0xFF) << 16) | ((exifBlock[2] & 0xFF) << 8) | (exifBlock[3] & 0xFF);
        if (offset > exifBlock.length - 4L - 8) {
            LOG.log(Level.WARNING, "Invalid Exif block: TIFF offset {0} outside of {1} bytes", new Object[]{offset, exifBlock.length});
            return null;
        }
        return java.util.Arrays.copyOfRange(exifBlock, 4 + (int) offset, exifBlock.length);
    }

    // --- decoding ---

    /**
     * Decodes an image (or a thumbnail) and copies it row by row (without
     * padding) into the requested pixel format. Premultiplied alpha is undone
     * and an embedded ICC profile is converted to sRGB (if enabled). All
     * formats are independent of the platform byte order.
     *
     * @param thumbnailIndex index of the thumbnail or -1
     * @param minWidth if &gt; 0 (or minHeight): use the smallest thumbnail of
     * at least this size (only if thumbnailIndex is -1)
     * @param listener progress/cancel listener or null
     */
    DecodedImage<?> decode(int imageIndex, int thumbnailIndex, int minWidth, int minHeight,
            PixelFormat format, HeifDecodingListener listener) throws IOException {
        HeifImageInfo info = info(imageIndex);

        // select the image or thumbnail to decode
        MemorySegment handle = imageHandle(imageIndex);
        HeifImageInfo source = info;
        if (thumbnailIndex < 0 && (minWidth > 0 || minHeight > 0)) {
            thumbnailIndex = smallestThumbnail(info, minWidth, minHeight);
        }
        if (thumbnailIndex >= 0) {
            handle = thumbnailHandle(imageIndex, thumbnailIndex);
            source = info.thumbnails().get(thumbnailIndex);
        }
        boolean alpha = format != PixelFormat.RGB_OR_RGBA || source.hasAlpha();
        int channels = alpha ? 4 : 3;
        // check the size before decoding: Java arrays are limited to ~2^31 entries
        checkArraySize((long) source.width() * source.height(), format == PixelFormat.ARGB ? 1 : channels);

        MemorySegment image = MemorySegment.NULL;
        MemorySegment options = MemorySegment.NULL;
        try (Arena tmp = Arena.ofConfined()) {
            if (listener != null) {
                options = decodingOptions(tmp, listener);
            }
            MemorySegment imageSeg = tmp.allocate(heif_h.C_POINTER);
            LibheifImage.checkError(heif_h.heif_decode_image(tmp, handle, imageSeg, heif_h.heif_colorspace_RGB(),
                    alpha ? heif_h.heif_chroma_interleaved_RGBA() : heif_h.heif_chroma_interleaved_RGB(), options),
                    "Cannot decode image");
            image = imageSeg.get(ValueLayout.ADDRESS, 0);
            logDecodingWarnings(tmp, image);

            int channel = heif_h.heif_channel_interleaved();
            int height = heif_h.heif_image_get_height(image, channel);
            int width = heif_h.heif_image_get_width(image, channel);
            long pixelCount = (long) width * height;
            checkArraySize(pixelCount, format == PixelFormat.ARGB ? 1 : channels);

            MemorySegment strideSegm = tmp.allocate(heif_h.C_INT);
            MemorySegment imageData = heif_h.heif_image_get_plane_readonly(image, channel, strideSegm);
            if (imageData.equals(MemorySegment.NULL)) {
                throw new IOException("Decoded image has no interleaved RGB(A) plane");
            }
            int planeStride = strideSegm.get(ValueLayout.JAVA_INT, 0);
            boolean premultiplied = alpha && heif_h.heif_image_is_premultiplied_alpha(image) != 0;
            ICC_Profile profile = LibheifImage.isConvertToSrgb()
                    ? ColorProfiles.profileToConvert(source.iccProfile() != null ? source.iccProfile() : info.iccProfile()) : null;

            // stride may contain row padding, therefore copy row by row
            MemorySegment plane = imageData.reinterpret((long) planeStride * height);
            Object pixels;
            if (format == PixelFormat.ARGB && !premultiplied && profile == null) {
                // fast path: read 0xRRGGBBAA ints and rotate to 0xAARRGGBB
                int[] data = new int[(int) pixelCount];
                for (int y = 0; y < height; y++) {
                    MemorySegment.copy(plane, RGBA_BIG_ENDIAN, (long) planeStride * y, data, y * width, width);
                }
                for (int i = 0; i < data.length; i++) {
                    data[i] = Integer.rotateRight(data[i], 8);
                }
                pixels = data;
            } else {
                int rowBytes = width * channels;
                byte[] data = new byte[(int) (pixelCount * channels)];
                for (int y = 0; y < height; y++) {
                    MemorySegment.copy(plane, ValueLayout.JAVA_BYTE, (long) planeStride * y, data, y * rowBytes, rowBytes);
                }
                // release the native image early (before the color conversion needs memory)
                heif_h.heif_image_release(image);
                image = MemorySegment.NULL;
                if (premultiplied) {
                    unpremultiply(data);
                }
                if (profile != null) {
                    long t = System.nanoTime();
                    data = ColorProfiles.toSrgb(data, width, height, alpha, profile);
                    LOG.log(Level.FINE, "ICC to sRGB conversion took {0} ms", (System.nanoTime() - t) / 1_000_000);
                }
                pixels = format == PixelFormat.ARGB ? rgbaToArgb(data) : data;
            }
            return new DecodedImage<>(info, width, height, alpha, thumbnailIndex >= 0, pixels);
        } finally {
            if (!image.equals(MemorySegment.NULL)) {
                heif_h.heif_image_release(image);
            }
            if (!options.equals(MemorySegment.NULL)) {
                heif_h.heif_decoding_options_free(options);
            }
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (MemorySegment handle : handles) {
            heif_h.heif_image_handle_release(handle);
        }
        handles.clear();
        imageHandles.clear();
        thumbnailHandles.clear();
        if (ctx != null && !ctx.equals(MemorySegment.NULL)) {
            heif_h.heif_context_free(ctx);
        }
        arena.close();
    }

    // --- helpers ---

    /**
     * @return index of the smallest thumbnail with at least the given size or
     * -1 if there is none
     */
    private static int smallestThumbnail(HeifImageInfo info, int minWidth, int minHeight) {
        int best = -1;
        long bestPixels = Long.MAX_VALUE;
        for (int i = 0; i < info.thumbnails().size(); i++) {
            HeifImageInfo t = info.thumbnails().get(i);
            long pixels = (long) t.width() * t.height();
            if (t.width() >= minWidth && t.height() >= minHeight && pixels < bestPixels) {
                best = i;
                bestPixels = pixels;
            }
        }
        return best;
    }

    /** RGBA bytes to 0xAARRGGBB ints */
    private static int[] rgbaToArgb(byte[] rgba) {
        int[] argb = new int[rgba.length / 4];
        for (int i = 0, j = 0; i < argb.length; i++, j += 4) {
            argb[i] = (rgba[j + 3] & 0xFF) << 24 | (rgba[j] & 0xFF) << 16 | (rgba[j + 1] & 0xFF) << 8 | (rgba[j + 2] & 0xFF);
        }
        return argb;
    }

    /** Undoes premultiplied alpha of RGBA bytes (Java2D/JavaFX expect straight alpha) */
    private static void unpremultiply(byte[] rgba) {
        for (int i = 0; i < rgba.length; i += 4) {
            int a = rgba[i + 3] & 0xFF;
            if (a != 0 && a != 255) {
                for (int c = 0; c < 3; c++) {
                    rgba[i + c] = (byte) Math.min(255, ((rgba[i + c] & 0xFF) * 255 + a / 2) / a);
                }
            }
        }
    }

    /**
     * Allocates decoding options with the progress and cancel callbacks of
     * the listener. The upcall stubs live in the given arena; libheif joins
     * all its decoding threads before heif_decode_image returns.
     */
    private static MemorySegment decodingOptions(Arena arena, HeifDecodingListener listener) throws IOException {
        MemorySegment options = heif_h.heif_decoding_options_alloc();
        if (options.equals(MemorySegment.NULL)) {
            throw new IOException("Cannot allocate libheif decoding options");
        }
        options = options.reinterpret(heif_decoding_options.layout().byteSize());
        AtomicInteger total = new AtomicInteger();
        // log a failing listener only once per decoding (it is called per tile)
        java.util.concurrent.atomic.AtomicBoolean logged = new java.util.concurrent.atomic.AtomicBoolean();
        heif_decoding_options.start_progress(options, heif_decoding_options.start_progress.allocate(
                (step, maxProgress, userData) -> total.set(maxProgress), arena));
        heif_decoding_options.on_progress(options, heif_decoding_options.on_progress.allocate((step, progress, userData) -> {
            try {
                listener.progress(progress, total.get());
            } catch (Throwable ex) {
                if (logged.compareAndSet(false, true)) {
                    LOG.log(Level.WARNING, "HeifDecodingListener.progress failed", ex);
                }
            }
        }, arena));
        heif_decoding_options.cancel_decoding(options, heif_decoding_options.cancel_decoding.allocate(userData -> {
            try {
                return listener.isCanceled() ? 1 : 0;
            } catch (Throwable ex) {
                if (logged.compareAndSet(false, true)) {
                    LOG.log(Level.WARNING, "HeifDecodingListener.isCanceled failed", ex);
                }
                return 0;
            }
        }, arena));
        return options;
    }

    private static void applyLimits(MemorySegment ctx) {
        MemorySegment limits = heif_h.heif_context_get_security_limits(ctx);
        if (!limits.equals(MemorySegment.NULL)) {
            // pointer to the limits of this context (copied from the global defaults)
            limits = limits.reinterpret(org.libheif.nativ.heif_security_limits.layout().byteSize());
            long current = org.libheif.nativ.heif_security_limits.max_image_size_pixels(limits);
            long max = LibheifImage.getMaxImagePixels();
            if (current == 0 || current > max) { // 0 = no limit
                org.libheif.nativ.heif_security_limits.max_image_size_pixels(limits, max);
            }
        }
        heif_h.heif_context_set_max_decoding_threads(ctx, LibheifImage.getMaxDecodingThreads());
    }

    private static void checkArraySize(long pixelCount, int entriesPerPixel) throws IOException {
        // Integer.MAX_VALUE - 8: maximum array size of most VMs
        if (pixelCount <= 0 || pixelCount * entriesPerPixel > Integer.MAX_VALUE - 8) {
            throw new IOException("Image too large for a Java array: " + pixelCount + " pixels");
        }
    }

    /**
     * Logs the warnings libheif collected while decoding (e.g. missing or
     * broken tiles of a grid image which were skipped).
     */
    private static void logDecodingWarnings(Arena scope, MemorySegment image) {
        if (!LOG.isLoggable(Level.WARNING)) {
            return;
        }
        final int max = 8;
        MemorySegment warnings = scope.allocate(org.libheif.nativ.heif_error.layout(), max);
        int n = heif_h.heif_image_get_decoding_warnings(image, 0, warnings, max);
        long size = org.libheif.nativ.heif_error.layout().byteSize();
        for (int i = 0; i < n && i < max; i++) {
            LibheifImage.logHeifError("heif_decode_image (warning)", warnings.asSlice(i * size, size));
        }
    }
}
