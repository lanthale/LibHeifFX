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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.libheif.nativ.heif_color_profile_nclx;
import org.libheif.nativ.heif_content_light_level;
import org.libheif.nativ.heif_decoded_mastering_display_colour_volume;
import org.libheif.nativ.heif_decoding_options;
import org.libheif.nativ.heif_depth_representation_info;
import org.libheif.nativ.heif_h;
import org.libheif.nativ.heif_mastering_display_colour_volume;

/**
 * An opened libheif context: the container is parsed once, afterwards the
 * images, thumbnails, auxiliary images, metadata and sequence frames can be
 * read and decoded several times. The security limits and the number of
 * decoding threads are applied before the file is parsed. All image handles
 * and tracks are released on {@link #close()}.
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
    /** 16 bit samples of the heif_chroma_interleaved_RRGGBB(AA)_LE planes */
    private static final ValueLayout.OfShort SHORT_LE = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    /** 16 bit samples of planar (monochrome) images are stored in native order */
    private static final ValueLayout.OfShort SHORT_NATIVE = ValueLayout.JAVA_SHORT_UNALIGNED;

    /** LIBHEIF_AUX_IMAGE_FILTER_OMIT_ALPHA | LIBHEIF_AUX_IMAGE_FILTER_OMIT_DEPTH */
    private static final int AUX_FILTER_OMIT_ALPHA_AND_DEPTH = (1 << 1) | (2 << 1);

    /** Pixel format of the decoded data */
    enum PixelFormat {
        /** R, G, B, A bytes */
        RGBA,
        /** R, G, B bytes if the image has no alpha channel, otherwise RGBA */
        RGB_OR_RGBA,
        /** 0xAARRGGBB ints */
        ARGB,
        /** R, G, B[, A] unsigned shorts (full 16 bit range) */
        RGB16_OR_RGBA16,
        /** auxiliary image: gray (monochrome) or RGB bytes, no color management */
        AUX,
        /** auxiliary image: gray (monochrome) or RGB unsigned shorts, no color management */
        AUX16;

        boolean is16() {
            return this == RGB16_OR_RGBA16 || this == AUX16;
        }

        boolean isAux() {
            return this == AUX || this == AUX16;
        }
    }

    /** reference to an auxiliary image: depth images and other auxiliary images have separate APIs */
    private record AuxRef(boolean depth, int id) {
    }

    /** lives as long as the session: native copy of the file bytes */
    private final Arena arena = Arena.ofShared();
    private final MemorySegment ctx;
    private final Map<Integer, MemorySegment> imageHandles = new HashMap<>();
    private final Map<Long, MemorySegment> thumbnailHandles = new HashMap<>();
    private final Map<Long, MemorySegment> auxHandles = new HashMap<>();
    private final Map<Integer, List<AuxRef>> auxRefs = new HashMap<>();
    private final Map<Integer, HeifImageInfo> infos = new HashMap<>();
    private final List<MemorySegment> handles = new ArrayList<>();
    /** open sequence tracks and their own contexts (the decoding position is per context) */
    private final Map<MemorySegment, MemorySegment> trackContexts = new HashMap<>();
    /** native copy of the file content or null */
    private MemorySegment nativeBytes;
    /** file name if read from a file */
    private final String fileName;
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
        this.fileName = fileName;
        try {
            if (bytes != null) {
                // the native copy lives in the session arena until all contexts are freed
                nativeBytes = arena.allocateFrom(ValueLayout.JAVA_BYTE, bytes);
            }
            ctx = newContext();
        } catch (Throwable t) {
            arena.close();
            throw t;
        }
    }

    /**
     * Allocates a context with the security limits and parses the file
     * (from the shared native copy or from the file).
     */
    private MemorySegment newContext() throws IOException {
        MemorySegment context = heif_h.heif_context_alloc();
        if (context.equals(MemorySegment.NULL)) {
            throw new IOException("Cannot allocate libheif context (out of memory?)");
        }
        try (Arena tmp = Arena.ofConfined()) {
            applyLimits(context);
            MemorySegment error;
            if (nativeBytes != null) {
                error = heif_h.heif_context_read_from_memory_without_copy(tmp, context, nativeBytes, nativeBytes.byteSize(), MemorySegment.NULL);
            } else {
                error = heif_h.heif_context_read_from_file(tmp, context, tmp.allocateFrom(fileName), MemorySegment.NULL);
            }
            LibheifImage.checkError(error, "Cannot read HEIF/AVIF container");
            return context;
        } catch (Throwable t) {
            heif_h.heif_context_free(context);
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

    private static long key(int a, int b) {
        return ((long) a << 32) | (b & 0xFFFFFFFFL);
    }

    /**
     * @return the (cached) handle of the thumbnail of the given image
     */
    MemorySegment thumbnailHandle(int imageIndex, int thumbnailIndex) throws IOException {
        MemorySegment image = imageHandle(imageIndex);
        long key = key(imageIndex, thumbnailIndex);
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

    /**
     * Depth images first, then the other auxiliary images (without alpha).
     */
    private List<AuxRef> auxRefs(int imageIndex) throws IOException {
        List<AuxRef> refs = auxRefs.get(imageIndex);
        if (refs != null) {
            return refs;
        }
        MemorySegment image = imageHandle(imageIndex);
        refs = new ArrayList<>();
        try (Arena tmp = Arena.ofConfined()) {
            int depthCount = heif_h.heif_image_handle_get_number_of_depth_images(image);
            if (depthCount > 0) {
                MemorySegment ids = tmp.allocate(ValueLayout.JAVA_INT, depthCount);
                depthCount = heif_h.heif_image_handle_get_list_of_depth_image_IDs(image, ids, depthCount);
                for (int i = 0; i < depthCount; i++) {
                    refs.add(new AuxRef(true, ids.getAtIndex(ValueLayout.JAVA_INT, i)));
                }
            }
            int auxCount = heif_h.heif_image_handle_get_number_of_auxiliary_images(image, AUX_FILTER_OMIT_ALPHA_AND_DEPTH);
            if (auxCount > 0) {
                MemorySegment ids = tmp.allocate(ValueLayout.JAVA_INT, auxCount);
                auxCount = heif_h.heif_image_handle_get_list_of_auxiliary_image_IDs(image, AUX_FILTER_OMIT_ALPHA_AND_DEPTH, ids, auxCount);
                for (int i = 0; i < auxCount; i++) {
                    refs.add(new AuxRef(false, ids.getAtIndex(ValueLayout.JAVA_INT, i)));
                }
            }
        }
        refs = List.copyOf(refs);
        auxRefs.put(imageIndex, refs);
        return refs;
    }

    /**
     * @return the (cached) handle of an auxiliary image (index in
     * {@link HeifImageInfo#auxiliaryImages()})
     */
    MemorySegment auxiliaryHandle(int imageIndex, int auxIndex) throws IOException {
        List<AuxRef> refs = auxRefs(imageIndex);
        if (auxIndex < 0 || auxIndex >= refs.size()) {
            throw new IndexOutOfBoundsException("auxIndex " + auxIndex + " not in [0, " + refs.size() + ")");
        }
        long key = key(imageIndex, auxIndex);
        MemorySegment handle = auxHandles.get(key);
        if (handle != null) {
            return handle;
        }
        MemorySegment image = imageHandle(imageIndex);
        AuxRef ref = refs.get(auxIndex);
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment out = tmp.allocate(heif_h.C_POINTER);
            MemorySegment error = ref.depth()
                    ? heif_h.heif_image_handle_get_depth_image_handle(tmp, image, ref.id(), out)
                    : heif_h.heif_image_handle_get_auxiliary_image_handle(tmp, image, ref.id(), out);
            LibheifImage.checkError(error, "Cannot get auxiliary image " + auxIndex);
            handle = track(out);
        }
        auxHandles.put(key, handle);
        return handle;
    }

    private MemorySegment track(MemorySegment out) {
        MemorySegment handle = out.get(ValueLayout.ADDRESS, 0);
        handles.add(handle);
        return handle;
    }

    /**
     * @return information about the image including its thumbnails,
     * auxiliary images and color information (cached)
     */
    HeifImageInfo info(int imageIndex) throws IOException {
        HeifImageInfo info = infos.get(imageIndex);
        if (info != null) {
            return info;
        }
        MemorySegment handle = imageHandle(imageIndex);
        List<HeifImageInfo> thumbnails = new ArrayList<>();
        int count = heif_h.heif_image_handle_get_number_of_thumbnails(handle);
        for (int i = 0; i < count; i++) {
            thumbnails.add(info(thumbnailHandle(imageIndex, i), List.of(), List.of()));
        }
        List<HeifAuxiliaryInfo> aux = new ArrayList<>();
        List<AuxRef> refs = auxRefs(imageIndex);
        for (int i = 0; i < refs.size(); i++) {
            aux.add(auxiliaryInfo(auxiliaryHandle(imageIndex, i), refs.get(i)));
        }
        info = info(handle, thumbnails, aux);
        infos.put(imageIndex, info);
        return info;
    }

    private HeifImageInfo info(MemorySegment handle, List<HeifImageInfo> thumbnails, List<HeifAuxiliaryInfo> aux) throws IOException {
        return new HeifImageInfo(
                heif_h.heif_image_handle_get_width(handle),
                heif_h.heif_image_handle_get_height(handle),
                heif_h.heif_image_handle_get_luma_bits_per_pixel(handle),
                heif_h.heif_image_handle_has_alpha_channel(handle) != 0,
                heif_h.heif_image_handle_is_premultiplied_alpha(handle) != 0,
                heif_h.heif_context_get_number_of_top_level_images(ctx),
                thumbnails,
                iccProfile(handle),
                colorInfo(handle),
                aux);
    }

    private static HeifAuxiliaryInfo auxiliaryInfo(MemorySegment auxHandle, AuxRef ref) {
        String type;
        HeifDepthInfo depth = null;
        try (Arena tmp = Arena.ofConfined()) {
            if (ref.depth()) {
                type = "depth";
                MemorySegment out = tmp.allocate(heif_h.C_POINTER);
                if (heif_h.heif_image_handle_get_depth_image_representation_info(auxHandle, ref.id(), out) != 0) {
                    MemorySegment ptr = out.get(ValueLayout.ADDRESS, 0);
                    if (!ptr.equals(MemorySegment.NULL)) {
                        MemorySegment d = ptr.reinterpret(heif_depth_representation_info.layout().byteSize());
                        depth = new HeifDepthInfo(heif_depth_representation_info.depth_representation_type(d),
                                heif_depth_representation_info.has_z_near(d) != 0 ? heif_depth_representation_info.z_near(d) : null,
                                heif_depth_representation_info.has_z_far(d) != 0 ? heif_depth_representation_info.z_far(d) : null,
                                heif_depth_representation_info.has_d_min(d) != 0 ? heif_depth_representation_info.d_min(d) : null,
                                heif_depth_representation_info.has_d_max(d) != 0 ? heif_depth_representation_info.d_max(d) : null);
                        heif_h.heif_depth_representation_info_free(ptr);
                    }
                }
            } else {
                MemorySegment out = tmp.allocate(heif_h.C_POINTER);
                MemorySegment error = heif_h.heif_image_handle_get_auxiliary_type(tmp, auxHandle, out);
                MemorySegment str = out.get(ValueLayout.ADDRESS, 0);
                if (org.libheif.nativ.heif_error.code(error) == 0 && !str.equals(MemorySegment.NULL)) {
                    type = str.reinterpret(Long.MAX_VALUE).getString(0);
                    heif_h.heif_image_handle_release_auxiliary_type(auxHandle, out);
                } else {
                    type = "";
                }
            }
        }
        HeifAuxiliaryInfo.Kind kind = ref.depth() ? HeifAuxiliaryInfo.Kind.DEPTH : HeifAuxiliaryInfo.Kind.of(type);
        return new HeifAuxiliaryInfo(kind, type,
                heif_h.heif_image_handle_get_width(auxHandle),
                heif_h.heif_image_handle_get_height(auxHandle),
                heif_h.heif_image_handle_get_luma_bits_per_pixel(auxHandle),
                depth);
    }

    /**
     * @return nclx color information with HDR metadata or null if there is
     * neither nclx nor HDR metadata
     */
    private static HeifColorInfo colorInfo(MemorySegment handle) {
        try (Arena tmp = Arena.ofConfined()) {
            int primaries = 2;
            int transfer = 2;
            int matrix = 2;
            boolean fullRange = true;
            boolean hasNclx = false;
            MemorySegment out = tmp.allocate(heif_h.C_POINTER);
            MemorySegment error = heif_h.heif_image_handle_get_nclx_color_profile(tmp, handle, out);
            if (org.libheif.nativ.heif_error.code(error) == 0) {
                MemorySegment ptr = out.get(ValueLayout.ADDRESS, 0);
                if (!ptr.equals(MemorySegment.NULL)) {
                    MemorySegment nclx = ptr.reinterpret(heif_color_profile_nclx.layout().byteSize());
                    primaries = heif_color_profile_nclx.color_primaries(nclx);
                    transfer = heif_color_profile_nclx.transfer_characteristics(nclx);
                    matrix = heif_color_profile_nclx.matrix_coefficients(nclx);
                    fullRange = heif_color_profile_nclx.full_range_flag(nclx) != 0;
                    heif_h.heif_nclx_color_profile_free(ptr);
                    hasNclx = true;
                }
            }
            Integer maxCll = null;
            Integer maxFall = null;
            MemorySegment clli = tmp.allocate(heif_content_light_level.layout());
            if (heif_h.heif_image_handle_get_content_light_level(handle, clli) != 0) {
                maxCll = Short.toUnsignedInt(heif_content_light_level.max_content_light_level(clli));
                maxFall = Short.toUnsignedInt(heif_content_light_level.max_pic_average_light_level(clli));
            }
            HeifColorInfo.MasteringDisplay mastering = null;
            MemorySegment mdcv = tmp.allocate(heif_mastering_display_colour_volume.layout());
            if (heif_h.heif_image_handle_get_mastering_display_colour_volume(handle, mdcv) != 0) {
                MemorySegment decoded = tmp.allocate(heif_decoded_mastering_display_colour_volume.layout());
                if (org.libheif.nativ.heif_error.code(heif_h.heif_mastering_display_colour_volume_decode(tmp, mdcv, decoded)) == 0) {
                    MemorySegment xs = heif_decoded_mastering_display_colour_volume.display_primaries_x(decoded);
                    MemorySegment ys = heif_decoded_mastering_display_colour_volume.display_primaries_y(decoded);
                    float[] px = new float[3];
                    float[] py = new float[3];
                    for (int i = 0; i < 3; i++) {
                        px[i] = xs.getAtIndex(ValueLayout.JAVA_FLOAT, i);
                        py[i] = ys.getAtIndex(ValueLayout.JAVA_FLOAT, i);
                    }
                    mastering = new HeifColorInfo.MasteringDisplay(px, py,
                            heif_decoded_mastering_display_colour_volume.white_point_x(decoded),
                            heif_decoded_mastering_display_colour_volume.white_point_y(decoded),
                            heif_decoded_mastering_display_colour_volume.max_display_mastering_luminance(decoded),
                            heif_decoded_mastering_display_colour_volume.min_display_mastering_luminance(decoded));
                }
            }
            if (!hasNclx && maxCll == null && mastering == null) {
                return null;
            }
            return new HeifColorInfo(primaries, transfer, matrix, fullRange, maxCll, maxFall, mastering);
        }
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

    /** @return the ICC profile attached to a decoded image or null */
    private static byte[] imageIccProfile(MemorySegment image) {
        long size = heif_h.heif_image_get_raw_color_profile_size(image);
        if (size <= 0 || size > 16 * 1024 * 1024) {
            return null;
        }
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment data = tmp.allocate(size);
            if (org.libheif.nativ.heif_error.code(heif_h.heif_image_get_raw_color_profile(tmp, image, data)) != 0) {
                return null;
            }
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

    // --- decoding of images, thumbnails and auxiliary images ---

    /**
     * Decodes an image (or a thumbnail) into the requested pixel format.
     *
     * @param thumbnailIndex index of the thumbnail or -1
     * @param minWidth if &gt; 0 (or minHeight): use the smallest thumbnail of
     * at least this size (only if thumbnailIndex is -1)
     * @param listener progress/cancel listener or null
     */
    DecodedImage<?> decode(int imageIndex, int thumbnailIndex, int minWidth, int minHeight,
            PixelFormat format, HeifDecodingListener listener) throws IOException {
        if (format.isAux()) {
            throw new IllegalArgumentException("Use decodeAuxiliary for " + format);
        }
        HeifImageInfo info = info(imageIndex);
        MemorySegment handle = imageHandle(imageIndex);
        HeifImageInfo source = info;
        if (thumbnailIndex < 0 && (minWidth > 0 || minHeight > 0)) {
            thumbnailIndex = smallestThumbnail(info, minWidth, minHeight);
        }
        if (thumbnailIndex >= 0) {
            handle = thumbnailHandle(imageIndex, thumbnailIndex);
            source = info.thumbnails().get(thumbnailIndex);
        }
        boolean alpha = format == PixelFormat.RGBA || format == PixelFormat.ARGB || source.hasAlpha();
        int channels = alpha ? 4 : 3;
        // 8 bit sources: decode 8 bit and expand exactly (* 257) if 16 bit are requested
        boolean decode16 = format.is16() && source.bitDepth() > 8;
        int chroma = chroma(channels, decode16);
        checkArraySize((long) source.width() * source.height(), format == PixelFormat.ARGB ? 1 : channels);
        byte[] icc = source.iccProfile() != null ? source.iccProfile() : info.iccProfile();
        MemorySegment image = decodeHandle(handle, heif_h.heif_colorspace_RGB(), chroma, listener);
        return convertImage(image, info, channels, format, true, icc, thumbnailIndex >= 0, 0);
    }

    /**
     * Decodes an auxiliary image (depth map, gain map, matte, ...) without
     * color management: monochrome images as 1 channel, others as RGB.
     *
     * @param auxIndex index in {@link HeifImageInfo#auxiliaryImages()}
     */
    DecodedImage<?> decodeAuxiliary(int imageIndex, int auxIndex, boolean sixteenBit, HeifDecodingListener listener) throws IOException {
        HeifImageInfo info = info(imageIndex);
        MemorySegment handle = auxiliaryHandle(imageIndex, auxIndex);
        HeifAuxiliaryInfo aux = info.auxiliaryImages().get(auxIndex);
        boolean mono = isMonochrome(handle);
        int channels = mono ? 1 : 3;
        boolean decode16 = sixteenBit && aux.bitDepth() > 8;
        checkArraySize((long) aux.width() * aux.height(), channels);
        MemorySegment image = mono
                ? decodeHandle(handle, heif_h.heif_colorspace_monochrome(), heif_h.heif_chroma_monochrome(), listener)
                : decodeHandle(handle, heif_h.heif_colorspace_RGB(), chroma(channels, decode16), listener);
        return convertImage(image, info, channels, sixteenBit ? PixelFormat.AUX16 : PixelFormat.AUX, false, null, false, 0);
    }

    private static boolean isMonochrome(MemorySegment handle) {
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment cs = tmp.allocate(ValueLayout.JAVA_INT);
            MemorySegment chroma = tmp.allocate(ValueLayout.JAVA_INT);
            MemorySegment error = heif_h.heif_image_handle_get_preferred_decoding_colorspace(tmp, handle, cs, chroma);
            return org.libheif.nativ.heif_error.code(error) == 0
                    && (cs.get(ValueLayout.JAVA_INT, 0) == heif_h.heif_colorspace_monochrome()
                    || chroma.get(ValueLayout.JAVA_INT, 0) == heif_h.heif_chroma_monochrome());
        }
    }

    private static int chroma(int channels, boolean sixteenBit) {
        if (sixteenBit) {
            return channels == 4 ? heif_h.heif_chroma_interleaved_RRGGBBAA_LE() : heif_h.heif_chroma_interleaved_RRGGBB_LE();
        }
        return channels == 4 ? heif_h.heif_chroma_interleaved_RGBA() : heif_h.heif_chroma_interleaved_RGB();
    }

    /**
     * Calls heif_decode_image.
     *
     * @return the decoded heif_image (must be released, done by
     * {@link #convertImage})
     */
    private static MemorySegment decodeHandle(MemorySegment handle, int colorspace, int chroma, HeifDecodingListener listener) throws IOException {
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment options = listener != null ? decodingOptions(tmp, listener) : MemorySegment.NULL;
            try {
                MemorySegment imageSeg = tmp.allocate(heif_h.C_POINTER);
                LibheifImage.checkError(heif_h.heif_decode_image(tmp, handle, imageSeg, colorspace, chroma, options), "Cannot decode image");
                MemorySegment image = imageSeg.get(ValueLayout.ADDRESS, 0);
                logDecodingWarnings(tmp, image);
                return image;
            } finally {
                if (!options.equals(MemorySegment.NULL)) {
                    heif_h.heif_decoding_options_free(options);
                }
            }
        }
    }

    /**
     * Copies a decoded heif_image (interleaved RGB(A) or monochrome, 8 or 16
     * bit storage) row by row into the requested Java format: undoes
     * premultiplied alpha, converts an ICC profile to sRGB (if enabled and
     * colorManaged) and scales the samples to 8 or 16 bit. Always releases
     * the heif_image.
     *
     * @param channels channels of the decoded image (1, 3 or 4)
     * @param iccFallback profile of the handle, used if the decoded image has
     * none
     */
    private static DecodedImage<?> convertImage(MemorySegment image, HeifImageInfo info, int channels, PixelFormat format,
            boolean colorManaged, byte[] iccFallback, boolean thumbnail, int durationMillis) throws IOException {
        try {
            int channel = channels == 1 ? heif_h.heif_channel_Y() : heif_h.heif_channel_interleaved();
            int height = heif_h.heif_image_get_height(image, channel);
            int width = heif_h.heif_image_get_width(image, channel);
            long pixelCount = (long) width * height;
            checkArraySize(pixelCount, format == PixelFormat.ARGB ? 1 : channels);
            int storageBits = heif_h.heif_image_get_bits_per_pixel(image, channel) / channels;
            int rangeBits = heif_h.heif_image_get_bits_per_pixel_range(image, channel);

            MemorySegment planeData;
            int planeStride;
            try (Arena tmp = Arena.ofConfined()) {
                MemorySegment strideSegm = tmp.allocate(heif_h.C_INT);
                planeData = heif_h.heif_image_get_plane_readonly(image, channel, strideSegm);
                planeStride = strideSegm.get(ValueLayout.JAVA_INT, 0);
            }
            if (planeData.equals(MemorySegment.NULL)) {
                throw new IOException("Decoded image has no " + (channels == 1 ? "Y" : "interleaved") + " plane");
            }
            boolean premultiplied = channels == 4 && heif_h.heif_image_is_premultiplied_alpha(image) != 0;
            ICC_Profile profile = null;
            if (colorManaged && channels >= 3 && LibheifImage.isConvertToSrgb()) {
                byte[] icc = imageIccProfile(image);
                profile = ColorProfiles.profileToConvert(icc != null ? icc : iccFallback);
            }
            // stride may contain row padding, therefore copy row by row
            MemorySegment plane = planeData.reinterpret((long) planeStride * height);
            int samplesPerRow = width * channels;
            int bitsPerChannel = format.is16() ? 16 : 8;
            Object pixels;

            if (format == PixelFormat.ARGB && storageBits == 8 && !premultiplied && profile == null) {
                // fast path: read 0xRRGGBBAA ints and rotate to 0xAARRGGBB
                int[] data = new int[(int) pixelCount];
                for (int y = 0; y < height; y++) {
                    MemorySegment.copy(plane, RGBA_BIG_ENDIAN, (long) planeStride * y, data, y * width, width);
                }
                for (int i = 0; i < data.length; i++) {
                    data[i] = Integer.rotateRight(data[i], 8);
                }
                pixels = data;
            } else if (!format.is16()) {
                byte[] data;
                if (storageBits == 8) {
                    data = new byte[(int) (pixelCount * channels)];
                    for (int y = 0; y < height; y++) {
                        MemorySegment.copy(plane, ValueLayout.JAVA_BYTE, (long) planeStride * y, data, y * samplesPerRow, samplesPerRow);
                    }
                } else {
                    data = to8(readShorts(plane, planeStride, height, samplesPerRow, channels == 1), rangeBits);
                }
                // release the native image early (before the color conversion needs memory)
                heif_h.heif_image_release(image);
                image = MemorySegment.NULL;
                if (premultiplied) {
                    unpremultiply(data);
                }
                if (profile != null) {
                    long t = System.nanoTime();
                    data = ColorProfiles.toSrgb(data, width, height, channels == 4, profile);
                    LOG.log(Level.FINE, "ICC to sRGB conversion took {0} ms", (System.nanoTime() - t) / 1_000_000);
                }
                pixels = format == PixelFormat.ARGB ? rgbaToArgb(data) : data;
            } else {
                short[] data;
                if (storageBits == 8) {
                    byte[] bytes = new byte[(int) (pixelCount * channels)];
                    for (int y = 0; y < height; y++) {
                        MemorySegment.copy(plane, ValueLayout.JAVA_BYTE, (long) planeStride * y, bytes, y * samplesPerRow, samplesPerRow);
                    }
                    data = new short[bytes.length];
                    for (int i = 0; i < bytes.length; i++) {
                        data[i] = (short) ((bytes[i] & 0xFF) * 257);
                    }
                } else {
                    data = readShorts(plane, planeStride, height, samplesPerRow, channels == 1);
                    scaleTo16(data, rangeBits);
                }
                heif_h.heif_image_release(image);
                image = MemorySegment.NULL;
                if (premultiplied) {
                    unpremultiply16(data);
                }
                if (profile != null) {
                    data = ColorProfiles.toSrgb16(data, width, height, channels == 4, profile);
                }
                pixels = data;
            }
            int outChannels = format == PixelFormat.ARGB ? 4 : channels;
            return new DecodedImage<>(info, width, height, outChannels, bitsPerChannel, thumbnail, durationMillis, pixels);
        } finally {
            if (!image.equals(MemorySegment.NULL)) {
                heif_h.heif_image_release(image);
            }
        }
    }

    private static short[] readShorts(MemorySegment plane, int planeStride, int height, int samplesPerRow, boolean planar) {
        short[] data = new short[samplesPerRow * height];
        ValueLayout.OfShort layout = planar ? SHORT_NATIVE : SHORT_LE;
        for (int y = 0; y < height; y++) {
            MemorySegment.copy(plane, layout, (long) planeStride * y, data, y * samplesPerRow, samplesPerRow);
        }
        return data;
    }

    /** scales samples with rangeBits (e.g. 10) to the full 16 bit range */
    private static void scaleTo16(short[] data, int rangeBits) {
        if (rangeBits <= 0 || rangeBits >= 16) {
            return;
        }
        int max = (1 << rangeBits) - 1;
        for (int i = 0; i < data.length; i++) {
            int v = Math.min(data[i] & 0xFFFF, max);
            data[i] = (short) ((v * 65535L + max / 2) / max);
        }
    }

    /** reduces samples with rangeBits (e.g. 10) to 8 bit */
    private static byte[] to8(short[] data, int rangeBits) {
        int max = rangeBits <= 0 || rangeBits > 16 ? 65535 : (1 << rangeBits) - 1;
        byte[] out = new byte[data.length];
        for (int i = 0; i < data.length; i++) {
            int v = Math.min(data[i] & 0xFFFF, max);
            out[i] = (byte) ((v * 255 + max / 2) / max);
        }
        return out;
    }

    // --- sequences ---

    /**
     * @return true if the file contains an image sequence (and the loaded
     * libheif supports sequences)
     */
    boolean hasSequence() {
        checkOpen();
        HeifSequenceBindings b = HeifSequenceBindings.get();
        return b != null && b.hasSequence(ctx);
    }

    private static HeifSequenceBindings sequenceBindings() {
        HeifSequenceBindings b = HeifSequenceBindings.get();
        if (b == null) {
            throw new UnsupportedOperationException("The loaded libheif does not support image sequences");
        }
        return b;
    }

    /**
     * @return information about the first visual track
     */
    HeifSequenceInfo sequenceInfo() throws IOException {
        if (!hasSequence()) {
            throw new IllegalStateException("The file contains no image sequence");
        }
        HeifSequenceBindings b = sequenceBindings();
        MemorySegment track = b.track(ctx, 0);
        if (track.equals(MemorySegment.NULL)) {
            throw new IOException("The file contains no visual track");
        }
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment w = tmp.allocate(ValueLayout.JAVA_SHORT);
            MemorySegment h = tmp.allocate(ValueLayout.JAVA_SHORT);
            LibheifImage.checkError(b.resolution(tmp, track, w, h), "Cannot get the resolution of the sequence");
            long timescale = b.sequenceTimescale(ctx);
            long duration = b.sequenceDuration(ctx); // all 1 bits (-1) = unknown
            long durationMillis = timescale > 0 && duration > 0 ? duration * 1000 / timescale : 0;
            int repetitions = b.repetitions(track);
            // 0xFFFFFFFF = infinite -> 0; 0 = uninterpreted edit list -> play once
            int loopCount = repetitions == -1 ? 0 : Math.max(1, repetitions);
            return new HeifSequenceInfo(Short.toUnsignedInt(w.get(ValueLayout.JAVA_SHORT, 0)), Short.toUnsignedInt(h.get(ValueLayout.JAVA_SHORT, 0)),
                    b.hasAlpha(track), durationMillis, loopCount);
        } finally {
            b.release(track);
        }
    }

    /**
     * Opens the first visual track in its own context (libheif keeps the
     * decoding position per context, so each reader starts at the first
     * frame); frames are read with {@link #decodeNextFrame}. Must be released
     * with {@link #releaseTrack} (done on close).
     */
    MemorySegment openTrack() throws IOException {
        checkOpen();
        HeifSequenceBindings b = sequenceBindings();
        MemorySegment context = newContext();
        MemorySegment track = b.track(context, 0);
        if (track.equals(MemorySegment.NULL)) {
            heif_h.heif_context_free(context);
            throw new IOException("The file contains no visual track");
        }
        trackContexts.put(track, context);
        return track;
    }

    void releaseTrack(MemorySegment track) {
        MemorySegment context = trackContexts.remove(track);
        if (context != null) {
            sequenceBindings().release(track);
            heif_h.heif_context_free(context);
        }
    }

    /**
     * Decodes the next frame of the track.
     *
     * @return the frame or null after the last frame
     */
    DecodedImage<?> decodeNextFrame(MemorySegment track, PixelFormat format, HeifDecodingListener listener) throws IOException {
        checkOpen();
        if (format.isAux()) {
            throw new IllegalArgumentException("Not supported for sequences: " + format);
        }
        HeifSequenceBindings b = sequenceBindings();
        boolean alpha = format == PixelFormat.RGBA || format == PixelFormat.ARGB || b.hasAlpha(track);
        int channels = alpha ? 4 : 3;
        MemorySegment image;
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment options = decodingOptions(tmp, listener);
            // play the media timeline once, repetitions are reported as loopCount
            heif_decoding_options.ignore_sequence_editlist(options, 1);
            try {
                MemorySegment out = tmp.allocate(heif_h.C_POINTER);
                MemorySegment error = b.decodeNextImage(tmp, track, out, heif_h.heif_colorspace_RGB(), chroma(channels, format.is16()), options);
                if (org.libheif.nativ.heif_error.code(error) == heif_h.heif_error_End_of_sequence()) {
                    return null;
                }
                LibheifImage.checkError(error, "Cannot decode sequence frame");
                image = out.get(ValueLayout.ADDRESS, 0);
                logDecodingWarnings(tmp, image);
            } finally {
                heif_h.heif_decoding_options_free(options);
            }
        }
        long timescale = b.timescale(track);
        int durationMillis = timescale > 0 ? (int) Math.min(Integer.MAX_VALUE, b.duration(image) * 1000 / timescale) : 0;
        return convertImage(image, null, channels, format, true, null, false, durationMillis);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (!trackContexts.isEmpty()) {
            HeifSequenceBindings b = HeifSequenceBindings.get();
            for (Map.Entry<MemorySegment, MemorySegment> e : trackContexts.entrySet()) {
                b.release(e.getKey());
                heif_h.heif_context_free(e.getValue());
            }
            trackContexts.clear();
        }
        for (MemorySegment handle : handles) {
            heif_h.heif_image_handle_release(handle);
        }
        handles.clear();
        imageHandles.clear();
        thumbnailHandles.clear();
        auxHandles.clear();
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

    /** Undoes premultiplied alpha of 16 bit RGBA samples */
    private static void unpremultiply16(short[] rgba) {
        for (int i = 0; i < rgba.length; i += 4) {
            int a = rgba[i + 3] & 0xFFFF;
            if (a != 0 && a != 65535) {
                for (int c = 0; c < 3; c++) {
                    rgba[i + c] = (short) Math.min(65535L, ((rgba[i + c] & 0xFFFFL) * 65535 + a / 2) / a);
                }
            }
        }
    }

    /**
     * Allocates decoding options with the progress and cancel callbacks of
     * the listener (if not null). The upcall stubs live in the given arena; libheif joins
     * all its decoding threads before heif_decode_image returns.
     */
    private static MemorySegment decodingOptions(Arena arena, HeifDecodingListener listener) throws IOException {
        MemorySegment options = heif_h.heif_decoding_options_alloc();
        if (options.equals(MemorySegment.NULL)) {
            throw new IOException("Cannot allocate libheif decoding options");
        }
        options = options.reinterpret(heif_decoding_options.layout().byteSize());
        if (listener == null) {
            return options;
        }
        AtomicInteger total = new AtomicInteger();
        // log a failing listener only once per decoding (it is called per tile)
        AtomicBoolean logged = new AtomicBoolean();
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
