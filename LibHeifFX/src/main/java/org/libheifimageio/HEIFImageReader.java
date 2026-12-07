package org.libheifimageio;

import java.awt.Rectangle;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferInt;
import java.awt.image.DataBufferUShort;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import javax.imageio.IIOException;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.stream.ImageInputStream;
import org.libheifjava.DecodedImage;
import org.libheifjava.HeifDecodingListener;
import org.libheifjava.HeifException;
import org.libheifjava.HeifFile;
import org.libheifjava.HeifImageInfo;
import org.libheifjava.HeifSequenceInfo;
import org.libheifjava.HeifSequenceReader;
import org.libheifjava.LibheifImage;

/**
 * ImageIO reader for HEIF/HEIC/AVIF images. Decodes the images with libheif
 * into a {@link BufferedImage} of type TYPE_INT_ARGB (images with alpha
 * channel) or TYPE_INT_RGB. Images with more than 8 bit per channel can
 * also be read with 16 bit per channel: use the second type of
 * {@link #getImageTypes(int)} as destination type of the
 * {@link ImageReadParam}.
 * <p>
 * Supported: all top level images of a file (index 0 = primary image),
 * thumbnails, source region and source subsampling of {@link ImageReadParam},
 * progress and {@link #abort()} (per tile of grid images).
 * Pixels are converted to sRGB if the image has an ICC profile (see
 * {@link LibheifImage#setConvertToSrgb(boolean)}).
 * <p>
 * Image sequences (animated AVIF, HEIF sequences): the image indices are the
 * frames. The number of frames is not stored in the file:
 * {@code getNumImages(false)} returns -1, {@code getNumImages(true)} decodes
 * all frames once. Frames are decoded sequentially; reading an earlier frame
 * restarts at the first frame. The display duration of a frame is returned
 * by {@link #getFrameDurationMillis(int)}.
 * <p>
 * Not supported: ImageIO metadata (use {@link LibheifImage#getMetaData()},
 * {@link LibheifImage#readExif(byte[])}), auxiliary images (use
 * {@link HeifFile}).
 *
 * @author Clemens Lanthaler
 */
public class HEIFImageReader extends ImageReader {

    /** the opened file (container parsed once) until the input changes */
    private HeifFile heifFile;
    /** decoded pixels of the image index {@link #decodedIndex} */
    private DecodedImage<?> decoded;
    private int decodedIndex = -1;
    private boolean decoded16;

    /** sequence: null = not yet checked */
    private Boolean sequence;
    private HeifSequenceInfo sequenceInfo;
    private HeifSequenceReader frames;
    /** index of the frame the sequence reader returns next */
    private int nextFrame;
    /** number of frames, -1 = unknown */
    private int frameCount = -1;
    /** durations of the frames read so far */
    private final List<Integer> frameDurations = new ArrayList<>();

    public HEIFImageReader(ImageReaderSpi originatingProvider) {
        super(originatingProvider);
    }

    @Override
    public void setInput(Object input, boolean seekForwardOnly, boolean ignoreMetadata) {
        super.setInput(input, seekForwardOnly, ignoreMetadata);
        resetDecoded();
    }

    @Override
    public void reset() {
        super.reset();
        resetDecoded();
    }

    @Override
    public void dispose() {
        resetDecoded();
    }

    private void resetDecoded() {
        if (heifFile != null) {
            heifFile.close(); // also releases the sequence track
            heifFile = null;
        }
        decoded = null;
        decodedIndex = -1;
        sequence = null;
        sequenceInfo = null;
        frames = null;
        nextFrame = 0;
        frameCount = -1;
        frameDurations.clear();
    }

    /**
     * Reads the whole stream once and opens it with libheif; kept until the
     * input changes.
     */
    private HeifFile heifFile() throws IOException {
        if (heifFile != null) {
            return heifFile;
        }
        if (!(input instanceof ImageInputStream stream)) {
            throw new IllegalStateException("Input not set or not an ImageInputStream");
        }
        HEIFImageReaderSpi.ensureNativeLibsLoaded();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[64 * 1024];
        int n;
        while ((n = stream.read(chunk)) != -1) {
            buffer.write(chunk, 0, n);
        }
        try {
            heifFile = HeifFile.open(buffer.toByteArray());
        } catch (IOException ex) {
            throw wrap("Cannot read HEIF/AVIF image: ", ex);
        }
        return heifFile;
    }

    private static IIOException wrap(String text, IOException ex) {
        return ex instanceof IIOException iio ? iio : new IIOException(text + ex.getMessage(), ex);
    }

    /**
     * @return true if the file contains an image sequence; the image indices
     * are then the frames
     * @throws IOException if the file cannot be read
     */
    public boolean isSequence() throws IOException {
        if (sequence == null) {
            HeifFile file = heifFile();
            sequence = file.hasSequence();
            if (sequence) {
                try {
                    sequenceInfo = file.sequenceInfo();
                } catch (IOException ex) {
                    throw wrap("Cannot read HEIF/AVIF sequence: ", ex);
                }
            }
        }
        return sequence;
    }

    /**
     * Reads the image information from the container without decoding the
     * pixels (fast path for getWidth/getHeight/getNumImages).
     */
    private HeifImageInfo info(int imageIndex) throws IOException {
        HeifFile file = heifFile();
        try {
            return file.info(imageIndex);
        } catch (IOException ex) {
            throw wrap("Cannot read HEIF/AVIF image: ", ex);
        }
    }

    private HeifImageInfo thumbnailInfo(int imageIndex, int thumbnailIndex) throws IOException {
        if (isSequence()) {
            throw new IndexOutOfBoundsException("Frames of a sequence have no thumbnails");
        }
        List<HeifImageInfo> thumbnails = info(imageIndex).thumbnails();
        if (thumbnailIndex < 0 || thumbnailIndex >= thumbnails.size()) {
            throw new IndexOutOfBoundsException("thumbnailIndex " + thumbnailIndex + " not in [0, " + thumbnails.size() + ")");
        }
        return thumbnails.get(thumbnailIndex);
    }

    private boolean hasAlpha(int imageIndex) throws IOException {
        return isSequence() ? sequenceInfo.hasAlpha() : info(imageIndex).hasAlpha();
    }

    private void setListener(HeifFile file, boolean reportProgress) {
        file.setDecodingListener(new HeifDecodingListener() {
            @Override
            public void progress(int done, int total) {
                if (total > 0 && reportProgress) {
                    processImageProgress(90f * done / total);
                }
            }

            @Override
            public boolean isCanceled() {
                return abortRequested();
            }
        });
    }

    /**
     * Decodes an image, thumbnail or frame; progress is reported from 0 to
     * 90%, {@link #abort()} cancels the decoding.
     *
     * @param sixteenBit true: short[] with 16 bit samples, false: ARGB int[]
     * @return the decoded image or null if aborted
     */
    private DecodedImage<?> decode(int imageIndex, int thumbnailIndex, boolean sixteenBit) throws IOException {
        if (thumbnailIndex < 0 && decoded != null && decodedIndex == imageIndex && decoded16 == sixteenBit) {
            return decoded;
        }
        HeifFile file = heifFile();
        setListener(file, thumbnailIndex < 0);
        try {
            DecodedImage<?> result;
            if (isSequence()) {
                result = frame(imageIndex, sixteenBit);
            } else if (sixteenBit) {
                result = file.decode16(imageIndex);
            } else {
                result = file.decodeThumbnailArgb(imageIndex, thumbnailIndex);
            }
            if (thumbnailIndex < 0) {
                decoded = result;
                decodedIndex = imageIndex;
                decoded16 = sixteenBit;
            }
            return result;
        } catch (HeifException ex) {
            if (ex.getErrorCode() == HeifException.CANCELED) {
                return null;
            }
            throw wrap("Cannot decode HEIF/AVIF image: ", ex);
        } catch (IOException ex) {
            throw wrap("Cannot decode HEIF/AVIF image: ", ex);
        }
    }

    /**
     * Decodes the frames sequentially up to the requested one; reopens the
     * track for an earlier frame.
     */
    private DecodedImage<?> frame(int frameIndex, boolean sixteenBit) throws IOException {
        if (frameIndex < 0 || (frameCount >= 0 && frameIndex >= frameCount)) {
            throw new IndexOutOfBoundsException("frame " + frameIndex + " not in [0, " + (frameCount < 0 ? "?" : frameCount) + ")");
        }
        if (frames == null || frameIndex < nextFrame) {
            if (frames != null) {
                frames.close();
            }
            frames = heifFile().openSequence();
            nextFrame = 0;
        }
        while (true) {
            DecodedImage<?> frame = nextFrame == frameIndex && sixteenBit ? frames.next16() : frames.nextArgb();
            if (frame == null) {
                frameCount = nextFrame;
                throw new IndexOutOfBoundsException("frame " + frameIndex + " not in [0, " + frameCount + ")");
            }
            if (nextFrame == frameDurations.size()) {
                frameDurations.add(frame.durationMillis());
            }
            if (nextFrame++ == frameIndex) {
                return frame;
            }
        }
    }

    /**
     * @param imageIndex index of the frame
     * @return display duration of a frame of an image sequence in
     * milliseconds, 0 for still images; decodes the frames up to this one if
     * they were not read yet
     * @throws IOException if the frame cannot be decoded
     */
    public int getFrameDurationMillis(int imageIndex) throws IOException {
        if (!isSequence()) {
            return 0;
        }
        if (imageIndex >= frameDurations.size()) {
            decode(imageIndex, -1, false);
        }
        return frameDurations.get(imageIndex);
    }

    /**
     * @return number of loops of the animation (0 = endless), 1 for still
     * images
     * @throws IOException if the file cannot be read
     */
    public int getLoopCount() throws IOException {
        return isSequence() ? sequenceInfo.loopCount() : 1;
    }

    private static int imageType(boolean alpha) {
        return alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
    }

    private static ImageTypeSpecifier type16(boolean alpha) {
        return ImageTypeSpecifier.createInterleaved(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                alpha ? new int[]{0, 1, 2, 3} : new int[]{0, 1, 2}, DataBuffer.TYPE_USHORT, alpha, false);
    }

    @Override
    public int getNumImages(boolean allowSearch) throws IOException {
        if (!isSequence()) {
            return Math.max(1, heifFile().getNumberOfImages());
        }
        if (frameCount < 0 && allowSearch) {
            // decodes the remaining frames (the file does not store the count)
            try {
                frame(Integer.MAX_VALUE - 1, false);
            } catch (IndexOutOfBoundsException expected) {
                // frameCount is set now
            }
            decoded = null;
            decodedIndex = -1;
        }
        return frameCount;
    }

    @Override
    public int getWidth(int imageIndex) throws IOException {
        return isSequence() ? sequenceInfo.width() : info(imageIndex).width();
    }

    @Override
    public int getHeight(int imageIndex) throws IOException {
        return isSequence() ? sequenceInfo.height() : info(imageIndex).height();
    }

    /**
     * The first type (TYPE_INT_ARGB/TYPE_INT_RGB) is the default; for images
     * with more than 8 bit per channel and for sequences an interleaved sRGB
     * type with 16 bit unsigned samples follows.
     */
    @Override
    public Iterator<ImageTypeSpecifier> getImageTypes(int imageIndex) throws IOException {
        boolean alpha = hasAlpha(imageIndex);
        ImageTypeSpecifier type8 = ImageTypeSpecifier.createFromBufferedImageType(imageType(alpha));
        if (isSequence() || info(imageIndex).bitDepth() > 8) {
            return List.of(type8, type16(alpha)).iterator();
        }
        return List.of(type8).iterator();
    }

    @Override
    public IIOMetadata getStreamMetadata() {
        return null;
    }

    @Override
    public IIOMetadata getImageMetadata(int imageIndex) {
        return null;
    }

    @Override
    public boolean readerSupportsThumbnails() {
        return true;
    }

    @Override
    public int getNumThumbnails(int imageIndex) throws IOException {
        return isSequence() ? 0 : info(imageIndex).numberOfThumbnails();
    }

    @Override
    public int getThumbnailWidth(int imageIndex, int thumbnailIndex) throws IOException {
        return thumbnailInfo(imageIndex, thumbnailIndex).width();
    }

    @Override
    public int getThumbnailHeight(int imageIndex, int thumbnailIndex) throws IOException {
        return thumbnailInfo(imageIndex, thumbnailIndex).height();
    }

    @Override
    public BufferedImage readThumbnail(int imageIndex, int thumbnailIndex) throws IOException {
        HeifImageInfo thumbInfo = thumbnailInfo(imageIndex, thumbnailIndex);
        clearAbortRequest();
        processThumbnailStarted(imageIndex, thumbnailIndex);
        DecodedImage<?> thumb = decode(imageIndex, thumbnailIndex, false);
        if (thumb == null) {
            processReadAborted();
            return null;
        }
        BufferedImage image = new BufferedImage(thumb.width(), thumb.height(), imageType(thumbInfo.hasAlpha()));
        int[] dest = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        System.arraycopy((int[]) thumb.pixels(), 0, dest, 0, dest.length);
        processThumbnailComplete();
        return image;
    }

    /** @return true if the param requests a destination with 16 bit samples */
    private static boolean wants16(ImageReadParam param) {
        ImageTypeSpecifier type = param != null ? param.getDestinationType() : null;
        if (type == null && param != null && param.getDestination() != null) {
            type = new ImageTypeSpecifier(param.getDestination());
        }
        return type != null && type.getSampleModel().getDataType() == DataBuffer.TYPE_USHORT;
    }

    @Override
    public BufferedImage read(int imageIndex, ImageReadParam param) throws IOException {
        boolean alpha = hasAlpha(imageIndex);
        boolean sixteenBit = wants16(param);
        clearAbortRequest();
        processImageStarted(imageIndex);
        DecodedImage<?> image = decode(imageIndex, -1, sixteenBit);
        if (image == null) {
            processReadAborted();
            return null;
        }
        int width = image.width();
        int height = image.height();

        Rectangle region = new Rectangle(0, 0, width, height);
        int xSub = 1;
        int ySub = 1;
        if (param != null) {
            if (param.getSourceRegion() != null) {
                region = region.intersection(param.getSourceRegion());
            }
            xSub = param.getSourceXSubsampling();
            ySub = param.getSourceYSubsampling();
            region.x += param.getSubsamplingXOffset();
            region.y += param.getSubsamplingYOffset();
            region.width -= param.getSubsamplingXOffset();
            region.height -= param.getSubsamplingYOffset();
        }
        if (region.width <= 0 || region.height <= 0) {
            throw new IllegalArgumentException("Source region is empty");
        }
        int outW = (region.width + xSub - 1) / xSub;
        int outH = (region.height + ySub - 1) / ySub;

        BufferedImage result;
        Object dest;
        // array entries per pixel: 1 for ARGB ints, channels for 16 bit samples
        int e;
        if (sixteenBit) {
            // the decoded alpha flag is authoritative (frames: per track)
            result = type16(image.alpha()).createBufferedImage(outW, outH);
            dest = ((DataBufferUShort) result.getRaster().getDataBuffer()).getData();
            e = image.channels();
        } else {
            result = new BufferedImage(outW, outH, imageType(alpha));
            dest = ((DataBufferInt) result.getRaster().getDataBuffer()).getData();
            e = 1;
        }
        Object pixels = image.pixels();
        for (int y = 0; y < outH; y++) {
            if (abortRequested()) {
                processReadAborted();
                return result;
            }
            int srcRow = ((region.y + y * ySub) * width + region.x) * e;
            int destRow = y * outW * e;
            if (xSub == 1) {
                System.arraycopy(pixels, srcRow, dest, destRow, outW * e);
            } else if (pixels instanceof int[] src && dest instanceof int[] dst) {
                for (int x = 0; x < outW; x++) {
                    dst[destRow + x] = src[srcRow + x * xSub];
                }
            } else {
                short[] src = (short[]) pixels;
                short[] dst = (short[]) dest;
                for (int x = 0; x < outW; x++) {
                    for (int c = 0; c < e; c++) {
                        dst[destRow + x * e + c] = src[srcRow + x * xSub * e + c];
                    }
                }
            }
            if ((y & 63) == 0) {
                processImageProgress(90f + 10f * y / outH);
            }
        }
        processImageComplete();
        return result;
    }
}
