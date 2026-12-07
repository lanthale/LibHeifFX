package org.libheifjava;

import java.util.List;

/**
 * Information about an image of a HEIF/AVIF file, read from the container
 * without decoding the image.
 *
 * @param width width after applying the HEIF transformations (rotation, crop)
 * @param height height after applying the HEIF transformations
 * @param bitDepth bits per luma sample of the source (8, 10, 12, ...)
 * @param hasAlpha true if the image has an alpha channel
 * @param premultipliedAlpha true if the alpha channel is premultiplied
 * @param numberOfImages number of top level images in the file
 * @param thumbnails the thumbnails of this image (empty for a thumbnail)
 * @param iccProfile the embedded ICC profile or null (e.g. Display P3 of
 * iPhone photos)
 * @param colorInfo nclx color information and HDR metadata or null
 * @param auxiliaryImages depth maps, HDR gain maps, mattes, ... of this image
 * (empty for thumbnails)
 *
 * @author Clemens Lanthaler
 */
public record HeifImageInfo(int width, int height, int bitDepth, boolean hasAlpha,
        boolean premultipliedAlpha, int numberOfImages, List<HeifImageInfo> thumbnails,
        byte[] iccProfile, HeifColorInfo colorInfo, List<HeifAuxiliaryInfo> auxiliaryImages) {

    public HeifImageInfo {
        thumbnails = thumbnails == null ? List.of() : List.copyOf(thumbnails);
        auxiliaryImages = auxiliaryImages == null ? List.of() : List.copyOf(auxiliaryImages);
    }

    /**
     * @return true if the image has a depth map
     */
    public boolean hasDepth() {
        return auxiliaryImages.stream().anyMatch(a -> a.kind() == HeifAuxiliaryInfo.Kind.DEPTH);
    }

    /**
     * @return number of thumbnails of this image
     */
    public int numberOfThumbnails() {
        return thumbnails.size();
    }

    @Override
    public String toString() {
        return "HeifImageInfo[" + width + "x" + height + ", bitDepth=" + bitDepth + ", hasAlpha=" + hasAlpha
                + ", premultipliedAlpha=" + premultipliedAlpha + ", numberOfImages=" + numberOfImages
                + ", thumbnails=" + thumbnails.stream().map(t -> t.width() + "x" + t.height()).toList()
                + ", iccProfile=" + (iccProfile == null ? "none" : iccProfile.length + " bytes")
                + ", colorInfo=" + colorInfo
                + ", auxiliaryImages=" + auxiliaryImages.stream().map(a -> a.kind() + " " + a.width() + "x" + a.height() + "/" + a.bitDepth()).toList() + "]";
    }
}
