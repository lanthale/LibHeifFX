package org.libheifjava;

/**
 * Progress and cancellation of decoding. libheif reports the progress of grid
 * images (e.g. iPhone photos consisting of 512x512 tiles) per tile; other
 * images are decoded in one step without progress.
 * <p>
 * The methods may be called from native decoding threads of libheif; they
 * must be fast and must not throw (exceptions are logged and ignored).
 *
 * @author Clemens Lanthaler
 */
public interface HeifDecodingListener {

    /**
     * @param done number of decoded tiles
     * @param total number of tiles
     */
    void progress(int done, int total);

    /**
     * Polled by libheif before each tile. Returning true stops decoding with a
     * {@link HeifException} with code {@link HeifException#CANCELED}.
     *
     * @return true to cancel decoding
     */
    default boolean isCanceled() {
        return false;
    }
}
