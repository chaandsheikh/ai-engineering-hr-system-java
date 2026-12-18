package org.studyeasy.hrassistant.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Reading real files: the course's handbook as Markdown, Word and PDF, and the upload checks. */
class PolicyFilesTest {

    static final Path DOCS = Path.of("sample_docs");

    private static Map<String, Chunk> bySection(ParseResult parsed) {
        return parsed.chunks().stream().filter(c -> c.section() != null)
                .collect(Collectors.toMap(Chunk::section, c -> c, (a, b) -> a));
    }

    @Test
    void theMarkdownHandbookGivesOneChunkPerRuleWithTheRightDates() throws IOException {
        ParseResult parsed = PolicyFiles.parse(DOCS.resolve("handbook_v3.0.md"), "md", "handbook_v3.0.md");
        Map<String, Chunk> sections = bySection(parsed);
        assertThat(sections.get("4.3.2").text()).contains("30 June");
        assertThat(sections.get("4.3.2").offices()).containsExactly("London");
        assertThat(sections.get("4.3.2").path()).contains("4.3.2");
        assertThat(sections.get("4.3.3").text()).contains("31 March");
        assertThat(sections.get("4.3.3").offices()).containsExactly("Berlin");
        assertThat(parsed.suggested()).containsEntry("doc_key", "NW-HR-POL-001").containsEntry("version", "3.0");
        // The cover page and the document history describe the document: they are not searchable rules.
        assertThat(parsed.chunks()).noneMatch(c -> c.path().toLowerCase().contains("document history"));
        assertThat(parsed.chunks()).allMatch(c -> c.text().length() <= PolicyText.MAX_CHUNK + 400 || c.text().startsWith("|"));
    }

    @ParameterizedTest
    @CsvSource({"Northwind_HR_Policy_Handbook_v3.0.pdf,pdf", "Northwind_HR_Policy_Handbook_v3.0.docx,docx"})
    void wordAndPdfGiveTheSameCarryOverRulesAsMarkdown(String file, String kind) throws IOException {
        Path path = DOCS.resolve(file);
        PolicyFiles.check(file, Files.readAllBytes(path));
        ParseResult parsed = PolicyFiles.parse(path, kind, file);
        Map<String, Chunk> sections = bySection(parsed);
        ParseResult markdown = PolicyFiles.parse(DOCS.resolve("handbook_v3.0.md"), "md", "handbook_v3.0.md");
        System.out.println(kind + " sections " + sections.keySet().size() + " vs markdown " + bySection(markdown).keySet().size()
                + " missing " + bySection(markdown).keySet().stream().filter(k -> !sections.containsKey(k)).toList());
        assertThat(sections.get("4.3.2")).isNotNull();
        assertThat(sections.get("4.3.2").text()).contains("30 June");
        assertThat(sections.get("4.3.3").text()).contains("31 March");
        assertThat(sections.get("4.3.2").offices()).containsExactly("London");
        assertThat(parsed.suggested()).containsEntry("version", "3.0");
    }

    @Test
    void theUploadChecksNameTheProblem() {
        assertThatThrownBy(() -> PolicyFiles.check("notes.txt", "hello".getBytes()))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("unsupported_type");
        assertThatThrownBy(() -> PolicyFiles.check("a.pdf", "not a pdf".getBytes()))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("unsupported_type");
        assertThatThrownBy(() -> PolicyFiles.check("a.pdf", "%PDF-1.7 broken".getBytes()))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("damaged");
        assertThatThrownBy(() -> PolicyFiles.check("a.docx", "just text".getBytes()))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("unsupported_type");
        assertThatThrownBy(() -> PolicyFiles.check("a.docx", "PK broken zip".getBytes()))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("damaged");
        assertThatThrownBy(() -> PolicyFiles.check("a.docx", new byte[] {(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, 1}))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("encrypted");
        assertThatThrownBy(() -> PolicyFiles.check("a.md", new byte[] {'a', 0, 'b'}))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("unsupported_type");
        assertThatThrownBy(() -> PolicyFiles.check("a.md", new byte[] {(byte) 0xff, (byte) 0xfe, 'a'}))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("unsupported_type");
        assertThatThrownBy(() -> PolicyFiles.check("a.md", "   \n".getBytes()))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("empty");
        assertThat(PolicyFiles.check("A.MD", "# Title".getBytes(StandardCharsets.UTF_8))).isEqualTo("md");
    }

    @Test
    void aZipBombIsRefusedBeforeWordReadsIt() throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(out)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("word/document.xml"));
            byte[] block = new byte[1_000_000];
            for (int i = 0; i < 120; i++) { // 120 MB uncompressed, a few hundred KB zipped
                zip.write(block);
            }
            zip.closeEntry();
        }
        assertThat(out.size()).isLessThan(1_000_000);
        assertThatThrownBy(() -> PolicyFiles.check("bomb.docx", out.toByteArray()))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("damaged");
    }

    @Test
    void aPasswordProtectedPdfIsRefused() throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            var policy = new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner", "user",
                    new org.apache.pdfbox.pdmodel.encryption.AccessPermission());
            policy.setEncryptionKeyLength(128);
            pdf.protect(policy);
            pdf.save(out);
        }
        assertThatThrownBy(() -> PolicyFiles.check("locked.pdf", out.toByteArray()))
                .isInstanceOf(BadFile.class).extracting("code").isEqualTo("encrypted");
    }

    @Test
    void aFileWithNoTextFailsWithAReason() {
        assertThatThrownBy(() -> PolicyText.parse(PolicyText.readMarkdown("# \n\n--\n"), List.of(), "x.md"))
                .isInstanceOf(BadFile.class).hasMessageContaining("No readable text");
    }
}
