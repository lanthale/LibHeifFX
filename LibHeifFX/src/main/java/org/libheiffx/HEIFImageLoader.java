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
import org.libheifjava.LibheifImage;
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
    private LibheifImage libheif;

    protected HEIFImageLoader(InputStream input, DimensionProvider dimensionProvider) {
        super(HEIFDescriptor.getInstance());
        if (input == null) {
            throw new IllegalArgumentException("input == null!");
        }
        this.input = input;
        this.dimensionProvider = dimensionProvider;
        libheif = new LibheifImage();
    }

    @Override
    public synchronized void dispose() {
        if (!accessLock.isLocked() && !isDisposed) {
            isDisposed = true;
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

    @Override
    public ImageFrame load(int imageIndex, double width, double height, boolean preserveAspectRatio, boolean smooth, float screenPixelScale, float imagePixelScale) throws IOException {
        if (0 != imageIndex) {
            return null;
        }        
        LOG.log(Level.FINEST, "locking native call " + accessLock.isLocked());
        accessLock.lock();

        ByteBuffer imageData = null;
        DecodedImage<byte[]> decoded = null;
        int rawImageWidth = -1;
        int rawImageHeight = -1;
        int rawImageStride = 0;        
        try {
            updateImageProgress(0);
            long start = System.currentTimeMillis();            
            decoded = getImageData(libheif, (int) width, (int) height);
            imageData = ByteBuffer.wrap(decoded.pixels());
            LOG.log(Level.FINE, "Raw loading took: {0} ms", System.currentTimeMillis() - start);
            updateImageProgress(lastPercentDone+1);
            rawImageWidth = decoded.width();
            rawImageHeight = decoded.height();
            LOG.log(Level.FINEST, "raw image {0}x{1}", new Object[]{rawImageWidth, rawImageHeight});
            int[] widthHeight = ImageTools.computeDimensions(rawImageWidth, rawImageHeight, (int)width, (int)height, preserveAspectRatio);
            width = widthHeight[0];
            height = widthHeight[1];
            updateImageProgress(lastPercentDone+1);
        } catch (IOException e) {
            LOG.log(Level.SEVERE, e.getMessage(), e);
            throw e;
        } catch (Throwable et) {
            LOG.log(Level.SEVERE, et.getMessage(), et);
            throw new IOException(et);
        } finally {
            LOG.log(Level.FINEST, "Unlock native access...");
            accessLock.unlock();
            dispose();
            LOG.log(Level.FINEST, "Unlock native access...finished");
        }
        LOG.log(Level.FINEST, "locked 2: " + accessLock.isLocked());

        if (imageData == null) {
            LOG.log(Level.SEVERE, "Error decompressing HEIF/AVIF Image stream!");
            throw new IOException("Error decompressing HEIF/AVIF Image stream!");
        }

        ImageMetadata md = new ImageMetadata(null, true,
                null, null, null, null, null,
                (int)width, (int)height, null, null, null);                 
        updateImageMetadata(md);
        updateImageProgress(lastPercentDone+1);

        if (rawImageWidth != width || rawImageHeight != height) {            
            imageData = ImageTools.scaleImage(imageData, rawImageWidth, rawImageHeight, decoded.bytesPerPixel(), (int)width, (int)height, smooth);            
        }
        updateImageProgress(lastPercentDone+1);
        rawImageStride = (int)width * decoded.bytesPerPixel();
        LOG.log(Level.FINEST, "Creating image frame...");                
        ImageFrame createImageFrame = new ImageFrame(decoded.alpha() ? ImageStorage.ImageType.RGBA : ImageStorage.ImageType.RGB, imageData, (int)width,
                (int)height, rawImageStride, imagePixelScale, md);
        LOG.log(Level.FINEST, "Creating image frame...finished");
        /*updateImageProgress(lastPercentDone+1);
        LOG.log(Level.FINEST, "Creating image frame...");                
        ImageFrame createImageFrame = new FixedPixelDensityImageFrame(ImageStorage.ImageType.RGBA, imageData, rawImageWidth,
                rawImageHeight, libheif.getStride(), null, getPixelScale(), md);
        LOG.log(Level.FINEST, "Creating image frame...finished");
        updateImageProgress(100f);*/
        return createImageFrame;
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
     * method to handle the interaction with the native lib
     *
     * @param libheif the instance of the LibheifImage used to update the loading
 process
     * @return ByteBuffer of the read image
     * @throws IOException if the input stream cannot be read
     */
    /**
     * Decodes the image: RGB if it has no alpha channel, otherwise RGBA. If a
     * size is requested and the file contains a thumbnail at least that large,
     * the thumbnail is decoded instead of the full image.
     */
    private synchronized DecodedImage<byte[]> getImageData(LibheifImage libheif, int requestedWidth, int requestedHeight) throws IOException {
        long reading = System.currentTimeMillis();
        byte[] targetArray = input.readAllBytes();
        DecodedImage<byte[]> decoded = libheif.decodeBytes(targetArray, 0, requestedWidth, requestedHeight);
        LOG.log(Level.FINE, "Raw convert took: {0} ms (thumbnail: {1})", new Object[]{System.currentTimeMillis() - reading, decoded.thumbnail()});
        return decoded;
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
