# LibHeifFX
Integration of Libheif (https://github.com/strukturag/libheif) library for JavaFX and Java ImageIO for all major operating systems (Linux, Windows, OSX). 
All flavors of HEIF formats (HEIC, HEIF, HIF, AVIF) can be loaded

- with the JavaFX `Image` class and manipulated by PixelWriter/PixelReader,
- since v1.4.0 also with `ImageIO.read(...)` as `BufferedImage` (Swing/AWT, server side, no JavaFX needed), and
- since v1.4.0 also directly with the Java API `HeifFile`, which gives access to **all images of a file** (e.g. burst shots, image collections) and their **thumbnails**.

Features (since v1.4.0):
- Multiple images per file: list all images, select and decode any of them (JavaFX: primary image only)
- Thumbnails (sub images) embedded in the file: list and decode them, automatically used for fast previews
- Embedded ICC color profiles (e.g. Display P3 of iPhone photos) are converted to sRGB
- Alpha channel (incl. premultiplied alpha), images without alpha are delivered as RGB
- Image information (size, bit depth, alpha, thumbnails, ICC profile) without decoding the image
- Exif and XMP metadata of every image
- Progress and cancellation of decoding (per tile of grid images like iPhone photos)
- Security limit for the maximum image size, configurable number of decoding threads

Limitation is that the images are always delivered with 8-bit color depth; 10/12/16-bit images are converted to 8-bit automatically.
Auxiliary images (depth maps, HDR gain maps, portrait mattes) and image sequences/animations are not supported yet.

[![Donate](https://img.shields.io/badge/Donate-PayPal-green.svg)](https://www.paypal.com/donate/?hosted_button_id=CXWX6CAQ5MMV4)

**JDK 25 is required for v1.4.0** (JavaFX 25 or later only if you use the JavaFX loader) because of the foreign linker API usage and important changes (Windows) for threading happenend in Panama in JDK21

**JDK 25 and JavaFX 25 is required for v1.3.1** because of the foreign linker API usage and important changes (Windows) for threading happenend in Panama in JDK21

**JDK 18 is required for v1.1.9** because of the foreign linker API usage and the big changes for threading happenend in Panama in JDK18

## Status
Now the lib is in release status. That means it is tested on OSX, Windows, Ubuntu 20.4 under different threading scenarious.

Supported OS:
- Linux (min. glibc 2.27 which means Ubuntu 18 or later)
- OSX up to 12.5 including Apple M1
- Windows 10/11

Integrated libheif version:
- v1.4.0: Libheif 1.23.7 (https://github.com/strukturag/libheif/releases/tag/v1.23.7) for OSX arm64, Linux x86_64 and Windows x86_64
  (decoders: libde265 for HEIC, dav1d/aom for AVIF, JPEG and JPEG-2000); Linux x86_64 requires glibc 2.38 or later (e.g. Ubuntu 24.04, Debian 13)
- up to v1.3.1: Libheif 1.12.0 (https://github.com/strukturag/libheif/releases/tag/v1.12.0)

## Package structure (since v1.4.0)
All packages are part of the module **org.libheiffx**:

| Package | Content |
|---|---|
| `org.libheifjava` | Common part: `LibheifImage` (loading of the native libs, decoding, settings), `HeifFile` (all images and thumbnails of a file), `HeifImageInfo`, `DecodedImage`, `HeifException`, `HeifDecodingListener`, `NativeUtils`, `HeifFormat` (extensions, MIME types, format detection) |
| `org.libheifimageio` | ImageIO plugin: `HEIFImageReaderSpi`, `HEIFImageReader` |
| `org.libheiffx` | JavaFX image loader: `HEIFImageLoaderFactory`, `HEIFImageLoader`, `HEIFDescriptor` |
| `org.libheif.nativ` | Raw libheif interface generated with jextract |

**Migration from v1.3.1:** `LibheifImage` moved from `org.libheiffx` to `org.libheifjava`; `HEIFImageLoaderFactory` stays in `org.libheiffx`.
The JavaFX dependencies are now optional, so a JavaFX application has to declare JavaFX itself (which it normally does anyway).

## Usage
Point to the maven coordinates:

**JDK18**
```
<dependency>  
    <groupId>org.libheiffx</groupId>    
    <artifactId>LibHeifFX</artifactId>  
    <version>1.1.9</version>  
</dependency>  
```
**JDK25**
```
<dependency>  
    <groupId>org.libheiffx</groupId>    
    <artifactId>LibHeifFX</artifactId>  
    <version>1.4.0</version>  
</dependency>  
```

### JavaFX

- In the Class where the start method is add as one of the first lines the following code to install the file handler:

     `HEIFImageLoaderFactory.install();`  

- and add the following lines to your java config for JDK18:
```
--add-modules jdk.incubator.foreign --enable-native-access=org.libheiffx  
--add-exports=javafx.graphics/com.sun.javafx.iio=org.libheiffx 
--add-exports=javafx.graphics/com.sun.javafx.iio.common=org.libheiffx
```

- add the following lines to your java config for JDK25:
```
--enable-preview
--enable-native-access=org.libheiffx
--add-exports=javafx.graphics/com.sun.javafx.iio=org.libheiffx 
--add-exports=javafx.graphics/com.sun.javafx.iio.common=org.libheiffx
```

- **Module name: org.libheiffx**

You can have a look into the class TestAPP.java to see how to use it, but generally just create an Image with the URL/stream and add it to the image view:

```
  Image img=new Image(initialFile.toURI().toURL().toString(), false);  
  ImageView view = new ImageView();  
  view.setFitHeight(200);  
  view.setFitWidth(200);  
  view.setPreserveRatio(true);  
  stack.getChildren().add(view);  
  view.setImage(img);
```  

- JavaFX loads the primary image of a file (other images and thumbnails: see [Multiple images and thumbnails](#multiple-images-and-thumbnails-since-v140)).
- Since v1.4.0: if the `Image` is created with a requested size (e.g. `new Image(url, 200, 0, true, true)`) and the file contains a thumbnail
  at least that large, the thumbnail is decoded instead of the full image (e.g. ~30 ms instead of ~300 ms for a 12 MP iPhone photo).
- Since v1.4.0: images without alpha channel are delivered as RGB (25% less memory), images with alpha channel as RGBA.

### ImageIO (since v1.4.0)
The ImageIO plugin is registered automatically (module `provides` and `META-INF/services`), no install call is needed:

```
BufferedImage img = ImageIO.read(new File("image.heic"));   // also .heif, .heix, .hif, .avif
```

- Works on the module path and on the class path; JavaFX is not needed.
- Add the following line to your java config:
```
--enable-native-access=org.libheiffx        (module path)
--enable-native-access=ALL-UNNAMED          (class path)
```
- The native libs are extracted and loaded when the first image is decoded (see [Native libs directory](#native-libs-directory)).
  The directory can be set with `-Dlibheif.nativeDir=/path/to/dir` or `HEIFImageReaderSpi.setNativeLibraryDirectory("/path/to/dir")` before the first image is read.
- The JavaFX loader and the ImageIO plugin can be used at the same time, the native libs are loaded only once.

#### Registered formats

| | |
|---|---|
| Format names | `heif`, `HEIF`, `heic`, `HEIC`, `avif`, `AVIF` (e.g. `ImageIO.getImageReadersByFormatName("heic")`) |
| File suffixes | `heic`, `heif`, `heix`, `hif`, `avif` |
| MIME types | `image/heic`, `image/heif`, `image/avif`, `image/heic-sequence`, `image/heif-sequence` |
| Detection | `canDecodeInput` checks the ISO-BMFF `ftyp` box (HEIC, HEIF, Canon/Nikon/Sony `.hif`, AVIF brands), so `ImageIO.read(...)` also works for files without or with a wrong suffix |

#### Reader features

| Feature | Support |
|---|---|
| Image types | `TYPE_INT_ARGB` for images with alpha channel, `TYPE_INT_RGB` otherwise |
| Multiple images | `getNumImages(true)` and `read(imageIndex)`; index 0 is the primary image, 1.. the other images in file order |
| Width/height | `getWidth(i)`/`getHeight(i)` read the container only, the image is not decoded |
| Thumbnails | `readerSupportsThumbnails()` is true, `getNumThumbnails(i)`, `getThumbnailWidth/Height(i, t)`, `readThumbnail(i, t)` |
| `ImageReadParam` | source region and source subsampling |
| Progress / abort | `IIOReadProgressListener` gets the progress; `abort()` also stops a running decoding (per tile of grid images), `read(...)` then returns `null` |
| Colors | embedded ICC profiles (e.g. Display P3) are converted to sRGB (see [Settings](#settings-since-v140)) |
| Metadata | `getImageMetadata`/`getStreamMetadata` return `null`; use `HeifFile.readExif(i)`/`readXmp(i)` or `LibheifImage.getMetaData()` |
| Errors | `IIOException` with the `HeifException` of libheif as cause |

The file is parsed only once per `setInput(...)`; all calls for images and thumbnails of the same input reuse it. Call `reader.dispose()` to release the native memory early.

#### Examples

Read all images and thumbnails of a file:
```
try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
    ImageReader reader = ImageIO.getImageReaders(in).next();
    try {
        reader.setInput(in);
        int count = reader.getNumImages(true);
        for (int i = 0; i < count; i++) {
            BufferedImage image = reader.read(i);
            for (int t = 0; t < reader.getNumThumbnails(i); t++) {
                BufferedImage thumbnail = reader.readThumbnail(i, t);
            }
        }
    } finally {
        reader.dispose();
    }
}
```

Fast preview with the embedded thumbnail or with subsampling:
```
try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
    ImageReader reader = ImageIO.getImageReaders(in).next();
    reader.setInput(in);
    BufferedImage preview;
    if (reader.getNumThumbnails(0) > 0) {
        preview = reader.readThumbnail(0, 0);           // e.g. 320x240 of an iPhone photo
    } else {
        ImageReadParam param = reader.getDefaultReadParam();
        param.setSourceSubsampling(4, 4, 0, 0);
        preview = reader.read(0, param);
    }
    reader.dispose();
}
```

### Multiple images and thumbnails (since v1.4.0)
A HEIF file can contain several images (e.g. burst shots or image collections) and every image can contain thumbnails (sub images).
`HeifFile` opens a file once and gives access to all of them:

- **Image index:** 0 is always the primary image, 1.. are the other top level images in file order.
  Thumbnails, alpha and depth images are not counted; an invalid index throws an `IndexOutOfBoundsException`.
- **Thumbnail index:** 0.. in the order of `HeifImageInfo.thumbnails()` of an image.

```
LibheifImage.loadLibs(null);                                   // once, null = default directory

try (HeifFile heif = HeifFile.open(Path.of("burst.heic"))) {   // or HeifFile.open(byte[])
    // all images without decoding them
    List<HeifImageInfo> images = heif.images();
    for (int i = 0; i < images.size(); i++) {
        HeifImageInfo info = images.get(i);
        System.out.println(i + ": " + info.width() + "x" + info.height()
                + " alpha=" + info.hasAlpha() + " bitDepth=" + info.bitDepth()
                + " thumbnails=" + info.thumbnails().size());
    }

    // decode a selected image
    DecodedImage<int[]> image = heif.decodeArgb(2);           // 0xAARRGGBB per pixel
    BufferedImage bi = new BufferedImage(image.width(), image.height(), BufferedImage.TYPE_INT_ARGB);
    bi.setRGB(0, 0, image.width(), image.height(), image.pixels(), 0, image.width());

    DecodedImage<byte[]> rgba = heif.decodeRgba(2);           // R, G, B, A bytes (e.g. JavaFX PixelWriter)
    DecodedImage<byte[]> bytes = heif.decodeBytes(2, 0, 0);   // R, G, B (no alpha) or R, G, B, A, see bytes.alpha()

    // thumbnails (sub images) of an image
    DecodedImage<int[]> thumb = heif.decodeThumbnailArgb(2, 0);
    DecodedImage<byte[]> preview = heif.decodeBytes(2, 300, 0);  // smallest thumbnail >= 300 px wide, else the full image
    boolean isThumbnail = preview.thumbnail();

    // metadata of an image
    byte[] exif = heif.readExif(2);    // TIFF structure ("MM\0*" / "II*\0") or null
    byte[] xmp  = heif.readXmp(2);     // RDF/XML (UTF-8) or null
}
```

| `HeifFile` method | Description |
|---|---|
| `open(Path)`, `open(byte[])` | Opens and parses the file once; must be closed (`try`-with-resources) |
| `getNumberOfImages()` | Number of images |
| `images()`, `info(imageIndex)` | `HeifImageInfo` of all images / one image: width, height (after rotation/crop), bit depth, alpha, premultiplied alpha, thumbnails, ICC profile |
| `decodeArgb(imageIndex)` | Image as `int[]` 0xAARRGGBB |
| `decodeRgba(imageIndex)` | Image as `byte[]` R, G, B, A |
| `decodeBytes(imageIndex, minWidth, minHeight)` | Image as `byte[]` RGB or RGBA; with a minimum size the smallest suitable thumbnail is used |
| `decodeThumbnailArgb(imageIndex, thumbnailIndex)` | Thumbnail as `int[]` 0xAARRGGBB |
| `readExif(imageIndex)`, `readXmp(imageIndex)` | Raw Exif (TIFF) / XMP data |
| `setDecodingListener(listener)` | Progress and cancellation, see below |

`DecodedImage` contains the pixels (rows without padding), `width()`, `height()`, `alpha()`, `bytesPerPixel()`, `thumbnail()` and the `info()` of the image.
The methods of `HeifFile` are synchronized, an instance can be shared between threads (one image is decoded at a time).

The same is possible without `HeifFile` with `LibheifImage`, which parses the data again on every call:
```
LibheifImage heif = new LibheifImage();
int count = heif.readInfo(bytes).numberOfImages();
HeifImageInfo info = heif.readInfo(bytes, 1);                  // image 1 without decoding
DecodedImage<int[]> img = heif.decodeArgb(bytes, 1, -1);      // image 1 (-1 = no thumbnail)
DecodedImage<int[]> th  = heif.decodeArgb(bytes, 1, 0);       // thumbnail 0 of image 1
DecodedImage<byte[]> b  = heif.decodeBytes(bytes, 1, 0, 0);   // image 1 as RGB/RGBA bytes
```

#### Progress and cancellation
libheif reports the progress of grid images (e.g. iPhone photos consisting of 512x512 tiles) per tile and polls for cancellation before each tile.
The listener may be called from native decoding threads, it must be fast and should not throw:
```
heif.setDecodingListener(new HeifDecodingListener() {
    public void progress(int done, int total) { ... }
    public boolean isCanceled() { return cancelRequested; }   // true -> HeifException with code CANCELED
});
```

#### Error handling
Errors of libheif are thrown as `HeifException` (an `IOException`) with the libheif error code and sub code:
```
try (HeifFile heif = HeifFile.open(path)) {
    ...
} catch (HeifException e) {
    if (e.isUnsupported()) { ... }              // e.g. codec not available
    else if (e.isInvalidInput()) { ... }        // broken/truncated file, no HEIF file
    else if (e.isSecurityLimitExceeded()) { ... } // image larger than LibheifImage.setMaxImagePixels(...)
}
```

#### Settings (since v1.4.0)
Static settings of `LibheifImage`, valid for all following decodings (JavaFX, ImageIO, `HeifFile`):

| Setting | Default | Description |
|---|---|---|
| `setConvertToSrgb(boolean)` | `true` | Converts images with an embedded ICC profile (e.g. Display P3) to sRGB. Only ICC profiles are converted, not nclx color information (common for AVIF) |
| `setMaxDecodingThreads(int)` | number of CPUs | Threads to decode the tiles of a grid image in parallel |
| `setMaxImagePixels(long)` | ~536 MPixel (largest image that fits into a Java array) | Security limit against "decompression bombs"; larger images are rejected before the pixels are allocated |

### Native libs directory
The native libs are part of the jar and are extracted into a directory before they are loaded:

- **Default** (no directory given, e.g. `HEIFImageLoaderFactory.install()` or no `libheif.nativeDir`): the fixed directory
  `${java.io.tmpdir}/libheiffx-<libheif version>` (e.g. `/var/folders/.../T/libheiffx-1.23.7` on OSX, `%TEMP%\libheiffx-1.23.7` on Windows).
- **Own directory:** `HEIFImageLoaderFactory.install("/path/to/dir")` (JavaFX) or `-Dlibheif.nativeDir` / `HEIFImageReaderSpi.setNativeLibraryDirectory(...)` (ImageIO).

The directory is reused by every start: a lib is only written if it is missing or its content differs from the one in the jar,
so the first start takes a few seconds and every further start is fast. The libs are kept after exit, nothing accumulates in the temp directory
(older versions created a new `nativeutils...` directory on every start; empty ones are removed automatically).
A new libheif version uses a new directory; directories of old versions can be deleted manually.

### Without file handler
You can also use the lib without adding the file handler. What I mean is that you can also forget the "...install" line and just load a file URL with the lib (see the `TestApp.java` to see how it works).

## Steps to create your own build:
- OpenJDK/Adoptium 25
- JavaFX 25
- SET JAVA_HOME variable
- Execute `mvn clean compile package -f LibHeifFX/pom.xml`
- To run the example execute `mvn javafx:run@cli-default`
- IDE Integration: execute as a maven goal `javafx:run@ide-debug` or `javafx:run@ide-profile`

# Notes:
- The lib is using heavily the foreign memory API from Java 21 including functions from the project Panama and therefore the tool `JExtract` (Must be build separately)
- Inside of these package org.libheif.nativ above I exposed also the raw interface to libheif
- The main class to interact with the native lib is the class `LibheifImage.java` in package `org.libheifjava` (up to v1.3.1 in package `org.libheiffx`);
  since v1.4.0 `HeifFile.java` gives access to all images and thumbnails of a file
- Beside that an ImageIO plugin is provided in parallel (package `org.libheifimageio`, see [ImageIO](#imageio-since-v140))

[![JFXCentral](https://img.shields.io/badge/Find_me_on-JFXCentral-blue?logo=googlechrome&logoColor=white)](https://www.jfx-central.com/libraries/libheiffx)
     

