/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package org.libheiffx;

import org.libheiffx.dimension.DimensionProvider;
import com.sun.javafx.iio.ImageFrame;
import com.sun.javafx.iio.ImageMetadata;
import com.sun.javafx.iio.ImageStorage;
import com.sun.javafx.iio.common.ImageLoaderImpl;
import com.sun.javafx.iio.common.ImageTools;
import org.libheifjava.DecodedImage;
import org.libheifjava.HeifFile;
import org.libheifjava.HeifSequenceInfo;
import org.libheifjava.HeifSequenceReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javafx.stage.Screen;

/**
 * Class to load the raw image requested by the input stream
 *
 * @author Clemens Lanthaler
 */
public class HEIFImageLoader extends ImageLoaderImpl {

    private static final Logger LOG = Logger.getLogger(HEIFImageLoader.class.getName());

    private final InputStream input;
    private float maxPixelScale = 0;
    private final DimensionProvider dimensionProvider;
    private final Lock accessLock = new Lock();
    private boolean isDisposed = false;
    /** the opened file until the image or the last frame is loaded */
    private HeifFile heifFile;
    private boolean opened;
    private boolean sequence;
    private HeifSequenceInfo sequenceInfo;
    private HeifSequenceReader frames;

    protected HEIFImageLoader(InputStream input, DimensionProvider dimensionProvider) {
        super(HEIFDescriptor.getInstance());
        if (input == null) {
            throw new IllegalArgumentException("input == null!");
        }
        this.input = input;
        this.dimensionProvider = dimensionProvider;
    }

    /**
     * Releases the native resources (called by JavaFX after the last frame).
     */
    @Override
    public synchronized void dispose() {
        if (!accessLock.isLocked() && !isDisposed) {
            isDisposed = true;
            closeFile();
        }
    }

    private synchronized void closeFile() {
        if (heifFile != null) {
            heifFile.close(); // also closes the sequence reader
            heifFile = null;
            frames = null;
        }
    }

    @Override
    protected void updateImageMetadata(ImageMetadata im) {
        super.updateImageMetadata(im);
    }

    @Override
    protected void updateImageProgress(float f) {
        super.updateImageProgress(f);
    }

    @Override
    protected void emitWarning(String string) {
        super.emitWarning(string); //To change body of generated methods, choose Tools | Templates.
    }

    /**
     * Loads the image (index 0) or, for an image sequence (animated AVIF,
     * HEIF sequence), the frame with the given index; JavaFX calls this with
     * increasing indices until null is returned and plays the frames as
     * animation.
     */
    @Override
    public ImageFrame load(int imageIndex, double width, double height, boolean preserveAspectRatio, boolean smooth, float screenPixelScale, float imagePixelScale) throws IOException {
        LOG.log(Level.FINEST, "locking native call {0}", accessLock.isLocked());
        accessLock.lock();

        ByteBuffer imageData;
        DecodedImage<byte[]> decoded;
        int rawImageWidth;
        int rawImageHeight;
        Integer delayTime = null;
        Integer loopCount = null;
        try {
            updateImageProgress(0);
            long start = System.currentTimeMillis();
            HeifFile file = heifFile();
            if (file == null) {
                return null;
            }
            if (sequence) {
                decoded = nextFrame(imageIndex);
                if (decoded == null) {
                    closeFile();
                    return null;
                }
                delayTime = decoded.durationMillis();
                loopCount = sequenceInfo.loopCount();
            } else {
                if (imageIndex != 0) {
                    closeFile();
                    return null;
                }
                // a thumbnail is used if it is at least as large as requested
                decoded = file.decodeBytes(0, (int) width, (int) height);
                closeFile();
            }
            LOG.log(Level.FINE, "Raw loading took: {0} ms (thumbnail: {1})", new Object[]{System.currentTimeMillis() - start, decoded.thumbnail()});
            imageData = ByteBuffer.wrap(decoded.pixels());
            updateImageProgress(lastPercentDone + 1);
            rawImageWidth = decoded.width();
            rawImageHeight = decoded.height();
            LOG.log(Level.FINEST, "raw image {0}x{1}", new Object[]{rawImageWidth, rawImageHeight});
            int[] widthHeight = ImageTools.computeDimensions(rawImageWidth, rawImageHeight, (int) width, (int) height, preserveAspectRatio);
            width = widthHeight[0];
            height = widthHeight[1];
            updateImageProgress(lastPercentDone + 1);
        } catch (IOException e) {
            LOG.log(Level.SEVERE, e.getMessage(), e);
            closeFile();
            throw e;
        } catch (Throwable et) {
            LOG.log(Level.SEVERE, et.getMessage(), et);
            closeFile();
            throw new IOException(et);
        } finally {
            accessLock.unlock();
        }

        ImageMetadata md = new ImageMetadata(null, true,
                null, null, null, delayTime, loopCount,
                (int) width, (int) height, null, null, null);
        updateImageMetadata(md);
        updateImageProgress(lastPercentDone + 1);

        if (rawImageWidth != width || rawImageHeight != height) {
            imageData = ImageTools.scaleImage(imageData, rawImageWidth, rawImageHeight, decoded.bytesPerPixel(), (int) width, (int) height, smooth);
        }
        updateImageProgress(lastPercentDone + 1);
        int rawImageStride = (int) width * decoded.bytesPerPixel();
        return new ImageFrame(decoded.alpha() ? ImageStorage.ImageType.RGBA : ImageStorage.ImageType.RGB, imageData, (int) width,
                (int) height, rawImageStride, imagePixelScale, md);
    }

    /**
     * Opens the file once (reads the whole stream).
     *
     * @return the file or null if it was already closed (after the last
     * frame)
     */
    private synchronized HeifFile heifFile() throws IOException {
        if (heifFile == null) {
            if (opened) {
                return null;
            }
            opened = true;
            heifFile = HeifFile.open(input.readAllBytes());
            sequence = heifFile.hasSequence();
            if (sequence) {
                sequenceInfo = heifFile.sequenceInfo();
            }
        }
        return heifFile;
    }

    /**
     * @return the frame with the given index (decoded sequentially) or null
     * after the last frame
     */
    private synchronized DecodedImage<byte[]> nextFrame(int frameIndex) throws IOException {
        if (frames == null || frameIndex < frames.getFrameIndex()) {
            if (frames != null) {
                frames.close();
            }
            frames = heifFile.openSequence();
        }
        DecodedImage<byte[]> frame;
        do {
            frame = frames.nextBytes();
        } while (frame != null && frames.getFrameIndex() <= frameIndex);
        return frame;
    }

    /*public float getPixelScale() {
        if (maxPixelScale == 0) {
            maxPixelScale = calculateMaxRenderScale();
        }
        return maxPixelScale;
    }*/

    public float calculateMaxRenderScale() {
        float maxRenderScale = 0;
        ScreenHelper.ScreenAccessor accessor = ScreenHelper.getScreenAccessor();
        for (Screen screen : Screen.getScreens()) {
            maxRenderScale = Math.max(maxRenderScale, accessor.getRenderScale(screen));
        }
        return maxRenderScale;
    }

    /**
     * Method called by the class LibheifImage to update the progress
     *
     * @param outLinesDecoded Lines decoded
     * @param outHeight overall height of the native image
     */
    public void updateImageProgress(int outLinesDecoded, int outHeight) {
        float res = 100.0F * outLinesDecoded / outHeight;
        updateImageProgress(res);
    }

    private static class Lock {

        private boolean locked;

        public Lock() {
            locked = false;
        }

        public synchronized boolean isLocked() {
            return locked;
        }

        public synchronized void lock() {
            if (locked) {
                throw new IllegalStateException("Recursive loading is not allowed.");
            }
            locked = true;
        }

        public synchronized void unlock() {
            if (!locked) {
                throw new IllegalStateException("Invalid loader state.");
            }
            locked = false;
        }
    }

}
