# LibHeifFX
Integration of Libheif (https://github.com/strukturag/libheif) library for JavaFX and Java ImageIO for all major operating systems (Linux, Windows, OSX). 
All flavors of HEIF formats (HEIC, HEIF, HIF, AVIF) can be loaded

- with the JavaFX `Image` class and manipulated by PixelWriter/PixelReader,
- since v1.4.0 also with `ImageIO.read(...)` as `BufferedImage` (Swing/AWT, server side, no JavaFX needed), and
- since v1.4.0 also directly with the Java API `HeifFile`, which gives access to **all images of a file** (e.g. burst shots, image collections) and their **thumbnails**,
  since v1.5.0 also to 16-bit pixels, HDR information, auxiliary images (depth maps, gain maps) and image sequences.

Features (since v1.4.0):
- Multiple images per file: list all images, select and decode any of them (JavaFX: primary image only)
- Thumbnails (sub images) embedded in the file: list and decode them, automatically used for fast previews
- Embedded ICC color profiles (e.g. Display P3 of iPhone photos) are converted to sRGB
- Alpha channel (incl. premultiplied alpha), images without alpha are delivered as RGB
- Image information (size, bit depth, alpha, thumbnails, ICC profile) without decoding the image
- Exif and XMP metadata of every image
- Progress and cancellation of decoding (per tile of grid images like iPhone photos)
- Security limit for the maximum image size, configurable number of decoding threads

New in v1.5.0:
- 10/12/16-bit images with 16 bit per channel, HDR information (PQ/HLG, content light level, mastering display)
- Auxiliary images: depth maps, HDR gain maps, portrait mattes
- Image sequences: animated AVIF, HEIF image sequences and video tracks (JavaFX plays them as animation)
- One jar per platform (like JavaFX): Maven picks the jar of your platform automatically, see [Platform jars](#platform-jars-since-v150)

JavaFX always gets 8 bit per channel; 16 bit are available with `HeifFile` and the ImageIO plugin.
HDR images (PQ/HLG) are delivered without tone mapping, HDR gain maps are delivered but not applied.

[![Donate](https://img.shields.io/badge/Donate-PayPal-green.svg)](https://www.paypal.com/donate/?hosted_button_id=CXWX6CAQ5MMV4)

**JDK 25 or later is required since v1.4.0** (JavaFX 25 or later only if you use the JavaFX loader). The lib uses the Foreign Function & Memory API (FFM),
which is final since JDK 22 (JEP 454): no `--enable-preview` is needed.

**JDK 25 and JavaFX 25 is required for v1.3.1** because of the foreign linker API usage and important changes (Windows) for threading happenend in Panama in JDK21

**JDK 18 is required for v1.1.9** because of the foreign linker API usage and the big changes for threading happenend in Panama in JDK18

## Status
Now the lib is in release status. That means it is tested on OSX, Windows, Ubuntu 20.4 under different threading scenarious.

Supported OS:
- Linux (min. glibc 2.27 which means Ubuntu 18 or later)
- OSX up to 12.5 including Apple M1
- Windows 10/11

Integrated libheif version:
- v1.4.0 and v1.5.0: Libheif 1.23.7 (https://github.com/strukturag/libheif/releases/tag/v1.23.7) for OSX arm64, Linux x86_64 and Windows x86_64
  (decoders: libde265 for HEIC, dav1d/aom for AVIF, JPEG and JPEG-2000); Linux x86_64 requires glibc 2.38 or later (e.g. Ubuntu 24.04, Debian 13)
- up to v1.3.1: Libheif 1.12.0 (https://github.com/strukturag/libheif/releases/tag/v1.12.0)

## Package structure (since v1.4.0)
All packages are part of the module **org.libheiffx**:

| Package | Content |
|---|---|
| `org.libheifjava` | Common part: `LibheifImage` (loading of the native libs, decoding, settings), `HeifFile` (all images, thumbnails, auxiliary images and sequences of a file), `HeifSequenceReader`, `HeifImageInfo`, `HeifColorInfo`, `HeifAuxiliaryInfo`, `HeifDepthInfo`, `HeifSequenceInfo`, `DecodedImage`, `HeifException`, `HeifDecodingListener`, `NativeUtils`, `HeifFormat` (extensions, MIME types, format detection) |
| `org.libheifimageio` | ImageIO plugin: `HEIFImageReaderSpi`, `HEIFImageReader`; Swing test application `ImageIOTestApp` |
| `org.libheiffx` | JavaFX image loader: `HEIFImageLoaderFactory`, `HEIFImageLoader`, `HEIFDescriptor`; JavaFX test application `TestApp` |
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
    <version>1.5.0</version>  
</dependency>  
```
Since v1.5.0 this adds the jar of the platform Maven runs on (see [Platform jars](#platform-jars-since-v150)); up to v1.4.x the jar contains the libs of all platforms.

#### Platform jars (since v1.5.0)
Like JavaFX, LibHeifFX is split into one jar per platform. Without classifier Maven automatically adds the jar
of the platform Maven runs on (an OS profile in the LibHeifFX pom selects it), so the dependency above is enough:

| Classifier | Platform | Jar size |
|---|---|---|
| `osx-arm64` | macOS Apple Silicon | ~10 MB |
| `osx-x86_64` | macOS Intel | ~11 MB |
| `linux-x86_64` | Linux x86_64 | ~6 MB |
| `win-x86_64` | Windows x86_64 | ~21 MB |
| `all` | all platforms (as up to v1.4.x) | ~44 MB |
| *(none)* | empty jar, pulls in the jar of the build platform | 4 KB |

Every jar with a classifier contains all classes and is the complete module `org.libheiffx`, so exactly one of them may be used.

**Another platform or all platforms** (e.g. building a Windows installer on a Mac, or one distribution for all platforms):
declare the classifier and exclude LibHeifFX itself, otherwise the jar of the build platform is added as well:
```
<dependency>  
    <groupId>org.libheiffx</groupId>    
    <artifactId>LibHeifFX</artifactId>  
    <version>1.5.0</version>  
    <classifier>win-x86_64</classifier>          <!-- or all -->
    <exclusions>
        <exclusion>
            <groupId>org.libheiffx</groupId>
            <artifactId>LibHeifFX</artifactId>
        </exclusion>
    </exclusions>
</dependency>  
```
With a platform jar on another platform, `LibheifImage.loadLibs` throws an `IOException` that names the required classifier.
Gradle and other build tools do not evaluate Maven profiles: there the classifier has to be declared explicitly.

### JavaFX

- In the Class where the start method is add as one of the first lines the following code to install the file handler:

     `HEIFImageLoaderFactory.install();`  

- and add the following lines to your java config for JDK18:
```
--add-modules jdk.incubator.foreign --enable-native-access=org.libheiffx  
--add-exports=javafx.graphics/com.sun.javafx.iio=org.libheiffx 
--add-exports=javafx.graphics/com.sun.javafx.iio.common=org.libheiffx
```

- add the following lines to your java config for JDK 25 or later (no `--enable-preview`, the FFM API is final since JDK 22):
```
--enable-native-access=org.libheiffx,javafx.graphics
--add-exports=javafx.graphics/com.sun.javafx.iio=org.libheiffx 
--add-exports=javafx.graphics/com.sun.javafx.iio.common=org.libheiffx
```
  On the class path use `--enable-native-access=ALL-UNNAMED` and `...=ALL-UNNAMED` for the exports instead.
  Without `--enable-native-access` the JVM currently only prints a warning (JEP 472); future JDKs will block the native calls.

- **Module name: org.libheiffx**

You can have a look into the class `TestApp.java` (package `org.libheiffx`) to see how to use it, but generally just create an Image with the URL/stream and add it to the image view:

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
- Since v1.5.0: image sequences (animated AVIF, HEIF sequences) are loaded with all frames, their durations and loop count, so the `Image` is animated like an animated GIF
  (at most `LibheifImage.setMaxSequenceFrames(...)` frames, see [Sequences and animations](#sequences-and-animations-since-v150)).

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
| Image types | `TYPE_INT_ARGB` for images with alpha channel, `TYPE_INT_RGB` otherwise (default); since v1.5.0 for images with more than 8 bit and for sequences additionally an sRGB type with 16 bit unsigned samples (`DataBuffer.TYPE_USHORT`), see [16-bit and HDR](#16-bit-and-hdr-since-v150) |
| Multiple images | `getNumImages(true)` and `read(imageIndex)`; index 0 is the primary image, 1.. the other images in file order |
| Sequences (since v1.5.0) | the image indices are the frames; `getNumImages(false)` returns -1, `getNumImages(true)` decodes all frames once; `HEIFImageReader.getFrameDurationMillis(i)`, `getLoopCount()`, `isSequence()` |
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

The Swing application `org.libheifimageio.ImageIOTestApp` shows all reader features (preview with subsampling, thumbnails,
all images of a file, 16 bit, sequences as animation) for the files of a directory, see [Test applications](#test-applications).

### Multiple images and thumbnails (since v1.4.0)
A HEIF file can contain several images (e.g. burst shots or image collections) and every image can contain thumbnails (sub images).
`HeifFile` opens a file once and gives access to all of them:

- **Image index:** 0 is always the primary image, 1.. are the other top level images in file order.
  Thumbnails, alpha, depth and other auxiliary images are not counted; an invalid index throws an `IndexOutOfBoundsException`.
  The frames of an image sequence are read with `openSequence()` (see [Sequences and animations](#sequences-and-animations-since-v150)).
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
| `images()`, `info(imageIndex)` | `HeifImageInfo` of all images / one image: width, height (after rotation/crop), bit depth, alpha, premultiplied alpha, thumbnails, ICC profile, color/HDR information (`colorInfo()`), auxiliary images (`auxiliaryImages()`) |
| `decodeArgb(imageIndex)` | Image as `int[]` 0xAARRGGBB |
| `decode16(imageIndex)` | Image as `short[]` R, G, B[, A] with 16 bit per channel |
| `decodeRgba(imageIndex)` | Image as `byte[]` R, G, B, A |
| `decodeBytes(imageIndex, minWidth, minHeight)` | Image as `byte[]` RGB or RGBA; with a minimum size the smallest suitable thumbnail is used |
| `decodeThumbnailArgb(imageIndex, thumbnailIndex)` | Thumbnail as `int[]` 0xAARRGGBB |
| `decodeAuxiliary(imageIndex, auxIndex)`, `decodeAuxiliary16(...)`, `decodeDepth(imageIndex)` | Depth map, HDR gain map, matte, ... as 8 or 16 bit gray (or RGB) samples |
| `hasSequence()`, `sequenceInfo()`, `openSequence()` | Image sequence (animation/video track) |
| `readExif(imageIndex)`, `readXmp(imageIndex)` | Raw Exif (TIFF) / XMP data |
| `setDecodingListener(listener)` | Progress and cancellation, see below |

`DecodedImage` contains the pixels (rows without padding), `width()`, `height()`, `channels()` (1 = gray, 3 = RGB, 4 = RGBA), `bitsPerChannel()` (8 or 16), `alpha()`, `bytesPerPixel()`, `thumbnail()`,
`durationMillis()` (frames of a sequence, otherwise 0) and the `info()` of the image.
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

### 16-bit and HDR (since v1.5.0)
10/12-bit images (HDR photos, AVIF, many HEIF files of cameras) and 16-bit images can be decoded without losing precision.
The samples are scaled to the full range 0..65535 (10 bit: `v * 65535 / 1023`), 8-bit images are expanded with `v * 257`:
```
try (HeifFile heif = HeifFile.open(path)) {
    HeifImageInfo info = heif.info(0);
    DecodedImage<short[]> img = heif.decode16(0);      // R, G, B[, A] per pixel, img.channels() = 3 or 4
    int red = img.pixels()[0] & 0xFFFF;                // unsigned

    HeifColorInfo color = info.colorInfo();            // null if the file has no nclx/HDR information
    if (color != null && color.isHdr()) {              // transfer characteristics PQ (16) or HLG (18)
        Integer maxCll = color.maxContentLightLevel(); // cd/m², null if not set
        HeifColorInfo.MasteringDisplay md = color.masteringDisplay();
    }
}
```
- ICC profiles are converted to sRGB with 16 bit precision as well (see [Settings](#settings-since-v140)).
- PQ/HLG images are **not tone mapped**: the samples are delivered as encoded (e.g. BT.2100 PQ), the application has to map them for display.

ImageIO delivers 16 bit if the 16-bit type is set as destination type:
```
ImageReader reader = ...;                                         // input set
List<ImageTypeSpecifier> types = new ArrayList<>();
reader.getImageTypes(0).forEachRemaining(types::add);             // [TYPE_INT_(A)RGB, 16 bit] if the image has > 8 bit
ImageReadParam param = reader.getDefaultReadParam();
param.setDestinationType(types.get(types.size() - 1));
BufferedImage img16 = reader.read(0, param);                      // raster with DataBuffer.TYPE_USHORT
```

### Auxiliary images and depth maps (since v1.5.0)
Images can contain auxiliary images, e.g. iPhone portrait photos a depth/disparity map, a portrait effects matte and an HDR gain map.
They are listed in `HeifImageInfo.auxiliaryImages()` (depth maps first) and are decoded without color management; the size usually differs from the main image:
```
try (HeifFile heif = HeifFile.open(path)) {
    List<HeifAuxiliaryInfo> aux = heif.info(0).auxiliaryImages();
    for (int a = 0; a < aux.size(); a++) {
        HeifAuxiliaryInfo ai = aux.get(a);  // kind(): DEPTH, HDR_GAIN_MAP, MATTE, OTHER; type(): URN, e.g. urn:com:apple:photo:2020:aux:hdrgainmap
        DecodedImage<byte[]> gray = heif.decodeAuxiliary(0, a);    // channels() = 1 for gray images
    }
    DecodedImage<short[]> depth = heif.decodeDepth(0);              // first depth map with 16 bit or null
    HeifDepthInfo di = heif.info(0).auxiliaryImages().get(0).depth(); // type, zNear, zFar, dMin, dMax (null if not set)
}
```
Auxiliary images are available with `HeifFile` only (not with JavaFX/ImageIO). Alpha channels are part of the decoded image and are not listed.

### Sequences and animations (since v1.5.0)
Animated AVIF files, HEIF image sequences (`.heics`, `.avifs`) and HEIF files with a video track contain a sequence of frames.
The number of frames is not stored in the file, the frames are read one after the other until `null` is returned:
```
try (HeifFile heif = HeifFile.open(path)) {
    if (heif.hasSequence()) {
        HeifSequenceInfo seq = heif.sequenceInfo();     // width, height, hasAlpha, durationMillis, loopCount (0 = endless)
        try (HeifSequenceReader frames = heif.openSequence()) {
            DecodedImage<int[]> frame;                   // also nextBytes(), next16()
            while ((frame = frames.nextArgb()) != null) {
                show(frame.pixels(), frame.durationMillis());
            }
        }
    }
}
```
- Every `openSequence()` starts at the first frame; several readers can be open at the same time and are closed with the `HeifFile`.
- The frames are returned once; repeating them `loopCount` times (or endlessly) is up to the application.
- At most `LibheifImage.setMaxSequenceFrames(...)` frames (default 1000) are returned, as protection against very long videos.
- JavaFX plays the sequence as animation; ImageIO returns the frames as images (see [Reader features](#reader-features)).
- A file can contain still images and a sequence (e.g. animated AVIF with a still primary image): `images()` lists the still images, `openSequence()` the frames.
  JavaFX and ImageIO use the sequence if there is one.
- Requires libheif 1.20 or later (included); with an older libheif `hasSequence()` returns false.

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
| `setMaxSequenceFrames(int)` (since v1.5.0) | 1000 | Maximum number of frames returned for an image sequence (JavaFX, ImageIO, `HeifSequenceReader`) |

### Native libs directory
The native libs are part of the jar (since v1.5.0 of the platform jar, see [Platform jars](#platform-jars-since-v150)) and are extracted into a directory before they are loaded:

- **Default** (no directory given, e.g. `HEIFImageLoaderFactory.install()` or no `libheif.nativeDir`): the fixed directory
  `${java.io.tmpdir}/libheiffx-<libheif version>` (e.g. `/var/folders/.../T/libheiffx-1.23.7` on OSX, `%TEMP%\libheiffx-1.23.7` on Windows).
- **Own directory:** `HEIFImageLoaderFactory.install("/path/to/dir")` (JavaFX) or `-Dlibheif.nativeDir` / `HEIFImageReaderSpi.setNativeLibraryDirectory(...)` (ImageIO).

The directory is reused by every start: a lib is only written if it is missing or its content differs from the one in the jar,
so the first start takes a few seconds and every further start is fast. The libs are kept after exit, nothing accumulates in the temp directory
(older versions created a new `nativeutils...` directory on every start; empty ones are removed automatically).
A new libheif version uses a new directory; directories of old versions can be deleted manually.

### Without file handler
You can also use the lib without adding the file handler. What I mean is that you can also forget the "...install" line and just load a file URL with the lib (see the `TestApp.java` to see how it works).

## Test applications
Both applications show all HEIF/HEIC/AVIF files of `src/main/ressources` (working directory = `LibHeifFX`) or the files/directories given as arguments:

| Application | Shows |
|---|---|
| `org.libheiffx.TestApp` (JavaFX) | images loaded by the JavaFX loader (sequences animated), image information (bit depth, HDR, auxiliary images, sequence), auxiliary images, metadata |
| `org.libheifimageio.ImageIOTestApp` (Swing, no JavaFX) | ImageIO reader: preview with subsampling and progress, thumbnails, all images of a file, 16-bit read, sequences as animation; the results are also printed to the console |

```
mvn javafx:run                                     # TestApp
java --enable-native-access=org.libheiffx --module-path target/classes -m org.libheiffx/org.libheifimageio.ImageIOTestApp
```
In NetBeans: "Run File" on the class.

## Steps to create your own build:
- OpenJDK/Adoptium 25 or later (no `--enable-preview` needed)
- JavaFX is resolved by Maven (no separate installation needed)
- SET JAVA_HOME variable
- Execute `mvn clean compile package -f LibHeifFX/pom.xml`; this builds the empty main jar, the platform jars and the jar with the classifier `all`
- `LibHeifFX/.mvn/maven.config` sets `-Dlibheiffx.build=true`: it switches off the profile that makes projects using LibHeifFX depend on the platform jar,
  otherwise the build would depend on itself. If your IDE ignores `.mvn/maven.config`, add `-Dlibheiffx.build=true` to the Maven options.
- To run the JavaFX example execute `mvn javafx:run` (in `LibHeifFX`)
- IDE Integration: execute as a maven goal `javafx:run@ide-debug` or `javafx:run@ide-profile`

# Notes:
- The lib uses heavily the Foreign Function & Memory API (FFM, final since Java 22, JEP 454, developed in project Panama);
  the bindings in `org.libheif.nativ` are generated with the tool `jextract` (must be built/downloaded separately)
- Inside of these package org.libheif.nativ above I exposed also the raw interface to libheif
- The main class to interact with the native lib is the class `LibheifImage.java` in package `org.libheifjava` (up to v1.3.1 in package `org.libheiffx`);
  since v1.4.0 `HeifFile.java` gives access to all images and thumbnails of a file, since v1.5.0 also to auxiliary images and sequences
- Beside that an ImageIO plugin is provided in parallel (package `org.libheifimageio`, see [ImageIO](#imageio-since-v140))

[![JFXCentral](https://img.shields.io/badge/Find_me_on-JFXCentral-blue?logo=googlechrome&logoColor=white)](https://www.jfx-central.com/libraries/libheiffx)
     

