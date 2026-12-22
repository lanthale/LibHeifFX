module org.libheiffx {
    requires java.se;
    requires java.desktop;
    requires java.logging;
    // metadata-extractor (automatic module)
    requires com.drew.metadata;
    // JavaFX is only needed for org.libheiffx (internal JavaFX image loader);
    // the ImageIO plugin (org.libheifimageio) works without JavaFX
    requires static javafx.controls;
    requires static javafx.graphics;
    requires static javafx.base;

    exports org.libheifjava;
    exports org.libheifimageio;
    exports org.libheiffx;
    exports org.libheif.nativ;
    opens org.libheif.nativ;

    provides javax.imageio.spi.ImageReaderSpi with org.libheifimageio.HEIFImageReaderSpi;
}
