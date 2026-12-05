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
import java.io.ByteArrayOutputStream;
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
        Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "locking native call " + accessLock.isLocked());
        accessLock.lock();

        ByteBuffer imageData = null;
        int rawImageWidth = -1;
        int rawImageHeight = -1;
        int rawImageStride = 0;        
        try {
            updateImageProgress(0);
            long start = System.currentTimeMillis();            
            imageData = getImageData(libheif);            
            double diff = (System.currentTimeMillis() - start) / 1000;
            Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINE, null, "Raw loading took: " + diff + "s");
            updateImageProgress(lastPercentDone+1);                        
            rawImageWidth = libheif.getImageWidth();            
            Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "rawImageWidth " + rawImageWidth);
            rawImageHeight = libheif.getImageHeight();
            rawImageStride = libheif.getStride();            
            int[] widthHeight = ImageTools.computeDimensions(rawImageWidth, rawImageHeight, (int)width, (int)height, preserveAspectRatio);
            width = widthHeight[0];
            height = widthHeight[1];
            updateImageProgress(lastPercentDone+1);
        } catch (IOException e) {
            Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.SEVERE, null, e);
            throw e;
        } catch (Throwable et) {
            Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.SEVERE, null, et);
            throw new IOException(et);
        } finally {
            Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "Unlock native access...");
            accessLock.unlock();
            dispose();
            Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "Unlock native access...finished");
        }
        Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "locked 2: " + accessLock.isLocked());

        if (imageData == null) {
            Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.SEVERE, null, "Error decompressing HEIF/AVIF Image stream!");
            throw new IOException("Error decompressing HEIF/AVIF Image stream!");
        }

        ImageMetadata md = new ImageMetadata(null, true,
                null, null, null, null, null,
                (int)width, (int)height, null, null, null);                 
        updateImageMetadata(md);
        updateImageProgress(lastPercentDone+1);

        if (rawImageWidth != width || rawImageHeight != height) {            
            imageData = ImageTools.scaleImage(imageData, rawImageWidth, rawImageHeight, libheif.getNumBands(), (int)width, (int)height, smooth);            
        }
        updateImageProgress(lastPercentDone+1);
        rawImageStride = (int)width * libheif.getNumBands();
        Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "Creating image frame...");                
        ImageFrame createImageFrame = new ImageFrame(ImageStorage.ImageType.RGBA, imageData, (int)width,
                (int)height, rawImageStride, imagePixelScale, md);
        Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "Creating image frame...finished");
        /*updateImageProgress(lastPercentDone+1);
        Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "Creating image frame...");                
        ImageFrame createImageFrame = new FixedPixelDensityImageFrame(ImageStorage.ImageType.RGBA, imageData, rawImageWidth,
                rawImageHeight, libheif.getStride(), null, getPixelScale(), md);
        Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINEST, null, "Creating image frame...finished");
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
    private synchronized ByteBuffer getImageData(LibheifImage libheif) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int nRead;
        byte[] datab = new byte[1024];
        long reading = System.currentTimeMillis();
        while ((nRead = input.read(datab, 0, datab.length)) != -1) {
            buffer.write(datab, 0, nRead);
        }
        buffer.flush();
        byte[] targetArray = buffer.toByteArray();
        byte[] raw = libheif.readPixelDataFromStream(targetArray);
        double diff = (System.currentTimeMillis() - reading) / 1000;
        Logger.getLogger(HEIFImageLoader.class.getName()).log(Level.FINE, null, "Raw convert took: " + diff + "s");        
        return ByteBuffer.wrap(raw);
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
