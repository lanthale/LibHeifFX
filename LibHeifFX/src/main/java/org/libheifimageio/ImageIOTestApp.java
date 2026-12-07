package org.libheifimageio;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.event.IIOReadProgressListener;
import javax.imageio.stream.ImageInputStream;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import org.libheifjava.HeifFormat;

/**
 * Swing TestApp for the ImageIO plugin (no JavaFX needed): shows all
 * HEIF/HEIC/AVIF files of a directory (default src/main/ressources) or the
 * files given as arguments. For each file the reader is used like an
 * application would use it:
 * <ul>
 * <li>preview of the primary image with source subsampling and progress</li>
 * <li>embedded thumbnail (readThumbnail)</li>
 * <li>all images of the file (getNumImages/read)</li>
 * <li>16 bit destination type for images with more than 8 bit</li>
 * <li>image sequences played as animation (getFrameDurationMillis,
 * getLoopCount)</li>
 * </ul>
 * Start (class path):
 * {@code java --enable-native-access=ALL-UNNAMED -cp LibHeifFX.jar org.libheifimageio.ImageIOTestApp [files/dirs]}
 */
public class ImageIOTestApp {

    private static final Logger LOG = Logger.getLogger(ImageIOTestApp.class.getName());
    private static final int SIZE = 220;
    private static final int SMALL = 70;

    /** decodes in the background, 2 files at a time */
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "ImageIOTestApp-decoder");
        t.setDaemon(true);
        return t;
    });
    private final List<Timer> animations = new ArrayList<>();

    public static void main(String[] args) {
        List<File> files = files(Arrays.asList(args));
        SwingUtilities.invokeLater(() -> new ImageIOTestApp().show(files));
    }

    private void show(List<File> files) {
        JFrame frame = new JFrame("LibHeifFX ImageIO TestApp");
        frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);

        JPanel tiles = new JPanel(new GridLayout(0, 3, 10, 10));
        tiles.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JButton refresh = new JButton("Refresh");
        refresh.addActionListener(e -> loadAll(tiles, files));
        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        toolbar.add(refresh);
        // HEIF formats registered by the plugin (ServiceLoader / module provides)
        String formats = String.join(", ", Arrays.stream(ImageIO.getReaderFormatNames())
                .map(n -> n.toLowerCase(Locale.ROOT)).filter(n -> n.matches("heic|heif|avif")).distinct().sorted().toList());
        toolbar.add(new JLabel(files.size() + " files, registered HEIF formats: " + (formats.isEmpty() ? "none!" : formats)));

        JScrollPane scroll = new JScrollPane(tiles);
        scroll.getVerticalScrollBar().setUnitIncrement(20);
        frame.getContentPane().add(toolbar, BorderLayout.NORTH);
        frame.getContentPane().add(scroll, BorderLayout.CENTER);
        loadAll(tiles, files);
        frame.setSize(1300, 900);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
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
                File[] list = f.listFiles(ImageIOTestApp::isHeif);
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

    private void loadAll(JPanel tiles, List<File> files) {
        animations.forEach(Timer::stop);
        animations.clear();
        tiles.removeAll();
        for (File file : files) {
            tiles.add(tile(file));
        }
        tiles.revalidate();
        tiles.repaint();
    }

    /** UI elements of one tile, filled by the background decoding */
    private static final class Tile {

        final JPanel panel = new JPanel(new BorderLayout(5, 5));
        final JLabel image = new JLabel("", JLabel.CENTER);
        final JProgressBar progress = new JProgressBar(0, 100);
        final JPanel extras = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        final JTextArea info = new JTextArea(9, 30);
    }

    private JPanel tile(File file) {
        Tile t = new Tile();
        JLabel title = new JLabel(file.getName());
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        t.image.setPreferredSize(new Dimension(SIZE, SIZE));
        t.progress.setStringPainted(true);
        t.info.setEditable(false);
        t.info.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        t.info.setLineWrap(true);

        JPanel top = new JPanel(new BorderLayout());
        top.add(title, BorderLayout.NORTH);
        top.add(t.image, BorderLayout.CENTER);
        top.add(t.progress, BorderLayout.SOUTH);
        JPanel bottom = new JPanel();
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));
        bottom.add(t.extras);
        bottom.add(new JScrollPane(t.info));
        t.panel.add(top, BorderLayout.NORTH);
        t.panel.add(bottom, BorderLayout.CENTER);
        t.panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Color.LIGHT_GRAY), BorderFactory.createEmptyBorder(6, 6, 6, 6)));

        executor.submit(() -> read(file, t));
        return t.panel;
    }

    /**
     * Reads the file with the ImageIO reader (background thread) and fills
     * the tile.
     */
    private void read(File file, Tile t) {
        StringBuilder sb = new StringBuilder();
        try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new IllegalStateException("No ImageIO reader found (plugin not registered?)");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                sb.append("reader: ").append(reader.getClass().getSimpleName())
                        .append(" (").append(reader.getFormatName()).append(")\n");
                reader.addIIOReadProgressListener(progressListener(t.progress));
                HEIFImageReader heif = reader instanceof HEIFImageReader h ? h : null;

                if (heif != null && heif.isSequence()) {
                    readSequence(heif, t, sb);
                } else {
                    readStill(reader, t, sb);
                }
            } finally {
                reader.dispose();
            }
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "Cannot read " + file, ex);
            sb.append("ERROR: ").append(ex);
            SwingUtilities.invokeLater(() -> {
                t.image.setText("<html><center>Error:<br>" + ex.getMessage() + "</center></html>");
                t.progress.setVisible(false);
            });
        }
        String text = sb.toString();
        System.out.println("== " + file.getName() + "\n" + text);
        SwingUtilities.invokeLater(() -> {
            t.info.setText(text);
            t.info.setCaretPosition(0);
        });
    }

    /**
     * Still images: preview with subsampling, thumbnails, all images, 16 bit.
     */
    private void readStill(ImageReader reader, Tile t, StringBuilder sb) throws Exception {
        int count = reader.getNumImages(true);
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        sb.append("images: ").append(count).append('\n');

        // preview of the primary image: subsampling to about the tile size
        ImageReadParam param = reader.getDefaultReadParam();
        int sub = Math.max(1, Math.max(width, height) / SIZE);
        param.setSourceSubsampling(sub, sub, 0, 0);
        long start = System.nanoTime();
        BufferedImage preview = reader.read(0, param);
        long millis = (System.nanoTime() - start) / 1_000_000;
        sb.append(String.format("image 0: %dx%d, read with subsampling %d -> %dx%d, type %s, %d ms%n",
                width, height, sub, preview.getWidth(), preview.getHeight(), typeName(preview), millis));
        setImage(t, preview);

        List<JLabel> extras = new ArrayList<>();
        // embedded thumbnails
        for (int i = 0; i < count; i++) {
            for (int th = 0; th < reader.getNumThumbnails(i); th++) {
                start = System.nanoTime();
                BufferedImage thumb = reader.readThumbnail(i, th);
                sb.append(String.format("thumbnail %d of image %d: %dx%d, %d ms%n", th, i, thumb.getWidth(), thumb.getHeight(),
                        (System.nanoTime() - start) / 1_000_000));
                extras.add(small(thumb, "thumb " + i + "/" + th));
            }
        }
        // the other images of the file
        for (int i = 1; i < count; i++) {
            ImageReadParam p = reader.getDefaultReadParam();
            int s = Math.max(1, Math.max(reader.getWidth(i), reader.getHeight(i)) / SMALL);
            p.setSourceSubsampling(s, s, 0, 0);
            BufferedImage img = reader.read(i, p);
            sb.append(String.format("image %d: %dx%d%n", i, reader.getWidth(i), reader.getHeight(i)));
            extras.add(small(img, "image " + i));
        }
        // image types: 16 bit for images with more than 8 bit
        List<ImageTypeSpecifier> types = new ArrayList<>();
        reader.getImageTypes(0).forEachRemaining(types::add);
        sb.append("image types: ").append(types.size()).append(types.size() > 1 ? " (8 bit + 16 bit)" : " (8 bit)").append('\n');
        if (types.size() > 1) {
            ImageReadParam p16 = reader.getDefaultReadParam();
            p16.setDestinationType(types.get(types.size() - 1));
            p16.setSourceSubsampling(sub, sub, 0, 0);
            BufferedImage img16 = reader.read(0, p16);
            sb.append(String.format("16 bit read: %dx%d, data type %s, %d bands, %d distinct red values%n",
                    img16.getWidth(), img16.getHeight(),
                    img16.getRaster().getDataBuffer().getDataType() == DataBuffer.TYPE_USHORT ? "USHORT" : "other",
                    img16.getRaster().getNumBands(), distinctRed(img16)));
            extras.add(small(img16, "16 bit"));
        }
        SwingUtilities.invokeLater(() -> extras.forEach(t.extras::add));
    }

    /**
     * Sequences: decodes all frames and plays them with their durations.
     */
    private void readSequence(HEIFImageReader reader, Tile t, StringBuilder sb) throws Exception {
        sb.append("sequence: ").append(reader.getWidth(0)).append('x').append(reader.getHeight(0))
                .append(", getNumImages(false)=").append(reader.getNumImages(false)).append('\n');
        long start = System.nanoTime();
        int count = reader.getNumImages(true); // decodes all frames once
        sb.append(String.format("frames: %d (counted in %d ms), loop count: %s%n", count, (System.nanoTime() - start) / 1_000_000,
                reader.getLoopCount() == 0 ? "endless" : reader.getLoopCount()));
        List<ImageIcon> frames = new ArrayList<>();
        int[] durations = new int[count];
        StringBuilder ds = new StringBuilder();
        for (int i = 0; i < count; i++) {
            frames.add(new ImageIcon(scale(reader.read(i), SIZE)));
            durations[i] = reader.getFrameDurationMillis(i);
            ds.append(i == 0 ? "" : ", ").append(durations[i]);
        }
        sb.append("frame durations (ms): ").append(ds).append('\n');
        // 16 bit frame
        List<ImageTypeSpecifier> types = new ArrayList<>();
        reader.getImageTypes(0).forEachRemaining(types::add);
        ImageReadParam p16 = reader.getDefaultReadParam();
        p16.setDestinationType(types.get(types.size() - 1));
        BufferedImage f16 = reader.read(0, p16);
        sb.append("16 bit frame 0: data type ").append(f16.getRaster().getDataBuffer().getDataType() == DataBuffer.TYPE_USHORT ? "USHORT" : "other").append('\n');
        // seeking backwards restarts at the first frame
        BufferedImage again = reader.read(1);
        sb.append("re-read frame 1 after frame ").append(count - 1).append(": ").append(again.getWidth()).append('x').append(again.getHeight()).append('\n');

        int loops = reader.getLoopCount();
        SwingUtilities.invokeLater(() -> {
            t.progress.setVisible(false);
            t.image.setIcon(frames.get(0));
            JLabel status = new JLabel();
            t.extras.add(status);
            animate(t.image, status, frames, durations, loops);
        });
    }

    /** plays the frames with a Swing timer: duration per frame, loops (0 = endless) */
    private void animate(JLabel label, JLabel status, List<ImageIcon> frames, int[] durations, int loops) {
        int[] state = {0, 0}; // frame, loop
        Timer timer = new Timer(Math.max(20, durations[0]), null);
        timer.addActionListener(e -> {
            state[0]++;
            if (state[0] >= frames.size()) {
                state[0] = 0;
                state[1]++;
                if (loops > 0 && state[1] >= loops) {
                    timer.stop();
                    status.setText("finished after " + loops + " loop(s)");
                    return;
                }
            }
            label.setIcon(frames.get(state[0]));
            status.setText("frame " + (state[0] + 1) + "/" + frames.size() + ", loop " + (state[1] + 1) + (loops == 0 ? "/endless" : "/" + loops));
            timer.setDelay(Math.max(20, durations[state[0]]));
        });
        animations.add(timer);
        timer.start();
    }

    private static IIOReadProgressListener progressListener(JProgressBar bar) {
        return new IIOReadProgressListener() {
            @Override
            public void imageStarted(javax.imageio.ImageReader source, int imageIndex) {
                SwingUtilities.invokeLater(() -> bar.setValue(0));
            }

            @Override
            public void imageProgress(javax.imageio.ImageReader source, float percentageDone) {
                int v = Math.round(percentageDone);
                SwingUtilities.invokeLater(() -> bar.setValue(v));
            }

            @Override
            public void imageComplete(javax.imageio.ImageReader source) {
                SwingUtilities.invokeLater(() -> bar.setValue(100));
            }

            @Override
            public void sequenceStarted(javax.imageio.ImageReader source, int minIndex) {
            }

            @Override
            public void sequenceComplete(javax.imageio.ImageReader source) {
            }

            @Override
            public void thumbnailStarted(javax.imageio.ImageReader source, int imageIndex, int thumbnailIndex) {
            }

            @Override
            public void thumbnailProgress(javax.imageio.ImageReader source, float percentageDone) {
            }

            @Override
            public void thumbnailComplete(javax.imageio.ImageReader source) {
            }

            @Override
            public void readAborted(javax.imageio.ImageReader source) {
                SwingUtilities.invokeLater(() -> bar.setString("aborted"));
            }
        };
    }

    private static void setImage(Tile t, BufferedImage img) {
        ImageIcon icon = new ImageIcon(scale(img, SIZE));
        SwingUtilities.invokeLater(() -> t.image.setIcon(icon));
    }

    private static JLabel small(BufferedImage img, String text) {
        JLabel l = new JLabel(text, new ImageIcon(scale(img, SMALL)), JLabel.CENTER);
        l.setVerticalTextPosition(JLabel.BOTTOM);
        l.setHorizontalTextPosition(JLabel.CENTER);
        l.setFont(l.getFont().deriveFont(10f));
        return l;
    }

    /** scales to fit into size x size (also converts 16 bit images for display) */
    private static BufferedImage scale(BufferedImage img, int size) {
        double f = Math.min(1.0, Math.min((double) size / img.getWidth(), (double) size / img.getHeight()));
        int w = Math.max(1, (int) Math.round(img.getWidth() * f));
        int h = Math.max(1, (int) Math.round(img.getHeight() * f));
        BufferedImage out = new BufferedImage(w, h, img.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(img, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    private static int distinctRed(BufferedImage img) {
        java.util.BitSet seen = new java.util.BitSet(65536);
        var raster = img.getRaster();
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                seen.set(raster.getSample(x, y, 0));
            }
        }
        return seen.cardinality();
    }

    private static String typeName(BufferedImage img) {
        return switch (img.getType()) {
            case BufferedImage.TYPE_INT_RGB -> "INT_RGB";
            case BufferedImage.TYPE_INT_ARGB -> "INT_ARGB";
            default -> "custom (" + img.getType() + ")";
        };
    }
}
