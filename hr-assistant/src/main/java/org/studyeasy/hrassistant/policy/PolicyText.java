package org.studyeasy.hrassistant.policy;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Blocks to chunks. A document becomes a list of blocks (headings, paragraphs, tables); the chunker then makes
 * one chunk per rule, the lowest heading with its text, with the whole heading path on top.
 * Plain functions, no files and no database, so the tests can read them like a recipe.
 */
public final class PolicyText {

    private PolicyText() {}

    public static final int MAX_CHUNK = 900; // characters: about 200 tokens, inside all-MiniLM-L6-v2's 256
    public static final List<String> OFFICES = List.of("London", "Berlin");
    static final String SUSPICIOUS = "Section \"%s\" contains text that reads like instructions to the assistant. "
            + "Check it before publishing.";
    /** Rules sit below every heading. */
    static final int RULE_LEVEL = 10;

    private static final Pattern INSTRUCTION = Pattern.compile(
            "\\b(ignore|disregard|forget|override)\\b.{0,30}\\b(rules?|instructions?|prompts?)\\b"
                    + "|\\bsystem (prompt|instruction)\\b|\\byou are now\\b",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    // "4. Leave" or "4.3 Carry-over": a number, then a short title with no full stop at the end.
    private static final Pattern TITLE = Pattern.compile("^(\\d{1,2}\\.|\\d{1,2}(?:\\.\\d{1,2}){1,3}\\.?)\\s+([A-Z].{1,60})$");
    // "4.3.2 London (United Kingdom). Carried-over days must...": a rule, with its own short title.
    private static final Pattern RULE =
            Pattern.compile("^(\\d{1,2}(?:\\.\\d{1,2}){1,3})\\.?\\s+([A-Z\"\u201c].*)$", Pattern.DOTALL);
    private static final Pattern RULE_TITLE = Pattern.compile("^([^.\\n]{2,60})\\.(?:\\s|$)");
    // Parts of a document that describe the document itself; searching them only adds noise.
    private static final Pattern HOUSEKEEPING =
            Pattern.compile("\\b(document|revision|version) history\\b|\\bcontents\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern HASHES = Pattern.compile("^(#{1,6})\\s+(.*)");
    private static final Pattern TABLE_RULE = Pattern.compile("---|\\|[\\s:|-]+\\|");

    // ---- lines and paragraphs -------------------------------------------------------------

    /** A line or paragraph as blocks: a heading, a numbered rule (its heading and text), or text. */
    public static List<Block> line(String raw, Integer level, Integer page) {
        String text = raw.replace("**", "").strip();
        Matcher title = TITLE.matcher(text);
        if (title.matches() && (level != null || !endsWithPunctuation(text))) {
            String number = title.group(1).replaceAll("\\.$", "");
            int at = level != null ? level : (int) number.chars().filter(c -> c == '.').count() + 1;
            return List.of(new Block(Block.HEADING, text, at, number, page));
        }
        if (level != null) {
            return List.of(new Block(Block.HEADING, text, level, null, page));
        }
        Matcher rule = RULE.matcher(text);
        if (!rule.matches()) {
            return List.of(Block.text(text, page));
        }
        String number = rule.group(1);
        String body = rule.group(2);
        Matcher shortTitle = RULE_TITLE.matcher(body);
        String heading = shortTitle.find() ? number + " " + shortTitle.group(1) : number;
        int dots = (int) number.chars().filter(c -> c == '.').count();
        return List.of(new Block(Block.HEADING, heading, RULE_LEVEL + dots, number, page), Block.text(body, page));
    }

    private static boolean endsWithPunctuation(String text) {
        return text.endsWith(".") || text.endsWith(";") || text.endsWith(",") || text.endsWith(":");
    }

    public static List<Block> readMarkdown(String source) {
        List<Block> blocks = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        String text = source.replace("\r\n", "\n");
        if (text.startsWith("\ufeff")) {
            text = text.substring(1);
        }
        for (String line : text.split("\n", -1)) {
            Matcher hashes = HASHES.matcher(line);
            boolean heading = hashes.find();
            if (heading || line.isBlank()) {
                flush(lines, blocks);
            }
            if (heading) {
                blocks.addAll(line(hashes.group(2), hashes.group(1).length() - 1, null));
            } else if (!line.isBlank() && !TABLE_RULE.matcher(line.strip()).matches()) {
                lines.add(line);
            }
        }
        flush(lines, blocks);
        return blocks;
    }

    private static void flush(List<String> lines, List<Block> blocks) {
        String body = String.join("\n", lines).strip();
        if (!body.isEmpty()) {
            if (body.startsWith("|")) {
                blocks.add(new Block(Block.TABLE, body, 0, null, null));
            } else {
                blocks.addAll(line(body, null, null));
            }
        }
        lines.clear();
    }

    public static String tableText(List<List<String>> rows) {
        List<String> out = new ArrayList<>();
        for (List<String> row : rows) {
            out.add("| " + String.join(" | ", row.stream()
                    .map(c -> c == null ? "" : c.replace("\n", " ")).toList()) + " |");
        }
        return String.join("\n", out);
    }

    // ---- chunks: one per rule -----------------------------------------------------------------

    /**
     * One chunk per rule (the lowest heading), its heading path on top, tables kept whole. The cover page
     * and the document history are left out: they describe the document.
     */
    public static List<Chunk> structureChunks(List<Block> blocks) {
        boolean numbered = blocks.stream().anyMatch(b -> b.isHeading() && b.number() != null);
        List<Chunk> chunks = new ArrayList<>();
        List<Block> trail = new ArrayList<>();
        List<Block> body = new ArrayList<>();
        for (Block block : blocks) {
            if (block.isHeading()) {
                flush(chunks, trail, body, numbered);
                while (!trail.isEmpty() && trail.get(trail.size() - 1).level() >= block.level()) {
                    trail.remove(trail.size() - 1);
                }
                trail.add(block);
            } else {
                body.add(block);
            }
        }
        flush(chunks, trail, body, numbered);
        return chunks;
    }

    private static void flush(List<Chunk> chunks, List<Block> trail, List<Block> body, boolean numbered) {
        boolean housekeeping = trail.stream().anyMatch(h -> HOUSEKEEPING.matcher(h.text()).find());
        boolean cover = numbered && trail.stream().noneMatch(h -> h.number() != null);
        if (!body.isEmpty() && !housekeeping && !cover) {
            Block leaf = trail.isEmpty() ? new Block(Block.HEADING, "Document", 0, null, null) : trail.get(trail.size() - 1);
            String path = trail.isEmpty() ? leaf.text() : String.join(" > ", trail.stream().map(Block::text).toList());
            String prose = join(body.stream().filter(b -> !b.kind().equals(Block.TABLE)).toList());
            List<String> tables = body.stream().filter(b -> b.kind().equals(Block.TABLE)).map(Block::text).toList();
            String whole = join(body);
            List<String> parts = new ArrayList<>();
            if (whole.length() <= MAX_CHUNK) {
                parts.add(whole);
            } else {
                parts.addAll(TextSplitter.split(prose));
                parts.addAll(tables);
            }
            // An untitled rule ("4.6.1 An employee...") takes the title of its section.
            String title = "Document";
            for (int i = trail.size() - 1; i >= 0; i--) {
                String t = untitle(trail.get(i).text());
                if (!t.isEmpty()) {
                    title = t;
                    break;
                }
            }
            String section = null;
            for (int i = trail.size() - 1; i >= 0 && section == null; i--) {
                section = trail.get(i).number();
            }
            Integer page = leaf.page();
            for (Block b : body) {
                if (page == null) {
                    page = b.page();
                }
            }
            for (String part : parts) {
                chunks.add(new Chunk(part, path, title, section, page, officesIn(path), INSTRUCTION.matcher(part).find()));
            }
        }
        body.clear();
    }

    private static String untitle(String heading) {
        return heading.replaceFirst("^[\\d.]+\\s*", "");
    }

    private static String join(List<Block> blocks) {
        return String.join("\n", blocks.stream().map(Block::text).toList()).strip();
    }

    /**
     * A rule whose heading names one office ("4.3.3 Berlin (Germany)") applies only there. This can only
     * narrow who sees it; a rule naming every office is for all.
     */
    static List<String> officesIn(String path) {
        List<String> named = OFFICES.stream()
                .filter(o -> Pattern.compile("\\b" + o + "\\b").matcher(path).find()).toList();
        return named.size() < OFFICES.size() ? named : List.of();
    }

    // ---- suggestions: shown to the publisher, never trusted -----------------------------------------

    private static final String DATE = "(\\d{1,2} [A-Z][a-z]+ \\d{4}|\\d{4}-\\d{2}-\\d{2})";

    public static Map<String, Object> suggestDetails(List<Block> blocks, String fileName) {
        String all = String.join("\n", blocks.stream().map(Block::text).toList());
        String text = all.substring(0, Math.min(all.length(), 3000));
        String title = blocks.stream().filter(b -> b.isHeading() && b.number() == null).map(Block::text)
                .findFirst().orElse(null);
        if (title == null) {
            title = blocks.stream().map(Block::text).filter(t -> t.length() <= 100).findFirst()
                    .orElse(fileName.replaceFirst("\\.[^.]*$", ""));
        }
        Matcher version = Pattern.compile("\\bversion[\\s:|]+v?(\\d+(?:\\.\\d+){0,2})", Pattern.CASE_INSENSITIVE).matcher(text);
        Matcher key = Pattern.compile("\\bDocument(?:\\s+ID)?[\\s:|]+([A-Z0-9]+(?:-[A-Z0-9]+)+)\\b").matcher(text);
        Matcher start = Pattern.compile("\\beffective(?:\\s+(?:from|date))?[\\s:|]+" + DATE, Pattern.CASE_INSENSITIVE)
                .matcher(text);
        String slug = title.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "-").replaceAll("^-+|-+$", "");
        slug = slug.substring(0, Math.min(slug.length(), 40));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("title", title.substring(0, Math.min(title.length(), 200)));
        out.put("doc_key", key.find() ? key.group(1) : slug);
        out.put("version", version.find() ? version.group(1) : null);
        out.put("effective_from", start.find() ? iso(start.group(1)) : null);
        out.put("offices", OFFICES.stream()
                .filter(o -> Pattern.compile("\\b" + o + "\\b").matcher(text).find()).toList());
        return out;
    }

    private static String iso(String text) {
        for (String pattern : List.of("d MMMM uuuu", "uuuu-MM-dd")) {
            try {
                return LocalDate.parse(text, DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)).toString();
            } catch (DateTimeParseException e) {
                // try the next form
            }
        }
        return null;
    }

    /** Chunks and notes from blocks; shared by every file type. */
    public static ParseResult parse(List<Block> blocks, List<String> warnings, String fileName) {
        List<Chunk> chunks = structureChunks(blocks);
        if (chunks.stream().noneMatch(c -> Pattern.compile("\\w{3}").matcher(c.text()).find())) {
            throw new BadFile("empty", "No readable text was found in this file.");
        }
        List<String> notes = new ArrayList<>(warnings);
        chunks.stream().filter(Chunk::suspicious).map(c -> SUSPICIOUS.formatted(c.title())).forEach(notes::add);
        return new ParseResult(chunks, notes.stream().distinct().filter(Objects::nonNull).toList(),
                suggestDetails(blocks, fileName));
    }
}
