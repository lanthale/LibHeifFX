package org.libheifimageio;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Iterator;
import javax.imageio.IIOException;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.stream.ImageInputStream;
import org.libheifjava.LibheifImage;

/**
 * ImageIO reader for HEIF/HEIC/AVIF images. Decodes the primary image with
 * libheif into a {@link BufferedImage} of type TYPE_INT_ARGB.
 * <p>
 * Supported: source region and source subsampling of {@link ImageReadParam}.
 * Not supported: image sequences/thumbnails (only the primary image, index 0)
 * and ImageIO metadata (use {@link LibheifImage#getMetaData()}).
 *
 * @author Clemens Lanthaler
 */
public class HEIFImageReader extends ImageReader {

    private int[] pixels;
    private int width = -1;
    private int height = -1;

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
        pixels = null;
        width = -1;
        height = -1;
    }

    private void checkIndex(int imageIndex) {
        if (imageIndex != 0) {
            throw new IndexOutOfBoundsException("Only the primary image (index 0) is supported, got " + imageIndex);
        }
    }

    /**
     * Reads the whole stream and decodes it once; the result is cached until
     * the input changes.
     */
    private void decode() throws IOException {
        if (pixels != null) {
            return;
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
        LibheifImage libheif = new LibheifImage();
        try {
            pixels = libheif.readArgbPixelDataFromBytes(buffer.toByteArray());
        } catch (IOException ex) {
            throw new IIOException("Cannot decode HEIF/AVIF image: " + ex.getMessage(), ex);
        }
        width = libheif.getImageWidth();
        height = libheif.getImageHeight();
    }

    @Override
    public int getNumImages(boolean allowSearch) throws IOException {
        return 1;
    }

    @Override
    public int getWidth(int imageIndex) throws IOException {
        checkIndex(imageIndex);
        decode();
        return width;
    }

    @Override
    public int getHeight(int imageIndex) throws IOException {
        checkIndex(imageIndex);
        decode();
        return height;
    }

    @Override
    public Iterator<ImageTypeSpecifier> getImageTypes(int imageIndex) throws IOException {
        checkIndex(imageIndex);
        return Collections.singletonList(ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_INT_ARGB)).iterator();
    }

    @Override
    public IIOMetadata getStreamMetadata() {
        return null;
    }

    @Override
    public IIOMetadata getImageMetadata(int imageIndex) {
        checkIndex(imageIndex);
        return null;
    }

    @Override
    public BufferedImage read(int imageIndex, ImageReadParam param) throws IOException {
        checkIndex(imageIndex);
        clearAbortRequest();
        processImageStarted(imageIndex);
        decode();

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

        BufferedImage image = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_ARGB);
        int[] dest = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < outH; y++) {
            if (abortRequested()) {
                processReadAborted();
                return image;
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
                processImageProgress(100f * y / outH);
            }
        }
        processImageComplete();
        return image;
    }
}
