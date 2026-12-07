package org.libheifimageio;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
import org.libheifjava.LibheifImage;

/**
 * ImageIO reader for HEIF/HEIC/AVIF images. Decodes the images with libheif
 * into a {@link BufferedImage} of type TYPE_INT_ARGB (images with alpha
 * channel) or TYPE_INT_RGB.
 * <p>
 * Supported: all top level images of a file (index 0 = primary image),
 * thumbnails, source region and source subsampling of {@link ImageReadParam},
 * progress and {@link #abort()} (per tile of grid images).
 * Pixels are converted to sRGB if the image has an ICC profile (see
 * {@link LibheifImage#setConvertToSrgb(boolean)}).
 * Not supported: ImageIO metadata (use {@link LibheifImage#getMetaData()},
 * {@link LibheifImage#readExif(byte[])}).
 *
 * @author Clemens Lanthaler
 */
public class HEIFImageReader extends ImageReader {

    /** the opened file (container parsed once) until the input changes */
    private HeifFile heifFile;
    /** decoded pixels of the image index {@link #decodedIndex} */
    private DecodedImage<int[]> decoded;
    private int decodedIndex = -1;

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
            heifFile.close();
            heifFile = null;
        }
        decoded = null;
        decodedIndex = -1;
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
        List<HeifImageInfo> thumbnails = info(imageIndex).thumbnails();
        if (thumbnailIndex < 0 || thumbnailIndex >= thumbnails.size()) {
            throw new IndexOutOfBoundsException("thumbnailIndex " + thumbnailIndex + " not in [0, " + thumbnails.size() + ")");
        }
        return thumbnails.get(thumbnailIndex);
    }

    /**
     * Decodes an image or thumbnail; progress is reported from 0 to 90%,
     * {@link #abort()} cancels the decoding.
     *
     * @return the decoded image or null if aborted
     */
    private DecodedImage<int[]> decode(int imageIndex, int thumbnailIndex) throws IOException {
        if (thumbnailIndex < 0 && decoded != null && decodedIndex == imageIndex) {
            return decoded;
        }
        HeifFile file = heifFile();
        file.setDecodingListener(new HeifDecodingListener() {
            @Override
            public void progress(int done, int total) {
                if (total > 0 && thumbnailIndex < 0) {
                    processImageProgress(90f * done / total);
                }
            }

            @Override
            public boolean isCanceled() {
                return abortRequested();
            }
        });
        try {
            DecodedImage<int[]> result = file.decodeThumbnailArgb(imageIndex, thumbnailIndex);
            if (thumbnailIndex < 0) {
                decoded = result;
                decodedIndex = imageIndex;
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

    private static int imageType(HeifImageInfo info) {
        return info.hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
    }

    @Override
    public int getNumImages(boolean allowSearch) throws IOException {
        return Math.max(1, heifFile().getNumberOfImages());
    }

    @Override
    public int getWidth(int imageIndex) throws IOException {
        return info(imageIndex).width();
    }

    @Override
    public int getHeight(int imageIndex) throws IOException {
        return info(imageIndex).height();
    }

    @Override
    public Iterator<ImageTypeSpecifier> getImageTypes(int imageIndex) throws IOException {
        return List.of(ImageTypeSpecifier.createFromBufferedImageType(imageType(info(imageIndex)))).iterator();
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
        return info(imageIndex).numberOfThumbnails();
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
        DecodedImage<int[]> thumb = decode(imageIndex, thumbnailIndex);
        if (thumb == null) {
            processReadAborted();
            return null;
        }
        BufferedImage image = new BufferedImage(thumb.width(), thumb.height(), imageType(thumbInfo));
        int[] dest = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        System.arraycopy(thumb.pixels(), 0, dest, 0, dest.length);
        processThumbnailComplete();
        return image;
    }

    @Override
    public BufferedImage read(int imageIndex, ImageReadParam param) throws IOException {
        HeifImageInfo info = info(imageIndex);
        clearAbortRequest();
        processImageStarted(imageIndex);
        DecodedImage<int[]> image = decode(imageIndex, -1);
        if (image == null) {
            processReadAborted();
            return null;
        }
        int width = image.width();
        int height = image.height();
        int[] pixels = image.pixels();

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

        BufferedImage result = new BufferedImage(outW, outH, imageType(info));
        int[] dest = ((DataBufferInt) result.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < outH; y++) {
            if (abortRequested()) {
                processReadAborted();
                return result;
            }
            int srcRow = (region.y + y * ySub) * width + region.x;
            if (xSub == 1) {
                System.arraycopy(pixels, srcRow, dest, y * outW, outW);
            } else {
                for (int x = 0; x < outW; x++) {
                    dest[y * outW + x] = pixels[srcRow + x * xSub];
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
