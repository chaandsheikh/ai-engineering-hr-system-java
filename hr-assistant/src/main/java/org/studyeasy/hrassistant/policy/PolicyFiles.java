package org.studyeasy.hrassistant.policy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

/**
 * Files to blocks: the real type from the bytes, then PDF (PDFBox), Word (POI) or Markdown. The upload
 * checks run in the service; reading the text runs in a separate process (see {@link ParseMain}).
 */
public final class PolicyFiles {

    private PolicyFiles() {}

    public static final int MAX_PAGES = 300;
    static final long MAX_DOCX_BYTES = 100_000_000L; // uncompressed: stops zip bombs
    static final String SCANNED = "Page %d was a scan and was read by OCR. Please check its text.";
    static final String UNREADABLE = "Page %d has no readable text and was skipped.";

    // ---- the real file type -----------------------------------------------------------------

    /** The file's kind (pdf, docx, md), from its bytes; the extension must agree. */
    public static String check(String name, byte[] data) {
        String lower = name.toLowerCase(Locale.ROOT);
        String extension = lower.contains(".") ? lower.substring(lower.lastIndexOf('.')) : "";
        if (!List.of(".pdf", ".docx", ".md", ".markdown").contains(extension)) {
            throw new BadFile("unsupported_type", "Please choose a PDF, Word (.docx) or Markdown file.");
        }
        if (new String(data, StandardCharsets.ISO_8859_1).isBlank()) {
            throw new BadFile("empty", "This file is empty.");
        }
        BadFile mislabelled = new BadFile("unsupported_type",
                "This file's contents are not what its " + extension + " name says.");
        if (extension.equals(".pdf")) {
            if (!startsWith(data, "%PDF-")) {
                throw mislabelled;
            }
            checkPdf(data);
            return "pdf";
        }
        if (extension.equals(".docx")) {
            if (data.length >= 4 && (data[0] & 0xff) == 0xd0 && (data[1] & 0xff) == 0xcf
                    && (data[2] & 0xff) == 0x11 && (data[3] & 0xff) == 0xe0) {
                throw new BadFile("encrypted", "This Word file is encrypted or in the old .doc format.");
            }
            if (!startsWith(data, "PK")) {
                throw mislabelled;
            }
            checkDocx(data, mislabelled);
            return "docx";
        }
        for (byte b : data) {
            if (b == 0) {
                throw mislabelled;
            }
        }
        try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(data));
        } catch (CharacterCodingException e) {
            throw mislabelled;
        }
        return "md";
    }

    private static boolean startsWith(byte[] data, String prefix) {
        byte[] p = prefix.getBytes(StandardCharsets.ISO_8859_1);
        if (data.length < p.length) {
            return false;
        }
        for (int i = 0; i < p.length; i++) {
            if (data[i] != p[i]) {
                return false;
            }
        }
        return true;
    }

    private static void checkPdf(byte[] data) {
        try (PDDocument pdf = Loader.loadPDF(data)) {
            if (pdf.isEncrypted()) {
                throw new BadFile("encrypted", "This PDF is encrypted. Please save it without protection.");
            }
            if (pdf.getNumberOfPages() == 0) {
                throw new BadFile("empty", "This PDF has no pages.");
            }
            if (pdf.getNumberOfPages() > MAX_PAGES) {
                throw new BadFile("damaged", "This PDF has more than " + MAX_PAGES + " pages.");
            }
        } catch (InvalidPasswordException e) {
            throw new BadFile("encrypted", "This PDF is password-protected.");
        } catch (IOException | RuntimeException e) {
            if (e instanceof BadFile bad) {
                throw bad;
            }
            throw new BadFile("damaged", "This PDF is damaged and cannot be opened.");
        }
    }

    private static void checkDocx(byte[] data, BadFile mislabelled) {
        BadFile damaged = new BadFile("damaged", "This Word file is damaged and cannot be opened.");
        boolean document = false;
        int entries = 0;
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            byte[] buffer = new byte[8192];
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                entries++;
                document |= entry.getName().equals("word/document.xml");
                int read;
                while ((read = zip.read(buffer)) > 0) {
                    total += read;
                    if (total > MAX_DOCX_BYTES) {
                        throw damaged;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof BadFile bad) {
                throw bad;
            }
            throw damaged;
        }
        if (entries == 0) {
            throw damaged;
        }
        if (!document) {
            throw mislabelled;
        }
    }

    // ---- readers ------------------------------------------------------------------------------

    public static ParseResult parse(Path path, String kind, String fileName) throws IOException {
        List<String> warnings = new ArrayList<>();
        List<Block> blocks = switch (kind) {
            case "pdf" -> readPdf(path, warnings);
            case "docx" -> readDocx(path);
            default -> PolicyText.readMarkdown(Files.readString(path, StandardCharsets.UTF_8));
        };
        return PolicyText.parse(blocks, warnings, fileName);
    }

    static List<Block> readDocx(Path path) {
        try (XWPFDocument document = new XWPFDocument(Files.newInputStream(path))) {
            Pattern heading = Pattern.compile("(?i)heading ?(\\d)|title");
            List<Block> blocks = new ArrayList<>();
            for (IBodyElement item : document.getBodyElements()) {
                if (item instanceof XWPFTable table) {
                    List<List<String>> rows = new ArrayList<>();
                    for (XWPFTableRow row : table.getRows()) {
                        List<String> cells = new ArrayList<>();
                        for (XWPFTableCell cell : row.getTableCells()) {
                            cells.add(cell.getText().strip());
                        }
                        rows.add(cells);
                    }
                    blocks.add(new Block(Block.TABLE, PolicyText.tableText(rows), 0, null, null));
                } else if (item instanceof XWPFParagraph paragraph) {
                    String text = paragraph.getText().strip();
                    if (text.isEmpty()) {
                        continue;
                    }
                    Integer level = null;
                    XWPFStyle style = paragraph.getStyleID() == null ? null
                            : document.getStyles().getStyle(paragraph.getStyleID());
                    String name = style != null && style.getName() != null ? style.getName() : String.valueOf(paragraph.getStyleID());
                    var m = heading.matcher(name);
                    if (m.lookingAt()) {
                        level = m.group(1) == null ? 0 : Integer.parseInt(m.group(1));
                    }
                    blocks.addAll(PolicyText.line(text, level, null));
                }
            }
            return blocks;
        } catch (IOException | RuntimeException e) {
            throw new BadFile("damaged", "This Word file is damaged and cannot be opened.");
        }
    }

    static List<Block> readPdf(Path path, List<String> warnings) throws IOException {
        List<List<Block>> pages = new ArrayList<>();
        try (PDDocument pdf = Loader.loadPDF(path.toFile())) {
            if (pdf.getNumberOfPages() > MAX_PAGES) {
                throw new BadFile("damaged", "This PDF has more than " + MAX_PAGES + " pages.");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            PDFRenderer renderer = new PDFRenderer(pdf);
            for (int number = 1; number <= pdf.getNumberOfPages(); number++) {
                stripper.setStartPage(number);
                stripper.setEndPage(number);
                String text = stripper.getText(pdf).strip();
                List<String> lines = List.of(text.split("\\r?\\n"));
                PDPage page = pdf.getPage(number - 1);
                if (text.length() < 20 && hasImages(page)) {
                    String scanned = ocr(renderer.renderImageWithDPI(number - 1, 200));
                    warnings.add((scanned.isEmpty() ? UNREADABLE : SCANNED).formatted(number));
                    lines = List.of(scanned.split("\\r?\\n"));
                }
                List<Block> blocks = new ArrayList<>();
                for (String line : lines) {
                    if (!line.isBlank()) {
                        blocks.addAll(PolicyText.line(line, null, number));
                    }
                }
                pages.add(blocks);
            }
        }
        return merged(withoutRunningLines(pages));
    }

    private static boolean hasImages(PDPage page) {
        PDResources resources = page.getResources();
        if (resources == null) {
            return false;
        }
        for (COSName name : resources.getXObjectNames()) {
            try {
                if (resources.getXObject(name) instanceof org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) {
                    return true;
                }
            } catch (IOException e) {
                return true;
            }
        }
        return false;
    }

    /** Join the lines of a paragraph, and a table that continues on the next page. */
    static List<Block> merged(List<Block> blocks) {
        List<Block> out = new ArrayList<>();
        for (Block block : blocks) {
            Block last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last.kind().equals(Block.TEXT) && block.kind().equals(Block.TEXT)) {
                out.set(out.size() - 1, last.withText(last.text() + " " + block.text()));
            } else {
                out.add(block);
            }
        }
        return out;
    }

    /** Drop headers and footers: the same first or last line (digits aside) on most pages. */
    static List<Block> withoutRunningLines(List<List<Block>> pages) {
        Map<String, Integer> ends = new HashMap<>();
        for (List<Block> page : pages) {
            if (!page.isEmpty()) {
                java.util.Set<String> shapes = new java.util.HashSet<>(
                        List.of(shape(page.get(0)), shape(page.get(page.size() - 1))));
                shapes.forEach(s -> ends.merge(s, 1, Integer::sum));
            }
        }
        List<Block> out = new ArrayList<>();
        for (List<Block> page : pages) {
            for (int i = 0; i < page.size(); i++) {
                Block block = page.get(i);
                int count = ends.getOrDefault(shape(block), 0);
                boolean running = count >= 3 && count > pages.size() / 2.0;
                if (!((i == 0 || i == page.size() - 1) && running)) {
                    out.add(block);
                }
            }
        }
        return out;
    }

    private static String shape(Block block) {
        return block.text().replaceAll("\\d+", "#");
    }

    /** Local OCR with Tesseract; "" when it is not installed or reads nothing. */
    static String ocr(BufferedImage image) {
        try {
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            ImageIO.write(image, "png", png);
            Process process = new ProcessBuilder("tesseract", "stdin", "stdout", "-l", "eng").start();
            Thread writer = Thread.startVirtualThread(() -> {
                try (var out = process.getOutputStream()) {
                    out.write(png.toByteArray());
                } catch (IOException e) {
                    // tesseract ended early
                }
            });
            Thread reader = Thread.startVirtualThread(() -> {
                try {
                    process.getErrorStream().transferTo(java.io.OutputStream.nullOutputStream());
                } catch (IOException e) {
                    // ignored
                }
            });
            byte[] text = process.getInputStream().readAllBytes();
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "";
            }
            writer.join();
            reader.join();
            return new String(text, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
    }
}
