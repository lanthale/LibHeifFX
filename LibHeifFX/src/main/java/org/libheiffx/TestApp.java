package org.libheiffx;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.libheifjava.DecodedImage;
import org.libheifjava.HeifAuxiliaryInfo;
import org.libheifjava.HeifColorInfo;
import org.libheifjava.HeifFile;
import org.libheifjava.HeifFormat;
import org.libheifjava.HeifImageInfo;
import org.libheifjava.HeifSequenceInfo;
import org.libheifjava.LibheifImage;

/**
 * JavaFX TestApp: shows all HEIF/HEIC/AVIF files of a directory (default
 * src/main/ressources) or the files given as arguments. Each tile shows the
 * image loaded by the JavaFX loader (sequences are animated), the image
 * information (bit depth, HDR, auxiliary images, sequence), the auxiliary
 * images (depth map, matte, gain map) and the metadata.
 */
public class TestApp extends Application {

    private static final Logger LOG = Logger.getLogger(TestApp.class.getName());
    private static final int SIZE = 200;
    private static final int AUX_SIZE = 90;

    @Override
    public void start(Stage stage) {
        HEIFImageLoaderFactory.install();

        List<File> files = files(getParameters().getRaw());
        FlowPane tiles = new FlowPane(10, 10);
        tiles.setPadding(new Insets(10));
        tiles.setAlignment(Pos.TOP_LEFT);

        Button refresh = new Button("Refresh");
        refresh.setOnAction(e -> loadAll(tiles, files));
        Label count = new Label(files.size() + " files");
        HBox toolbar = new HBox(10, refresh, count);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.setPadding(new Insets(10, 10, 0, 10));

        ScrollPane scroll = new ScrollPane(tiles);
        scroll.setFitToWidth(true);
        VBox root = new VBox(toolbar, scroll);
        VBox.setVgrow(scroll, javafx.scene.layout.Priority.ALWAYS);

        loadAll(tiles, files);
        stage.setTitle("LibHeifFX TestApp");
        stage.setScene(new Scene(root, 1280, 900));
        stage.show();
    }

    /**
     * @return the files of the arguments (files or directories) or of
     * src/main/ressources
     */
    private static List<File> files(List<String> args) {
        List<String> paths = args.isEmpty()
                ? List.of(System.getProperty("user.dir") + File.separator + "src" + File.separator + "main" + File.separator + "ressources")
                : args;
        List<File> result = new ArrayList<>();
        for (String path : paths) {
            File f = new File(path);
            if (f.isDirectory()) {
                File[] list = f.listFiles(TestApp::isHeif);
                if (list != null) {
                    Arrays.sort(list);
                    result.addAll(Arrays.asList(list));
                }
            } else if (f.isFile()) {
                result.add(f);
            }
        }
        return result;
    }

    private static boolean isHeif(File f) {
        String name = f.getName().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return f.isFile() && dot > 0 && HeifFormat.EXTENSIONS.contains(name.substring(dot + 1));
    }

    private void loadAll(FlowPane tiles, List<File> files) {
        tiles.getChildren().clear();
        for (File file : files) {
            tiles.getChildren().add(tile(file));
        }
    }

    /**
     * One tile: image (JavaFX loader, background loading), information,
     * auxiliary images and metadata.
     */
    private Node tile(File file) {
        Label title = new Label(file.getName());
        title.setStyle("-fx-font-weight: bold");

        ImageView view = new ImageView();
        view.setFitWidth(SIZE);
        view.setFitHeight(SIZE);
        view.setPreserveRatio(true);
        ProgressIndicator progress = new ProgressIndicator();
        StackPane imagePane = new StackPane(view, progress);
        imagePane.setMinSize(SIZE, SIZE);
        imagePane.setPrefSize(SIZE, SIZE);

        Label info = new Label();
        info.setWrapText(true);
        info.setMaxWidth(SIZE + 180);
        HBox auxBox = new HBox(5);
        TextArea meta = new TextArea();
        meta.setEditable(false);
        meta.setPrefRowCount(5);
        meta.setPrefWidth(SIZE + 180);

        VBox tile = new VBox(5, title, imagePane, info, auxBox, meta);
        tile.setPadding(new Insets(8));
        tile.setStyle("-fx-border-color: #c0c0c0; -fx-border-radius: 4; -fx-background-color: #fafafa;");

        Image img = new Image(file.toURI().toString(), SIZE, SIZE, true, true, true);
        progress.progressProperty().bind(img.progressProperty());
        img.progressProperty().addListener((ov, oldValue, newValue) -> {
            if (newValue.doubleValue() >= 1.0) {
                imagePane.getChildren().remove(progress);
                if (img.getException() != null) {
                    LOG.log(Level.SEVERE, "Cannot load " + file, img.getException());
                    imagePane.getChildren().add(new Label("Error:\n" + img.getException().getMessage()));
                }
            }
        });
        view.setImage(img);

        // information, auxiliary images and metadata with the libheifjava API
        // (fast for the small test files, so done on the FX thread)
        info.setText(describe(file, auxBox));
        meta.setText(metadata(file));
        return tile;
    }

    /**
     * @return text with the image/sequence information; adds the auxiliary
     * images to auxBox
     */
    private static String describe(File file, HBox auxBox) {
        StringBuilder sb = new StringBuilder();
        try (HeifFile heif = HeifFile.open(file.toPath())) {
            int images = heif.getNumberOfImages();
            sb.append("images: ").append(images);
            if (heif.hasSequence()) {
                HeifSequenceInfo seq = heif.sequenceInfo();
                sb.append("\nsequence: ").append(seq.width()).append('x').append(seq.height())
                        .append(", alpha=").append(seq.hasAlpha())
                        .append(", loops=").append(seq.loopCount() == 0 ? "endless" : seq.loopCount());
                if (seq.durationMillis() > 0) {
                    sb.append(", duration=").append(seq.durationMillis()).append(" ms");
                }
            }
            if (images > 0) {
                HeifImageInfo i = heif.info(0);
                sb.append("\nprimary: ").append(i.width()).append('x').append(i.height())
                        .append(", ").append(i.bitDepth()).append(" bit")
                        .append(", alpha=").append(i.hasAlpha())
                        .append(", thumbnails=").append(i.numberOfThumbnails())
                        .append(", icc=").append(i.iccProfile() != null);
                HeifColorInfo c = i.colorInfo();
                if (c != null) {
                    sb.append("\ncolor: primaries=").append(c.colorPrimaries())
                            .append(", transfer=").append(c.transferCharacteristics())
                            .append(", matrix=").append(c.matrixCoefficients());
                    if (c.isHdr()) {
                        sb.append(" -> HDR (").append(c.transferCharacteristics() == HeifColorInfo.TRANSFER_PQ ? "PQ" : "HLG").append(')');
                    }
                    if (c.maxContentLightLevel() != null) {
                        sb.append(", MaxCLL=").append(c.maxContentLightLevel()).append(" MaxFALL=").append(c.maxPicAverageLightLevel());
                    }
                }
                if (i.bitDepth() > 8) {
                    DecodedImage<short[]> d16 = heif.decode16(0);
                    sb.append("\n16 bit decode: ").append(d16.channels()).append(" channels, ")
                            .append(distinctRed(d16)).append(" distinct red values");
                }
                List<HeifAuxiliaryInfo> aux = i.auxiliaryImages();
                for (int a = 0; a < aux.size(); a++) {
                    HeifAuxiliaryInfo ai = aux.get(a);
                    sb.append("\naux ").append(a).append(": ").append(ai.kind()).append(' ')
                            .append(ai.width()).append('x').append(ai.height()).append(", ").append(ai.bitDepth()).append(" bit");
                    if (ai.depth() != null) {
                        sb.append(", ").append(ai.depth());
                    }
                    auxBox.getChildren().add(auxView(heif, a, ai));
                }
            }
        } catch (IOException | RuntimeException ex) {
            LOG.log(Level.WARNING, "Cannot read " + file, ex);
            sb.append("\nError: ").append(ex.getMessage());
        }
        return sb.toString();
    }

    private static int distinctRed(DecodedImage<short[]> img) {
        java.util.BitSet seen = new java.util.BitSet(65536);
        short[] p = img.pixels();
        for (int i = 0; i < p.length; i += img.channels()) {
            seen.set(p[i] & 0xFFFF);
        }
        return seen.cardinality();
    }

    /**
     * Decodes an auxiliary image (gray or RGB) into a small image view.
     */
    private static Node auxView(HeifFile heif, int auxIndex, HeifAuxiliaryInfo ai) throws IOException {
        DecodedImage<byte[]> d = heif.decodeAuxiliary(0, auxIndex);
        WritableImage img = new WritableImage(d.width(), d.height());
        PixelWriter pw = img.getPixelWriter();
        byte[] p = d.pixels();
        int ch = d.channels();
        for (int y = 0; y < d.height(); y++) {
            for (int x = 0; x < d.width(); x++) {
                int i = (y * d.width() + x) * ch;
                int r = p[i] & 0xFF;
                int g = ch >= 3 ? p[i + 1] & 0xFF : r;
                int b = ch >= 3 ? p[i + 2] & 0xFF : r;
                pw.setArgb(x, y, 0xFF000000 | r << 16 | g << 8 | b);
            }
        }
        ImageView v = new ImageView(img);
        v.setFitWidth(AUX_SIZE);
        v.setFitHeight(AUX_SIZE);
        v.setPreserveRatio(true);
        Label l = new Label(ai.kind().toString());
        l.setStyle("-fx-font-size: 10");
        return new VBox(2, v, l);
    }

    private static String metadata(File file) {
        try {
            Map<String, String> sorted = new TreeMap<>(new LibheifImage(file.getAbsolutePath()).getMetaData());
            StringBuilder sb = new StringBuilder();
            sorted.forEach((k, v) -> sb.append(k).append(' ').append(v).append('\n'));
            return sb.isEmpty() ? "(no metadata)" : sb.toString();
        } catch (IOException | RuntimeException ex) {
            return "(no metadata: " + ex.getMessage() + ")";
        }
    }

    public static void main(String[] args) {
        Logger logger = Logger.getLogger("");
        Handler handler = new ConsoleHandler();
        logger.addHandler(handler);
        logger.setLevel(Level.INFO);
        handler.setFormatter(new SimpleFormatter());
        launch(args);
    }
}
